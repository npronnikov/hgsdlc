/**
 * Композитор useGate: собирает 3 под-хука (useGateRun / useGateBuffer / useGateActions) в
 * единый контракт, идентичный v1 frontend/src/components/run/gate/useGate.js. Панели и
 * GatePanel не меняются при миграции — используют тот же возвращаемый объект.
 *
 * Бонус TS-декомпозиции: граница ответственности разделена:
 *   - run:     загрузка + базовые gate-derived
 *   - buffer:  буфер правок, rework-запросы, comments, chat-state, derived-маркеры
 *   - actions: POST-мутации с submitting
 */

import { useMemo } from 'react';
import { createGateCodeDataSource } from '@domains/runtime/code';
import { artifactEditablePath } from '../model/gateUtils';
import { useGateRun } from './useGateRun';
import { useGateBuffer } from './useGateBuffer';
import { useGateActions } from './useGateActions';

export interface UseGateArgs {
  runId?: string | null;
  gateId?: string | null;
  onResolved?: () => void | Promise<void>;
}

export function useGate({ runId, gateId, onResolved }: UseGateArgs) {
  const run = useGateRun({ runId, gateId, onResolved });

  const buffer = useGateBuffer({
    gate: run.gate,
    run: run.run,
    changes: run.changes,
    runScopeChanges: run.runScopeChanges,
    isInput: run.isInput,
    isApproval: run.isApproval,
    canUseRework: run.canUseRework,
    editablePaths: run.editablePaths,
    requiredPaths: run.requiredPaths,
    isTakeoverInProgress: run.isTakeoverInProgress,
    takeoverReviewHeadSha: run.takeoverReview.headSha,
    gateId,
    selectedPath: run.selectedPath,
    focusFilePath: run.focusFilePath,
    reworkDiscardUnavailableReason: run.reworkDiscardUnavailableReason,
    reworkDiscardAvailable: run.reworkDiscardAvailable,
    isIsolatedAttemptSessionMode: run.isIsolatedAttemptSessionMode,
  });

  const actions = useGateActions({
    gateId,
    gateExpectedVersion: run.gate?.resource_version,
    approveComment: buffer.approveComment,
    reworkComment: buffer.reworkComment,
    reworkInstruction: buffer.reworkInstruction,
    effectiveKeepChanges: buffer.effectiveKeepChanges,
    effectiveSessionPolicy: buffer.effectiveSessionPolicy,
    reworkDiscardBlocked: buffer.reworkDiscardBlocked,
    reworkDiscardBlockedReason: buffer.reworkDiscardBlockedReason,
    canSubmitRework: buffer.canSubmitRework,
    reworkRequests: buffer.reworkRequests,
    editableArtifacts: run.editableArtifacts,
    bufferContentForArtifact: buffer.bufferContentForArtifact,
    isArtifactChanged: buffer.isArtifactChanged,
    takeoverComment: buffer.takeoverComment,
    takeoverExpectedRemoteHeadSha: buffer.takeoverExpectedRemoteHeadSha,
    takeoverStartMode: buffer.takeoverStartMode,
    chatInput: buffer.chatInput,
    chatModel: buffer.chatModel,
    chatSession: buffer.chatSession,
    setChatInput: buffer.setChatInput,
    setChatLoading: buffer.setChatLoading,
    setChatHistory: buffer.setChatHistory,
    setTakeoverPanelMode: buffer.setTakeoverPanelMode,
    refresh: run.refresh,
    onResolved,
  });

  // Data source, привязывающий общий workbench к эндпоинтам гейта. Пересобираем по gateId и
  // (для takeover-диффа) review head SHA.
  const gateDataSource = useMemo(
    () =>
      createGateCodeDataSource(gateId || '', {
        reviewHeadSha: run.isTakeoverInProgress ? run.takeoverReview.headSha : undefined,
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
      run.isTakeoverInProgress,
      run.takeoverReview.headSha,
      runId,
    ],
  );

  return {
    // данные
    run: run.run,
    gate: run.gate,
    changes: run.changes,
    runScopeChanges: run.runScopeChanges,
    summary: run.summary,
    takeoverReview: run.takeoverReview,
    focusFilePath: run.focusFilePath,
    defaultFocusPath: buffer.defaultFocusPath,
    defaultWorkbenchPanel: buffer.defaultWorkbenchPanel,
    loading: run.loading,
    // производные
    isInput: run.isInput,
    isApproval: run.isApproval,
    canUseRework: run.canUseRework,
    isTakeoverInProgress: run.isTakeoverInProgress,
    canStartTakeover: run.canStartTakeover,
    canContinueTakeover: run.canContinueTakeover,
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
    canSubmitRework: buffer.canSubmitRework,
    showSessionPolicySelector: buffer.showSessionPolicySelector,
    isIsolatedAttemptSessionMode: run.isIsolatedAttemptSessionMode,
    isSharedRunSessionMode: run.isSharedRunSessionMode,
    reworkDiscardBlocked: buffer.reworkDiscardBlocked,
    reworkDiscardBlockedReason: buffer.reworkDiscardBlockedReason,
    forceKeepChanges: buffer.forceKeepChanges,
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
    // действия
    refresh: run.refresh,
    approve: actions.approve,
    requestRework: actions.requestRework,
    submitInput: actions.submitInput,
    startTakeover: actions.startTakeover,
    continueTakeover: actions.continueTakeover,
    // rework-стейт
    reworkRequests: buffer.reworkRequests,
    addReworkRequest: buffer.addReworkRequest,
    removeReworkRequest: buffer.removeReworkRequest,
    requestDraft: buffer.requestDraft,
    setRequestDraft: buffer.setRequestDraft,
    addRequestModalOpen: buffer.addRequestModalOpen,
    setAddRequestModalOpen: buffer.setAddRequestModalOpen,
    openAddRequestFromContext: buffer.openAddRequestFromContext,
    // формы
    approveComment: buffer.approveComment,
    setApproveComment: buffer.setApproveComment,
    reworkComment: buffer.reworkComment,
    setReworkComment: buffer.setReworkComment,
    reworkInstruction: buffer.reworkInstruction,
    setReworkInstruction: buffer.setReworkInstruction,
    keepChanges: buffer.keepChanges,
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
    // chat
    chatOpen: buffer.chatOpen,
    setChatOpen: buffer.setChatOpen,
    chatHistory: buffer.chatHistory,
    chatInput: buffer.chatInput,
    setChatInput: buffer.setChatInput,
    chatModel: buffer.chatModel,
    setChatModel: buffer.setChatModel,
    chatModelOptions: buffer.chatModelOptions,
    chatSession: buffer.chatSession,
    setChatSession: buffer.setChatSession,
    changeChatSession: buffer.changeChatSession,
    chatSessionOptions: buffer.chatSessionOptions,
    chatLoading: buffer.chatLoading,
    openChat: buffer.openChat,
    sendChatMessage: actions.sendChatMessage,
    chatBottomRef: buffer.chatBottomRef,
    // submitting
    submitting: actions.submitting,
    // action-panel
    activeActionPanel: buffer.activeActionPanel,
    setActiveActionPanel: buffer.setActiveActionPanel,
  };
}

export type UseGateResult = ReturnType<typeof useGate>;
