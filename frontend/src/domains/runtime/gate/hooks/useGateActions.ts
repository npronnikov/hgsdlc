/**
 * Срез 3/3 useGate: action-функции (approve / requestRework / startTakeover / continueTakeover /
 * submitInput) с общим submitting-state. Все POST идут через api/gateApi.ts
 * с idempotencyHeader(). Внутри — message.success/errorFrom + auto-refresh на ошибке и
 * onResolved-колбэк при успехе.
 */

import { useCallback, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Modal } from 'antd';
import { isHumanForm, message, validateHumanForm } from '@shared/index';
import {
  approveGate,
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

export interface UseGateActionsArgs {
  gateId?: string | null;
  // gate (для expected_gate_version и выхода из submit-флоу)
  gateExpectedVersion: number | string | undefined;
  // comments / policy
  approveComment: string;
  reworkComment: string;
  reworkInstruction: string;
  effectiveKeepChanges: boolean;
  effectiveSessionPolicy: string;
  reworkDiscardBlocked: boolean;
  reworkDiscardBlockedReason: string;
  canSubmitRework: boolean;
  reworkRequests: ReworkRequest[];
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
}

export interface UseGateActionsResult {
  submitting: SubmittingKind;
  approve: () => Promise<boolean>;
  requestRework: () => Promise<boolean>;
  startTakeover: (mode?: TakeoverStartMode) => Promise<StartTakeoverResult>;
  continueTakeover: (options: ContinueTakeoverOptions) => Promise<boolean>;
  submitInput: () => Promise<void>;
}

export function useGateActions({
  gateId,
  gateExpectedVersion,
  approveComment,
  reworkComment,
  reworkInstruction,
  effectiveKeepChanges,
  effectiveSessionPolicy,
  reworkDiscardBlocked,
  reworkDiscardBlockedReason,
  canSubmitRework,
  reworkRequests,
  editableArtifacts,
  bufferContentForArtifact,
  isArtifactChanged,
  takeoverComment,
  takeoverExpectedRemoteHeadSha,
  takeoverStartMode,
  setTakeoverPanelMode,
  refresh,
  onResolved,
}: UseGateActionsArgs): UseGateActionsResult {
  const { t } = useTranslation();
  const [submitting, setSubmitting] = useState<SubmittingKind>(null);

  const approve = useCallback(async (): Promise<boolean> => {
    if (!gateId || gateExpectedVersion === undefined) return false;
    setSubmitting('approve');
    try {
      await approveGate(gateId, {
        expectedGateVersion: gateExpectedVersion,
        comment: approveComment,
        reviewedArtifactVersionIds: [],
      });
      message.success(t('gate.gateApproved'));
      await onResolved?.();
      return true;
    } catch (err) {
      message.errorFrom(err, t('gate.approveFailed'));
      await refresh();
      return false;
    } finally {
      setSubmitting(null);
    }
  }, [approveComment, gateExpectedVersion, gateId, onResolved, refresh, t]);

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
    const mergedInstruction = composeReworkInstruction(reworkInstruction, reworkRequests);
    setSubmitting('rework');
    try {
      await reworkGate(gateId, {
        expectedGateVersion: gateExpectedVersion,
        comment: reworkComment,
        instruction: mergedInstruction,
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
    canSubmitRework,
    effectiveKeepChanges,
    effectiveSessionPolicy,
    gateExpectedVersion,
    gateId,
    onResolved,
    refresh,
    reworkComment,
    reworkDiscardBlocked,
    reworkDiscardBlockedReason,
    reworkInstruction,
    reworkRequests,
    t,
  ]);

  const startTakeover = useCallback(
    async (mode = takeoverStartMode): Promise<StartTakeoverResult> => {
      if (!gateId || gateExpectedVersion === undefined) return { status: 'failed' };
      setSubmitting('takeover-start');
      try {
        await takeoverStart(gateId, {
          expectedGateVersion: gateExpectedVersion,
          comment: takeoverComment || null,
          takeoverMode: mode,
        });
        message.success(t('gate.takeoverStarted'));
        setTakeoverPanelMode(null);
        await refresh();
        return { status: 'started', mode };
      } catch (err) {
        message.errorFrom(err, t('gate.startTakeoverFailed'));
        await refresh();
        return { status: 'failed' };
      } finally {
        setSubmitting(null);
      }
    },
    [gateExpectedVersion, gateId, refresh, setTakeoverPanelMode, t, takeoverComment, takeoverStartMode],
  );

  const continueTakeover = useCallback(
    async (options: ContinueTakeoverOptions): Promise<boolean> => {
      const { allowUnchangedTakeover = false, completionMode } = options;
      if (!gateId || gateExpectedVersion === undefined) return false;
      setSubmitting('takeover-continue');
      try {
        await takeoverEnd(gateId, {
          expectedGateVersion: gateExpectedVersion,
          comment: takeoverComment || null,
          expectedRemoteHeadSha: takeoverExpectedRemoteHeadSha.trim() || null,
          allowUnchangedTakeover,
          completionMode,
        });
        message.success(
          completionMode === 'return_to_gate'
            ? t('gate.takeoverEndedWithoutApproval')
            : t('gate.takeoverChangesAccepted'),
        );
        setTakeoverPanelMode(null);
        // Без апрува гейт остаётся открытым — остаёмся на панели (refresh), не уходим через onResolved.
        if (completionMode === 'approve_and_continue' && onResolved) {
          await onResolved();
        } else {
          await refresh();
        }
        return true;
      } catch (err) {
        if (!allowUnchangedTakeover && isNoNewTakeoverCommitsConflict(err)) {
          const returnsToGate = completionMode === 'return_to_gate';
          const contentKey = returnsToGate
            ? 'gate.noNewRemoteCommitsReturnContent'
            : 'gate.noNewRemoteCommitsApproveContent';
          const okKey = returnsToGate
            ? 'gate.endTakeoverAnyway'
            : 'gate.continueAndApproveAnyway';
          Modal.confirm({
            title: t('gate.noNewRemoteCommitsTitle'),
            content: t(contentKey),
            okText: t(okKey),
            cancelText: t('common.cancel'),
            onOk: () => void continueTakeover({ ...options, allowUnchangedTakeover: true }),
          });
          return false;
        }
        message.errorFrom(err, t('gate.endTakeoverFailed'));
        await refresh();
        return false;
      } finally {
        setSubmitting(null);
      }
    },
    [
      gateExpectedVersion,
      gateId,
      onResolved,
      refresh,
      setTakeoverPanelMode,
      t,
      takeoverComment,
      takeoverExpectedRemoteHeadSha,
    ],
  );

  const submitInput = useCallback(async (): Promise<void> => {
    if (!gateId || gateExpectedVersion === undefined) return;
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
    setSubmitting('submit');
    try {
      await submitInputApi(gateId, {
        expectedGateVersion: gateExpectedVersion,
        comment: 'submitted from unified human gate',
        edits: changedArtifacts.map(({ artifact, content }) => ({
          artifactKey: artifact.artifact_key,
          path: artifact.path,
          scope: artifact.scope || 'run',
          content: content || '',
        })),
      });
      message.success(t('gate.inputSubmitted'));
      await onResolved?.();
    } catch (err) {
      message.errorFrom(err, t('gate.submitInputFailed'));
      await refresh();
    } finally {
      setSubmitting(null);
    }
  }, [
    bufferContentForArtifact,
    editableArtifacts,
    gateExpectedVersion,
    gateId,
    isArtifactChanged,
    onResolved,
    refresh,
    t,
  ]);

  return {
    submitting,
    approve,
    requestRework,
    startTakeover,
    continueTakeover,
    submitInput,
  };
}
