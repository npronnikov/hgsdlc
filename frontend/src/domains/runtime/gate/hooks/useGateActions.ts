/**
 * Срез 3/3 useGate: action-функции (approve / requestRework / startTakeover / continueTakeover /
 * submitInput) с общим submitting-state. Все POST идут через api/gateApi.ts
 * с idempotencyHeader(). Внутри — message.success/errorFrom + auto-refresh на ошибке и
 * onResolved-колбэк при успехе.
 */

import { useCallback, useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { usePermissionModal } from '@shared/rbac/PermissionModal';
import { usePermissionVisibility } from '@shared/rbac/PermissionVisibility';
import { idempotencyHeader, isHumanForm, message, validateHumanForm } from '@shared/index';
import {
  reworkGate,
  submitInput as submitInputApi,
  takeoverEnd,
  takeoverStart,
} from '../api/gateApi';
import { composeReworkInstruction, isNoNewTakeoverCommitsConflict } from '../model/gateUtils';
import type {
  ContinueTakeoverOptions,
  ReworkRequest,
  StartTakeoverResult,
  SubmittingKind,
  TakeoverStartMode,
} from '../model/types';

import type { ReworkRequest as GateReworkRequest, SubmitInputRequest } from '../api/gateApi';
import type { ReworkDiscussionSelection } from '../model/reworkComments';
import { isGateCommandReceipt } from '../model/reviewTypes';
import type { GateCommandReceipt, GateSubmission } from '../model/reviewTypes';
import type { UseGateReviewResult } from './useGateReview';

interface FrozenGateSubmission<P> {
  context: string;
  requestId: string;
  params: P;
}

type ReworkSubmission = FrozenGateSubmission<GateReworkRequest>;

interface PendingRework {
  submission: ReworkSubmission;
  persisted: boolean;
}

function readSubmission<P>(storageKey?: string): FrozenGateSubmission<P> | null | undefined {
  if (!storageKey) return undefined;
  let raw: string | null;
  try {
    raw = sessionStorage.getItem(storageKey);
  } catch {
    return undefined;
  }
  try {
    const saved: FrozenGateSubmission<P> | null = raw ? JSON.parse(raw) : null;
    return saved && typeof saved.context === 'string' && typeof saved.requestId === 'string'
      && saved.params && typeof saved.params === 'object' ? saved : null;
  } catch {
    return null;
  }
}

function readInputSubmission(storageKey?: string) {
  const saved = readSubmission<SubmitInputRequest>(storageKey);
  return Array.isArray(saved?.params.edits) ? saved : null;
}

function readReworkSubmission(storageKey?: string) {
  const saved = readSubmission<GateReworkRequest>(storageKey);
  if (!saved) return saved;
  const { params } = saved;
  return (typeof params.expectedGateVersion === 'number' || typeof params.expectedGateVersion === 'string')
    && typeof params.instruction === 'string' && typeof params.comment === 'string'
    && typeof params.keepChanges === 'boolean' && typeof params.sessionPolicy === 'string' ? saved : null;
}

function restorePendingRework(storageKey?: string): PendingRework | null {
  const submission = readReworkSubmission(storageKey);
  return submission ? { submission, persisted: true } : null;
}

function sameSubmission(first: FrozenGateSubmission<unknown> | null | undefined, second: FrozenGateSubmission<unknown>) {
  return first?.context === second.context && first.requestId === second.requestId;
}

function updateSubmission(storageKey: string | undefined, submission: FrozenGateSubmission<unknown>, keep: boolean) {
  if (!storageKey) return false;
  try {
    if (keep) {
      sessionStorage.setItem(storageKey, JSON.stringify(submission));
    } else if (sameSubmission(readSubmission(storageKey), submission)) {
      sessionStorage.removeItem(storageKey);
    }
    return true;
  } catch {
    return false;
  }
}

export interface UseGateActionsArgs {
  approvalReview?: UseGateReviewResult;
  gateId?: string | null;
  inputDraftKey?: string;
  // gate (для expected_gate_version и выхода из submit-флоу)
  gateExpectedVersion: number | string | undefined;
  // comments / policy
  approveComment: string;
  reworkComment: string;
  reworkInstruction: string;
  reviewCommentsIncluded?: boolean;
  reworkDiscussion?: ReworkDiscussionSelection;
  effectiveKeepChanges: boolean;
  effectiveSessionPolicy: string;
  reworkDiscardBlocked: boolean;
  reworkDiscardBlockedReason: string;
  canSubmitRework: boolean;
  inputReworkRequests?: ReworkRequest[];
  // artifacts + buffer
  editableArtifacts: Array<{
    artifact_key: string;
    path: string;
    scope?: string;
    required?: boolean;
    content?: string;
  }>;
  bufferContentForArtifact: (artifact: {
    artifact_key: string;
    path: string;
    scope?: string;
    required?: boolean;
    content?: string;
  }) => string | undefined;
  isArtifactChanged: (artifact: {
    artifact_key: string;
    path: string;
    scope?: string;
    required?: boolean;
    content?: string;
  }) => boolean;
  // takeover-comment
  takeoverComment: string;
  takeoverExpectedRemoteHeadSha: string;
  takeoverStartMode: TakeoverStartMode;
  // takeover-panel control
  setTakeoverPanelMode: (mode: 'start' | 'continue' | null) => void;
  // refresh + onResolved
  refresh: () => Promise<void>;
  onResolved?: () => void | Promise<void>;
  onSubmitted?: GateSubmission;
  onAcceptedCommand?: (receipt: GateCommandReceipt) => void;
  onInputReworkConflict?: () => void;
}

export interface UseGateActionsResult {
  submitting: SubmittingKind;
  approve: () => Promise<boolean>;
  requestRework: () => Promise<boolean>;
  startTakeover: (mode?: TakeoverStartMode) => Promise<StartTakeoverResult>;
  continueTakeover: (options: ContinueTakeoverOptions) => Promise<boolean>;
  canRetryInput: boolean;
  canRetryRework: boolean;
  submitInput: () => Promise<void>;
}

export function useGateActions({
  approvalReview,
  gateId,
  inputDraftKey,
  gateExpectedVersion,
  approveComment,
  reworkComment,
  reworkInstruction,
  reviewCommentsIncluded,
  reworkDiscussion,
  effectiveKeepChanges,
  effectiveSessionPolicy,
  reworkDiscardBlocked,
  reworkDiscardBlockedReason,
  canSubmitRework,
  inputReworkRequests,
  editableArtifacts,
  bufferContentForArtifact,
  isArtifactChanged,
  takeoverComment,
  takeoverExpectedRemoteHeadSha,
  takeoverStartMode,
  setTakeoverPanelMode,
  refresh,
  onResolved,
  onAcceptedCommand,
  onSubmitted,
  onInputReworkConflict,
}: UseGateActionsArgs): UseGateActionsResult {
  const { t } = useTranslation();
  const visible = usePermissionVisibility();
  const permissionVisible = useRef(visible);
  permissionVisible.current = visible;
  const modal = usePermissionModal();
  const [submitting, setSubmitting] = useState<SubmittingKind>(null);
  const selectedGate = useRef(gateId);
  selectedGate.current = gateId;
  // Gate IDs alone cannot distinguish A → B → A or a response after unmount.
  const selectionEpoch = useRef(0);
  const takeoverSequence = useRef(0);
  const inputContext = inputDraftKey ?? gateId ?? '';
  const selectedContext = useRef(inputContext);
  selectedContext.current = inputContext;
  const inputStorageKey = inputDraftKey ? 'hgsdlc.gate.input.' + inputDraftKey : undefined;
  const reworkStorageKey = inputDraftKey ? 'hgsdlc.gate.rework.' + inputDraftKey : undefined;
  const [pendingInput, setPendingInput] = useState(() => readInputSubmission(inputStorageKey));
  const [pendingRework, setPendingRework] = useState(() => restorePendingRework(reworkStorageKey));
  const activeInput = useRef(new Set<string>());
  const activeRework = useRef(new Set<string>());
  const retryInput = pendingInput?.context === inputContext ? pendingInput : null;
  const retryRework = pendingRework?.submission.context === inputContext ? pendingRework : null;

  useEffect(() => {
    setPendingInput(readInputSubmission(inputStorageKey));
    setPendingRework(restorePendingRework(reworkStorageKey));
  }, [inputStorageKey, reworkStorageKey]);


  useEffect(() => {
    ++selectionEpoch.current;
    setSubmitting(activeRework.current.has(inputContext) ? 'rework' : activeInput.current.has(inputContext) ? 'submit' : null);
    return () => { ++selectionEpoch.current; };
  }, [gateId, inputContext]);

  const beginTakeover = useCallback(() => {
    const epoch = selectionEpoch.current;
    // A superseded command must not clear the newer command's submitting state.
    const command = ++takeoverSequence.current;
    return () => epoch === selectionEpoch.current && selectedGate.current === gateId
      && command === takeoverSequence.current;
  }, [gateId]);

  const approve = useCallback(async (): Promise<boolean> => {
    // Human input has no direct Approve; approval always uses selected /review permissions.
    return approvalReview ? approvalReview.approve(approveComment) : false;
  }, [approvalReview, approveComment]);

  const clearPendingRework = useCallback((submission: ReworkSubmission) => {
    updateSubmission(reworkStorageKey, submission, false);
    setPendingRework((current) => sameSubmission(current?.submission, submission) ? null : current);
  }, [reworkStorageKey]);

  const requestRework = useCallback(async (): Promise<boolean> => {
    if (!gateId) return false;
    if (!approvalReview && (!permissionVisible.current || selectedContext.current !== inputContext
        || selectedGate.current !== gateId || activeInput.current.has(inputContext) || activeRework.current.has(inputContext))) {
      return false;
    }

    // A second panel for the same Gate may have already saved this intent in the same browser session.
    const stored = approvalReview ? undefined : readReworkSubmission(reworkStorageKey);
    const storedRequest = stored?.context === inputContext ? stored : null;
    if (stored !== undefined && !storedRequest && retryRework?.persisted) {
      clearPendingRework(retryRework.submission);
      return false;
    }
    let submission = storedRequest ?? retryRework?.submission;
    if (approvalReview || !submission) {
      if (gateExpectedVersion === undefined) return false;
      if (reworkDiscardBlocked) {
        message.warning(t(reworkDiscardBlockedReason));
        return false;
      }
      if (!canSubmitRework) {
        message.warning(t('gate.reworkInstructionRequired'));
        return false;
      }
      if (approvalReview) return approvalReview.rework({
        comment: reworkComment,
        instruction: reworkInstruction,
        reviewCommentsIncluded,
        ...reworkDiscussion,
        keepChanges: effectiveKeepChanges,
        sessionPolicy: effectiveSessionPolicy,
        reviewedArtifactVersionIds: [],
      });
      submission = {
        context: inputContext,
        requestId: idempotencyHeader(),
        params: {
          expectedGateVersion: gateExpectedVersion,
          comment: reworkComment,
          instruction: reviewCommentsIncluded ? reworkInstruction : composeReworkInstruction(reworkInstruction, inputReworkRequests ?? []),
          reviewCommentsIncluded,
          keepChanges: effectiveKeepChanges,
          sessionPolicy: effectiveSessionPolicy,
          reviewedArtifactVersionIds: [],
        },
      };
    }

    const epoch = selectionEpoch.current;
    const isSelected = () => selectedGate.current === gateId && selectedContext.current === inputContext;
    const isCurrent = () => epoch === selectionEpoch.current && isSelected();
    activeRework.current.add(inputContext);
    const pending = { submission, persisted: !!storedRequest || retryRework?.persisted === true
      || updateSubmission(reworkStorageKey, submission, true) };
    if (storedRequest || retryRework) setPendingRework(pending);
    setSubmitting('rework');
    let receipt: unknown;
    try {
      receipt = await reworkGate(gateId, submission.params, submission.requestId);
    } catch (err) {
      const status = (err as { status?: number } | null)?.status;
      const uncertain = status === undefined || status >= 500;
      if (uncertain) {
        if (isSelected()) setPendingRework((current) => !current || sameSubmission(current.submission, pending.submission) ? pending : current);
      } else {
        clearPendingRework(submission);
      }
      if (isCurrent()) {
        message.errorFrom(err, t('gate.requestReworkFailed'));
        if (!uncertain) {
          if (status === 409) onInputReworkConflict?.();
          await refresh();
        }
      }
      return false;
    } finally {
      activeRework.current.delete(inputContext);
      if (isSelected()) setSubmitting((current) => current === 'rework' ? null : current);
    }

    clearPendingRework(submission);
    if (submission.params.instruction === reworkInstruction && submission.params.comment === reworkComment) {
      onSubmitted?.('rework', isGateCommandReceipt(receipt) ? receipt.command_id : undefined);
    }
    if (!isCurrent()) return false;
    message.success(t('gate.reworkRequested'));
    if (isGateCommandReceipt(receipt)) {
      onAcceptedCommand?.(receipt);
      await refresh();
    } else {
      await onResolved?.();
    }
    return isCurrent();
  }, [
    approvalReview,
    canSubmitRework,
    clearPendingRework,
    effectiveKeepChanges,
    effectiveSessionPolicy,
    reworkDiscussion,
    gateExpectedVersion,
    gateId,
    inputContext,
    onAcceptedCommand,
    onSubmitted,
    onInputReworkConflict,
    onResolved,
    refresh,
    reworkComment,
    reworkDiscardBlocked,
    reworkDiscardBlockedReason,
    reworkInstruction,
    reviewCommentsIncluded,
    inputReworkRequests,
    retryRework,
    reworkStorageKey,
    t,
  ]);

  const startTakeover = useCallback(
    async (mode = takeoverStartMode): Promise<StartTakeoverResult> => {
      if (!gateId || gateExpectedVersion === undefined) return { status: 'failed' };
      const isCurrent = beginTakeover();
      setSubmitting('takeover-start');
      try {
        await takeoverStart(gateId, {
          expectedGateVersion: gateExpectedVersion,
          comment: takeoverComment || null,
          takeoverMode: mode,
        });
        onSubmitted?.('takeover');
        if (!isCurrent()) return { status: 'failed' };
        message.success(t('gate.takeoverStarted'));
        setTakeoverPanelMode(null);
        await refresh();
        if (!isCurrent()) return { status: 'failed' };
        return { status: 'started', mode };
      } catch (err) {
        if (!isCurrent()) return { status: 'failed' };
        message.errorFrom(err, t('gate.startTakeoverFailed'));
        await refresh();
        return { status: 'failed' };
      } finally {
        if (isCurrent()) setSubmitting(null);
      }
    },
    [beginTakeover, gateExpectedVersion, gateId, onSubmitted, refresh, setTakeoverPanelMode, t, takeoverComment, takeoverStartMode],
  );

  const continueTakeover = useCallback(
    async (options: ContinueTakeoverOptions): Promise<boolean> => {
      const { allowUnchangedTakeover = false, completionMode } = options;
      if (!gateId || gateExpectedVersion === undefined) return false;
      const isCurrent = beginTakeover();
      setSubmitting('takeover-continue');
      try {
        const receipt = await takeoverEnd(gateId, {
          expectedGateVersion: gateExpectedVersion,
          comment: takeoverComment || null,
          expectedRemoteHeadSha: takeoverExpectedRemoteHeadSha.trim() || null,
          allowUnchangedTakeover,
          completionMode,
        });
        onSubmitted?.('takeover');
        if (!isCurrent()) return false;
        message.success(
          completionMode === 'return_to_gate'
            ? t('gate.takeoverEndedWithoutApproval')
            : t('gate.takeoverChangesAccepted'),
        );
        setTakeoverPanelMode(null);
        // Без апрува гейт остаётся открытым — остаёмся на панели (refresh), не уходим через onResolved.
        const current = approvalReview ? await approvalReview.refresh() : null;
        if (!isCurrent()) return false;
        if (completionMode === 'approve_and_continue' && receipt.status === 'approved'
            && current?.phase === 'APPROVED' && onResolved) {
          await onResolved();
        } else {
          await refresh();
        }
        return isCurrent();
      } catch (err) {
        if (!isCurrent()) return false;
        if (!allowUnchangedTakeover && isNoNewTakeoverCommitsConflict(err)) {
          const returnsToGate = completionMode === 'return_to_gate';
          const contentKey = returnsToGate
            ? 'gate.noNewRemoteCommitsReturnContent'
            : 'gate.noNewRemoteCommitsApproveContent';
          const okKey = returnsToGate
            ? 'gate.endTakeoverAnyway'
            : 'gate.continueAndApproveAnyway';
          if (!permissionVisible.current) return false;
          modal.confirm({
            title: t('gate.noNewRemoteCommitsTitle'),
            content: t(contentKey),
            okText: t(okKey),
            cancelText: t('common.cancel'),
            onOk: () => {
              if (permissionVisible.current && isCurrent()) void continueTakeover({ ...options, allowUnchangedTakeover: true });
            },
          });
          return false;
        }
        message.errorFrom(err, t('gate.endTakeoverFailed'));
        await refresh();
        return false;
      } finally {
        if (isCurrent()) setSubmitting(null);
      }
    },
    [
      approvalReview,
      beginTakeover,
      gateExpectedVersion,
      gateId,
      modal,
      onResolved,
      onSubmitted,
      refresh,
      setTakeoverPanelMode,
      t,
      takeoverComment,
      takeoverExpectedRemoteHeadSha,
    ],
  );

  const submitInput = useCallback(async (): Promise<void> => {
    if (!gateId || !permissionVisible.current || selectedContext.current !== inputContext || selectedGate.current !== gateId
        || activeInput.current.has(inputContext) || activeRework.current.has(inputContext)) return;

    let draft = retryInput;
    if (!draft) {
      if (gateExpectedVersion === undefined) return;
      // У гейта вообще нет редактируемых артефактов → редактировать/отправлять нечего.
      if (editableArtifacts.length === 0) {
        message.warning(t('gate.noEditableArtifacts'));
        return;
      }
      const changedArtifacts = editableArtifacts
        .filter((artifact) => isArtifactChanged(artifact))
        .map((artifact) => ({
          artifact,
          content: bufferContentForArtifact(artifact),
        }));

      // Pre-submit guard: обязательные (required) артефакты, которые ещё не изменены.
      const unmodifiedRequired = editableArtifacts.filter(
        (artifact) => artifact && artifact.required && !isArtifactChanged(artifact),
      );
      if (unmodifiedRequired.length > 0) {
        const names = unmodifiedRequired.map((artifact) => artifact.path).join(', ');
        message.warning(t('gate.mustModifyRequired', { names }));
        return;
      }
      if (changedArtifacts.length === 0) {
        message.warning(t('gate.noChangedArtifacts'));
        return;
      }
      for (const { content } of changedArtifacts) {
        const formError = validateHumanForm(isHumanForm(content));
        if (formError) {
          message.warning(formError);
          return;
        }
      }
      draft = {
        context: inputContext,
        requestId: idempotencyHeader(),
        params: {
          expectedGateVersion: gateExpectedVersion,
          comment: 'submitted from unified human gate',
          edits: changedArtifacts.map(({ artifact, content }) => ({
            artifactKey: artifact.artifact_key,
            path: artifact.path,
            scope: artifact.scope || 'run',
            content: content || '',
          })),
        },
      };
    }

    const submission = draft;
    const epoch = selectionEpoch.current;
    const isSelected = () => selectedGate.current === gateId && selectedContext.current === inputContext;
    const isCurrent = () => epoch === selectionEpoch.current && isSelected();
    activeInput.current.add(inputContext);
    setPendingInput(submission);
    updateSubmission(inputStorageKey, submission, true);
    setSubmitting('submit');
    let receipt: unknown;
    try {
      receipt = await submitInputApi(gateId, submission.params, submission.requestId);
    } catch (err) {
      const httpStatus = (err as { status?: number } | null)?.status;
      const uncertain = httpStatus === undefined || httpStatus >= 500;
      if (!uncertain) {
        updateSubmission(inputStorageKey, submission, false);
        if (isCurrent()) setPendingInput(null);
      }
      if (isCurrent()) {
        message.errorFrom(err, t('gate.submitInputFailed'));
        if (!uncertain) await refresh();
      }
      return;
    } finally {
      activeInput.current.delete(inputContext);
      if (isSelected()) setSubmitting((current) => current === 'submit' ? null : current);
    }

    updateSubmission(inputStorageKey, submission, false);
    // A replay may have submitted an older saved buffer. Acknowledge only its actual contents.
    onSubmitted?.('input', isGateCommandReceipt(receipt) ? receipt.command_id : undefined, submission.params.edits);
    if (!isCurrent()) return;
    setPendingInput(null);
    message.success(t('gate.inputSubmitted'));
    if (isGateCommandReceipt(receipt)) {
      onAcceptedCommand?.(receipt);
      await refresh();
    } else {
      await onResolved?.();
    }
  }, [
    bufferContentForArtifact,
    editableArtifacts,
    gateExpectedVersion,
    gateId,
    inputContext,
    inputStorageKey,
    isArtifactChanged,
    onAcceptedCommand,
    onSubmitted,
    onResolved,
    refresh,
    retryInput,
    t,
  ]);

  return {
    submitting,
    approve,
    requestRework,
    startTakeover,
    continueTakeover,
    canRetryInput: !!retryInput && submitting !== 'submit',
    canRetryRework: !!retryRework && visible,
    submitInput,
  };
}
