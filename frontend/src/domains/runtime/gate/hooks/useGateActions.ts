/**
 * Срез 3/3 useGate: action-функции (approve / requestRework / startTakeover / continueTakeover /
 * submitInput / sendChatMessage) с общим submitting-state. Все POST идут через api/gateApi.ts
 * с idempotencyHeader(). Внутри — message.success/errorFrom + auto-refresh на ошибке и
 * onResolved-колбэк при успехе.
 */

import { useCallback, useState } from 'react';
import { Modal } from 'antd';
import { isHumanForm, message, validateHumanForm } from '@shared/index';
import {
  approveGate,
  askAgent,
  reworkGate,
  submitInput as submitInputApi,
  takeoverEnd,
  takeoverStart,
} from '../api/gateApi';
import { composeReworkInstruction, isNoNewTakeoverCommitsConflict } from '../model/gateUtils';
import type {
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
  // chat
  chatInput: string;
  chatModel: string;
  chatSession: string;
  setChatInput: (value: string) => void;
  setChatLoading: (loading: boolean) => void;
  setChatHistory: React.Dispatch<
    React.SetStateAction<Array<{ id: string; role: string; content: string }>>
  >;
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
  continueTakeover: (allowUnchangedTakeover?: boolean) => Promise<boolean>;
  submitInput: () => Promise<void>;
  sendChatMessage: () => Promise<void>;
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
  chatInput,
  chatModel,
  chatSession,
  setChatInput,
  setChatLoading,
  setChatHistory,
  setTakeoverPanelMode,
  refresh,
  onResolved,
}: UseGateActionsArgs): UseGateActionsResult {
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
      message.success('Gate approved');
      await onResolved?.();
      return true;
    } catch (err) {
      message.errorFrom(err, 'Failed to approve gate');
      await refresh();
      return false;
    } finally {
      setSubmitting(null);
    }
  }, [approveComment, gateExpectedVersion, gateId, onResolved, refresh]);

  const requestRework = useCallback(async (): Promise<boolean> => {
    if (!gateId || gateExpectedVersion === undefined) return false;
    if (reworkDiscardBlocked) {
      message.warning(reworkDiscardBlockedReason);
      return false;
    }
    if (!canSubmitRework) {
      message.warning('Rework instruction is required');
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
      message.success('Rework requested');
      await onResolved?.();
      return true;
    } catch (err) {
      message.errorFrom(err, 'Failed to request rework');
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
        message.success('Human takeover started');
        setTakeoverPanelMode(null);
        await refresh();
        return { status: 'started', mode };
      } catch (err) {
        message.errorFrom(err, 'Failed to start takeover');
        await refresh();
        return { status: 'failed' };
      } finally {
        setSubmitting(null);
      }
    },
    [gateExpectedVersion, gateId, refresh, setTakeoverPanelMode, takeoverComment, takeoverStartMode],
  );

  const continueTakeover = useCallback(
    async (allowUnchangedTakeover = false): Promise<boolean> => {
      if (!gateId || gateExpectedVersion === undefined) return false;
      setSubmitting('takeover-continue');
      try {
        await takeoverEnd(gateId, {
          expectedGateVersion: gateExpectedVersion,
          comment: takeoverComment || null,
          expectedRemoteHeadSha: takeoverExpectedRemoteHeadSha.trim() || null,
          allowUnchangedTakeover,
        });
        message.success('Takeover changes accepted, resuming flow');
        setTakeoverPanelMode(null);
        if (onResolved) {
          await onResolved();
        } else {
          await refresh();
        }
        return true;
      } catch (err) {
        if (!allowUnchangedTakeover && isNoNewTakeoverCommitsConflict(err)) {
          Modal.confirm({
            title: 'No new remote commits found',
            content:
              'The takeover branch has no new remote commits since takeover started. Continue anyway?',
            okText: 'Continue anyway',
            cancelText: 'Cancel',
            onOk: () => void continueTakeover(true),
          });
          return false;
        }
        message.errorFrom(err, 'Failed to continue flow');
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
      takeoverComment,
      takeoverExpectedRemoteHeadSha,
    ],
  );

  const submitInput = useCallback(async (): Promise<void> => {
    if (!gateId || gateExpectedVersion === undefined) return;
    // У гейта вообще нет редактируемых артефактов → редактировать/отправлять нечего.
    if (editableArtifacts.length === 0) {
      message.warning(
        'У этого гейта нет редактируемых артефактов. Проверь input-ноду: артефакты в execution_context должны быть modifiable: true и производиться исходной нодой.',
      );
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
      message.warning(`Перед отправкой нужно изменить обязательные файлы: ${names}`);
      return;
    }
    if (changedArtifacts.length === 0) {
      message.warning('Нет изменённых артефактов для отправки');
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
      message.success('Input submitted');
      await onResolved?.();
    } catch (err) {
      message.errorFrom(err, 'Failed to submit input');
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
  ]);

  const sendChatMessage = useCallback(async (): Promise<void> => {
    const question = chatInput.trim();
    if (!question || !gateId) return;
    setChatInput('');
    setChatLoading(true);
    const stamp = Date.now();
    setChatHistory((prev) => [
      ...prev,
      { id: `tmp-${stamp}`, role: 'user', content: question },
    ]);
    try {
      const data = await askAgent(gateId, {
        question,
        ...(chatModel ? { model: chatModel } : {}),
        ...(chatSession ? { sessionId: chatSession } : {}),
      });
      setChatHistory((prev) => [
        ...prev,
        { id: `tmp-agent-${Date.now()}`, role: 'agent', content: data.answer },
      ]);
    } catch (err) {
      message.errorFrom(err, 'Failed to get answer');
      setChatHistory((prev) => prev.filter((m) => m.id !== `tmp-${stamp}`));
    } finally {
      setChatLoading(false);
    }
  }, [chatInput, chatModel, chatSession, gateId, setChatHistory, setChatInput, setChatLoading]);

  return {
    submitting,
    approve,
    requestRework,
    startTakeover,
    continueTakeover,
    submitInput,
    sendChatMessage,
  };
}
