/**
 * Композитор useGate: собирает 3 под-хука (useGateRun / useGateBuffer / useGateActions) в
 * единый контракт, идентичный v1 frontend/src/components/run/gate/useGate.js. Панели и
 * GatePanel не меняются при миграции — используют тот же возвращаемый объект.
 *
 * Бонус TS-декомпозиции: граница ответственности разделена:
 *   - run:     загрузка + базовые gate-derived
 *   - buffer:  буфер правок, rework-запросы, comments, derived-маркеры
 *   - actions: POST-мутации с submitting
 */

import { useCallback, useMemo, useRef, useState } from 'react';
import { useAuth } from '@shared/index';
import { createGateCodeDataSource } from '@domains/runtime/code';
import { isReviewClosed } from '../model/reviewTypes';
import type { GateCommandReceipt } from '../model/reviewTypes';
import { artifactEditablePath, composeReworkInstruction, resolveApprovalContextArtifacts } from '../model/gateUtils';
import { useGateRun } from './useGateRun';
import { useGateBuffer } from './useGateBuffer';
import { useGateReview } from './useGateReview';
import { useGateActions } from './useGateActions';
import { useGateCommandStatus } from './useGateCommandStatus';
import { useGateReviewComments } from './useGateReviewComments';
import { useReworkComments } from './useReworkComments';
import { composeCommentReworkInstruction, confirmedReworkSelection } from '../model/reworkComments';
import type { InputGatePermissions } from '../model/types';
import type { UseGateReviewCommentsResult } from './useGateReviewComments';

export interface UseGateArgs {
  runId?: string | null;
  gateId?: string | null;
  active?: boolean;
  onResolved?: () => void | Promise<void>;
  returnAfterApplied?: boolean;
  onRefreshComments?: () => Promise<void>;
  onSourceRefresh?: () => Promise<unknown>;
}

export function useGate({ runId, gateId, active = true, onResolved, returnAfterApplied = false, onRefreshComments, onSourceRefresh }: UseGateArgs) {
  const { user, token } = useAuth();
  const actorId = `${token || ''}:${typeof user?.id === 'string' ? user.id : user?.username || ''}`;
  const run = useGateRun({ runId, gateId, active, onResolved });
  const selectedRunId = runId ?? run.run?.run_id ?? run.run?.id;
  const commandScope = JSON.stringify([actorId, runId, gateId]);
  const knownGateKind = useRef<{ scope: string; kind?: string }>({ scope: commandScope });
  if (knownGateKind.current.scope !== commandScope) knownGateKind.current = { scope: commandScope };
  if (run.gate?.gate_id === gateId && run.gate?.gate_kind) knownGateKind.current.kind = run.gate.gate_kind;
  const knownApproval = knownGateKind.current.kind === 'human_approval';
  const knownInput = knownGateKind.current.kind === 'human_input';
  const [receipt, setReceipt] = useState<{ scope: string; value: GateCommandReceipt }>();
  const onAcceptedCommand = (value: GateCommandReceipt) => setReceipt({ scope: commandScope, value });
  const localCommand = receipt?.scope === commandScope ? receipt.value : undefined;
  const serverCommandId = run.gate?.latest_command_id;
  const serverHasLatest = !!serverCommandId && (!localCommand || serverCommandId === localCommand.command_id
    || Number(run.gate?.resource_version) >= Number(localCommand.resource_version));
  const commandId = serverHasLatest ? serverCommandId : localCommand?.command_id;
  const commandStatus = useGateCommandStatus(commandScope, gateId, commandId, active, commandId === localCommand?.command_id, selectedRunId);
  const commentsRef = useRef<UseGateReviewCommentsResult | null>(null);
  const resetRework = useRef<() => void>(() => {});
  const refreshComments = useCallback(async (clearConflict = false) => {
    const updated = clearConflict ? await commentsRef.current?.refresh() : await commentsRef.current?.reload();
    if (updated) await onRefreshComments?.();
    return updated ?? false;
  }, [onRefreshComments]);
  const review = useGateReview({ runId: selectedRunId, gateId, actorId, active, enabled: knownApproval, onResolved,
    appliedCommandId: returnAfterApplied && commandStatus === 'applied' ? commandId : undefined,
    onRefreshComments: refreshComments, onReworkConflict: () => resetRework.current(), onAcceptedCommand });
  const inputDiscussionRef = useRef<{ identity: string; permissions: InputGatePermissions } | null>(null);
  const discussionIdentity = JSON.stringify([runId, gateId, actorId]);
  if (inputDiscussionRef.current?.identity !== discussionIdentity || run.readInvalidated) inputDiscussionRef.current = null;
  if (run.isInput && run.inputPermissions) inputDiscussionRef.current = { identity: discussionIdentity, permissions: run.inputPermissions };
  const retainedInput = !run.gate && !run.loading && inputDiscussionRef.current?.permissions;
  const discussionInput = run.isInput ? run.inputPermissions ?? (inputDiscussionRef.current ? { ...inputDiscussionRef.current.permissions,
    permissions: { ...inputDiscussionRef.current.permissions.permissions, can_comment: false } } : null) : retainedInput
    ? { ...retainedInput, phase: 'closed', permissions: { ...retainedInput.permissions, can_comment: false, can_submit: false, can_rework: false } } : undefined;
  const comments = useGateReviewComments({ runId: selectedRunId, gateId, actorId, currentUserId: typeof user?.id === 'string' ? user.id : undefined, active, enabled: knownApproval || knownInput || !!retainedInput, review: review.state, input: discussionInput,
    canSend: discussionInput ? !run.loading : review.canSend, onSaved: run.isInput ? run.refresh : review.refresh,
    onRefresh: run.isInput ? async () => { await run.refresh(); return refreshComments(true); } : async () => !!(await review.refresh({ requireComments: true })),
    onSourceRefresh,
    onConflict: run.isInput ? async () => { await run.refresh(); } : review.handleConflict });
  commentsRef.current = comments;
  const gate = run.isApproval && run.gate && review.state
    ? { ...run.gate, status: review.state.phase.toLowerCase(), resource_version: review.state.gate_version }
    : run.gate;

  const closed = isReviewClosed(review.state?.phase);
  const isTakeoverInProgress = run.isApproval
    ? review.state?.phase === 'TAKEOVER_IN_PROGRESS'
    : run.isTakeoverInProgress;

  const inputBufferKey = JSON.stringify([runId, gateId, user?.id ?? user?.username]);
  const buffer = useGateBuffer({
    gate,
    bufferContext: inputBufferKey,
    run: run.run,
    changes: run.changes,
    runScopeChanges: run.runScopeChanges,
    isInput: knownInput,
    reworkResumeAvailable: run.isApproval ? review.state?.rework_resume_available : undefined,
    persistedCommentCount: comments.comments.length,
    hasFileComments: comments.comments.some((comment) => !!comment.file_path || comment.context_type === 'RUN_ARTIFACT'),
    canUseRework: run.canUseRework,
    editablePaths: run.editablePaths,
    requiredPaths: run.requiredPaths,
    isTakeoverInProgress,
    takeoverReviewHeadSha: run.takeoverReview.headSha,
    selectedPath: run.selectedPath,
    focusFilePath: run.focusFilePath,
    reworkDiscardUnavailableReason: run.reworkDiscardUnavailableReason,
    reworkDiscardAvailable: run.reworkDiscardAvailable,
    isIsolatedAttemptSessionMode: run.isIsolatedAttemptSessionMode,
  });

  const reworkComments = useReworkComments({ gateId, actorId, comments: comments.comments, reviewerSlots: review.state?.slots });
  resetRework.current = () => {
    buffer.setReworkInstruction('');
    buffer.setReworkComment('');
    if (run.isInput) {
      buffer.setReworkRequests([]);
      reworkComments.toggleAll(false);
    } else {
      reworkComments.reset();
    }
  };
  const reworkDiscussion = confirmedReworkSelection(comments.discussionVersion, buffer.reworkInstruction,
    reworkComments.selectedIds, reworkComments.selectedReasonIds);
  const reworkInstructionPreview = composeCommentReworkInstruction(run.isInput ? composeReworkInstruction(buffer.reworkInstruction, buffer.reworkRequests) : buffer.reworkInstruction, reworkComments.comments, reworkComments.selectedIds,
      reworkComments.reasons, reworkComments.selectedReasonIds);
  const canSubmitRework = !comments.deletingId && (run.isApproval
    ? !!reworkInstructionPreview.trim()
    : !!reworkInstructionPreview.trim() && (!run.isInput || run.canUseRework));

  const refresh = async () => { await review.refresh(); await run.refresh(); };

  const actions = useGateActions({
    approvalReview: run.isApproval ? review : undefined,
    gateId,
    gateExpectedVersion: gate?.resource_version,
    inputDraftKey: user ? inputBufferKey : undefined,
    approveComment: buffer.approveComment,
    reworkComment: run.isApproval ? '' : buffer.reworkComment,
    reworkInstruction: reworkInstructionPreview,
    reviewCommentsIncluded: true,
    reworkDiscussion,
    effectiveKeepChanges: buffer.effectiveKeepChanges,
    effectiveSessionPolicy: buffer.effectiveSessionPolicy,
    reworkDiscardBlocked: buffer.reworkDiscardBlocked,
    reworkDiscardBlockedReason: buffer.reworkDiscardBlockedReason,
    canSubmitRework,
    inputReworkRequests: undefined,
    editableArtifacts: run.editableArtifacts,
    bufferContentForArtifact: buffer.bufferContentForArtifact,
    isArtifactChanged: buffer.isArtifactChanged,
    takeoverComment: buffer.takeoverComment,
    takeoverExpectedRemoteHeadSha: buffer.takeoverExpectedRemoteHeadSha,
    takeoverStartMode: buffer.takeoverStartMode,
    setTakeoverPanelMode: buffer.setTakeoverPanelMode,
    refresh,
    onResolved,
    onAcceptedCommand,
    onInputReworkConflict: () => resetRework.current(),
  });

  const canRetryInput = run.isInput && !!run.inputPermissions && !run.inputPermissionsError && actions.canRetryInput;
  const canRetryRework = run.isInput && !!run.inputPermissions && !run.inputPermissionsError && actions.canRetryRework;

  // An active takeover lists only the delta since takeover began.
  const approvalArtifacts = useMemo(
    () => run.isTakeoverInProgress ? undefined : resolveApprovalContextArtifacts(run.run, run.gate),
    [run.isTakeoverInProgress, run.run, run.gate],
  );

  // Data source, привязывающий общий workbench к эндпоинтам гейта. Пересобираем по gateId и
  // (для takeover-диффа) review head SHA.
  const gateDataSource = useMemo(
    () =>
      createGateCodeDataSource(gateId || '', {
        reviewHeadSha: isTakeoverInProgress ? run.takeoverReview.headSha : undefined,
        runId: runId || undefined,
        artifacts: run.editableArtifacts
          .map((artifact) => ({
            key: artifact.artifact_key,
            path: artifactEditablePath(artifact),
          }))
          .filter((artifact) => artifact.path),
      }),
    [
      gateId,
      run.editableArtifacts,
      isTakeoverInProgress,
      run.takeoverReview.headSha,
      runId,
    ],
  );

  return {
    // данные
    run: run.run,
    gate,
    changes: run.changes,
    runScopeChanges: run.runScopeChanges,
    summary: run.summary,
    takeoverReview: run.takeoverReview,
    focusFilePath: run.focusFilePath,
    defaultFocusPath: buffer.defaultFocusPath,
    defaultWorkbenchPanel: approvalArtifacts ? 'run' as const : buffer.defaultWorkbenchPanel,
    approvalArtifacts,
    loading: run.loading,
    // производные
    isInput: run.isInput,
    discussionClosed: !!retainedInput,
    isApproval: run.isApproval,
    canUseRework: (run.isInput && run.canUseRework) || (!closed && run.isApproval && review.permissions?.can_rework === true),
    isTakeoverInProgress,
    canSubmitInput: run.canSubmitInput,
    canRetryInput,
    canRetryRework,
    canViewCode: run.canViewCode,
    inputCodeReady: run.inputCodeReady,
    inputPermissions: run.inputPermissions,
    inputPermissionsError: run.inputPermissionsError,
    canApprove: !closed && run.isApproval && review.permissions?.can_approve === true,
    canRework: (run.isInput && run.canUseRework) || (!closed && run.isApproval && review.permissions?.can_rework === true),
    canStartReview: review.state?.phase === 'AWAITING_ASSIGNEE_DECISION' && run.isApproval && review.permissions?.can_start_review === true && !review.state?.cycle,
    canStartTakeover: !closed && run.isApproval && review.permissions?.can_takeover === true && !isTakeoverInProgress,
    review,
    commandStatus,
    comments,
    reworkComments,
    reworkInstructionPreview,
    startReviewApprove: () => review.start('APPROVE', buffer.approveComment),
    startReviewRework: () => canSubmitRework && !buffer.reworkDiscardBlocked
      ? review.start('REWORK', '', {
        instruction: reworkInstructionPreview,
        review_comments_included: true,
        expected_discussion_version: reworkDiscussion?.expectedDiscussionVersion,
        manual_instruction: reworkDiscussion?.manualInstruction,
        selected_message_ids: reworkDiscussion?.selectedMessageIds,
        selected_review_slot_ids: reworkDiscussion?.selectedReviewSlotIds,
        keep_changes: buffer.effectiveKeepChanges,
        session_policy: buffer.effectiveSessionPolicy,
        reviewed_artifact_version_ids: [],
      })
      : Promise.resolve(false),
    canContinueTakeover: isTakeoverInProgress && review.permissions?.can_takeover === true,
    isGateWaitingForAnotherRole: run.isGateWaitingForAnotherRole,
    gateRoleWarningText: run.gateRoleWarningText,
    gateAssigneeRoleLabel: run.gateAssigneeRoleLabel,
    editableArtifacts: run.editableArtifacts,
    editablePaths: run.editablePaths,
    requiredPaths: run.requiredPaths,
    viewedCount: run.viewedCount,
    totalFiles: run.totalFiles,
    showTakeoverEmptyDiffState: buffer.showTakeoverEmptyDiffState,
    effectiveKeepChanges: buffer.effectiveKeepChanges,
    reworkMode: buffer.reworkMode,
    effectiveSessionPolicy: buffer.effectiveSessionPolicy,
    canSubmitRework,
    showSessionPolicySelector: buffer.showSessionPolicySelector,
    isIsolatedAttemptSessionMode: run.isIsolatedAttemptSessionMode,
    isSharedRunSessionMode: run.isSharedRunSessionMode,
    reworkDiscardBlocked: buffer.reworkDiscardBlocked,
    reworkDiscardBlockedReason: buffer.reworkDiscardBlockedReason,
    forceKeepChanges: buffer.forceKeepChanges,
    keepChangesForcedByFileComments: buffer.keepChangesForcedByFileComments,
    userInstructions: run.userInstructions,
    takeoverPayload: run.takeoverPayload,
    activeTakeoverMode: run.activeTakeoverMode,
    activeTakeoverModeLabel: run.activeTakeoverModeLabel,
    takeoverStartMode: buffer.takeoverStartMode,
    setTakeoverStartMode: buffer.setTakeoverStartMode,
    selectedIsEditable: run.selectedIsEditable,
    reworkDecorations: buffer.reworkDecorations,
    // workbench
    dataSource: gateDataSource,
    workbenchRefreshKey: run.workbenchRefreshKey,
    viewedFiles: run.viewedFiles,
    selectedPath: run.selectedPath,
    setSelectedPath: run.setSelectedPath,
    handleViewedChange: run.handleViewedChange,
    handleBufferChange: buffer.handleBufferChange,
    gateBuffer: buffer.gateBuffer,
    inputBufferKey,
    // действия
    refresh,
    approve: actions.approve,
    requestRework: () => run.isApproval || (run.isInput && (run.canUseRework || canRetryRework))
      ? actions.requestRework() : Promise.resolve(false),
    submitInput: () => run.canSubmitInput || canRetryInput ? actions.submitInput() : Promise.resolve(),
    startTakeover: (mode?: Parameters<typeof actions.startTakeover>[0]) => review.permissions?.can_takeover && review.canSend ? actions.startTakeover(mode) : Promise.resolve({ status: 'failed' as const }),
    continueTakeover: (options: Parameters<typeof actions.continueTakeover>[0]) => review.permissions?.can_takeover && review.canSend ? actions.continueTakeover(options) : Promise.resolve(false),
    // The existing local request contract belongs exclusively to human_input.
    inputRework: run.isInput ? {
      requests: buffer.reworkRequests, add: buffer.addReworkRequest, remove: buffer.removeReworkRequest,
      draft: buffer.requestDraft, setDraft: buffer.setRequestDraft, open: buffer.addRequestModalOpen,
      setOpen: buffer.setAddRequestModalOpen, openFromContext: buffer.openAddRequestFromContext,
    } : null,
    // формы
    approveComment: buffer.approveComment,
    setApproveComment: buffer.setApproveComment,
    reworkComment: buffer.reworkComment,
    setReworkComment: buffer.setReworkComment,
    reworkInstruction: buffer.reworkInstruction,
    setReworkInstruction: buffer.setReworkInstruction,
    keepChanges: buffer.effectiveKeepChanges,
    handleKeepChangesToggle: buffer.handleKeepChangesToggle,
    reworkSessionPolicy: buffer.reworkSessionPolicy,
    setReworkSessionPolicy: buffer.setReworkSessionPolicy,
    // takeover-стейт
    takeoverComment: buffer.takeoverComment,
    setTakeoverComment: buffer.setTakeoverComment,
    takeoverExpectedRemoteHeadSha: buffer.takeoverExpectedRemoteHeadSha,
    setTakeoverExpectedRemoteHeadSha: buffer.setTakeoverExpectedRemoteHeadSha,
    takeoverPanelMode: buffer.takeoverPanelMode,
    setTakeoverPanelMode: buffer.setTakeoverPanelMode,
    // submitting
    submitting: actions.submitting ?? review.submitting,
    // action-panel
    activeActionPanel: buffer.activeActionPanel,
    setActiveActionPanel: buffer.setActiveActionPanel,
  };
}

export type UseGateResult = ReturnType<typeof useGate>;
