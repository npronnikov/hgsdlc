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

import type { SubmitInputRequest } from '../api/gateApi';
import type { ReworkDiscussionSelection } from '../model/reworkComments';
import { isGateCommandReceipt } from '../model/reviewTypes';
import type { GateCommandReceipt } from '../model/reviewTypes';
import type { UseGateReviewResult } from './useGateReview';

interface FrozenInputSubmission {
  context: string;
  requestId: string;
  params: SubmitInputRequest;
}

function readInputSubmission(storageKey?: string): FrozenInputSubmission | null {
  if (!storageKey) return null;
  try {
    const raw = sessionStorage.getItem(storageKey);
    const saved: FrozenInputSubmission | null = raw ? JSON.parse(raw) : null;
    return saved && typeof saved.context === 'string' && typeof saved.requestId === 'string'
      && Array.isArray(saved.params?.edits) ? saved : null;
  } catch {
    return null;
  }
}

function updateInputSubmission(storageKey: string | undefined, submission: FrozenInputSubmission, keep: boolean) {
  if (!storageKey) return;
  try {
    if (keep) {
      sessionStorage.setItem(storageKey, JSON.stringify(submission));
    } else if (readInputSubmission(storageKey)?.requestId === submission.requestId) {
      sessionStorage.removeItem(storageKey);
    }
  } catch {
    // The mounted form retains the frozen request when browser storage is unavailable or full.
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
  onAcceptedCommand?: (receipt: GateCommandReceipt) => void;
}

export interface UseGateActionsResult {
  submitting: SubmittingKind;
  approve: () => Promise<boolean>;
  requestRework: () => Promise<boolean>;
  startTakeover: (mode?: TakeoverStartMode) => Promise<StartTakeoverResult>;
  continueTakeover: (options: ContinueTakeoverOptions) => Promise<boolean>;
  canRetryInput: boolean;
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
  const inputStorageKey = inputDraftKey ? 'hgsdlc.gate.input.' + inputDraftKey : undefined;
  const [pendingInput, setPendingInput] = useState(() => readInputSubmission(inputStorageKey));
  const activeInput = useRef<FrozenInputSubmission | null>(null);
  const retryInput = pendingInput?.context === inputContext ? pendingInput : null;

  useEffect(() => {
    setPendingInput(readInputSubmission(inputStorageKey));
  }, [inputStorageKey]);


  useEffect(() => {
    ++selectionEpoch.current;
    setSubmitting(null);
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

  const requestRework = useCallback(async (): Promise<boolean> => {
    if (!gateId || gateExpectedVersion === undefined) return false;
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
    setSubmitting('rework');
    try {
      await reworkGate(gateId, {
        expectedGateVersion: gateExpectedVersion,
        comment: reworkComment,
        instruction: reviewCommentsIncluded ? reworkInstruction : composeReworkInstruction(reworkInstruction, inputReworkRequests ?? []),
        reviewCommentsIncluded,
        keepChanges: effectiveKeepChanges,
        sessionPolicy: effectiveSessionPolicy,
        reviewedArtifactVersionIds: [],
      });
      message.success(t('gate.reworkRequested'));
      await onResolved?.();
      return true;
    } catch (err) {
      message.errorFrom(err, t('gate.requestReworkFailed'));
      await refresh();
      return false;
    } finally {
      setSubmitting(null);
    }
  }, [
    approvalReview,
    canSubmitRework,
    effectiveKeepChanges,
    effectiveSessionPolicy,
    reworkDiscussion,
    gateExpectedVersion,
    gateId,
    onResolved,
    refresh,
    reworkComment,
    reworkDiscardBlocked,
    reworkDiscardBlockedReason,
    reworkInstruction,
    reviewCommentsIncluded,
    inputReworkRequests,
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
    [beginTakeover, gateExpectedVersion, gateId, refresh, setTakeoverPanelMode, t, takeoverComment, takeoverStartMode],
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
      refresh,
      setTakeoverPanelMode,
      t,
      takeoverComment,
      takeoverExpectedRemoteHeadSha,
    ],
  );

  const submitInput = useCallback(async (): Promise<void> => {
    if (!gateId || !permissionVisible.current || activeInput.current?.context === inputContext) return;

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
    const isCurrent = () => epoch === selectionEpoch.current && selectedGate.current === gateId;
    activeInput.current = submission;
    setPendingInput(submission);
    updateInputSubmission(inputStorageKey, submission, true);
    setSubmitting('submit');
    let receipt: unknown;
    try {
      receipt = await submitInputApi(gateId, submission.params, submission.requestId);
    } catch (err) {
      const httpStatus = (err as { status?: number } | null)?.status;
      const uncertain = httpStatus === undefined || httpStatus >= 500;
      if (!uncertain) {
        updateInputSubmission(inputStorageKey, submission, false);
        if (isCurrent()) setPendingInput(null);
      }
      if (isCurrent()) {
        message.errorFrom(err, t('gate.submitInputFailed'));
        if (!uncertain) await refresh();
      }
      return;
    } finally {
      if (activeInput.current === submission) activeInput.current = null;
      if (isCurrent()) setSubmitting(null);
    }

    updateInputSubmission(inputStorageKey, submission, false);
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
    submitInput,
  };
}
