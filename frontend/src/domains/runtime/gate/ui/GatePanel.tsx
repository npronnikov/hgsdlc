import { useEffect, useState } from 'react';
import { Alert, Card, Col, ConfigProvider, Row, Tag, Typography } from 'antd';
import { HeaderBreadcrumbChipsPortal } from '@app/shell';
import { StatusTag } from '@shared/index';
import { CodeChangesWorkbench } from '@domains/runtime/code';
import GateChat from './GateChat';
import GateTakeoverPanel, { GateTakeoverEmptyDiff } from './GateTakeoverPanel';
import { RequestReworkModal } from './GateReworkPanel';
import GateActionRail from './GateActionRail';
import { useGate } from '../hooks/useGate';
import { EMPTY_REQUEST_DRAFT, resolvePortalContainer, TAKEOVER_PANEL_CONFIG } from '../model/gateUtils';
import type { TakeoverStartMode } from '../model/types';

const { Title } = Typography;

export interface GatePanelProps {
  runId?: string | null;
  gateId?: string | null;
  onResolved?: () => void | Promise<void>;
  compact?: boolean;
  onOpenCodeTab?: () => void;
  onTakeoverStarted?: (result: { mode: TakeoverStartMode }) => void;
}

export function GatePanel({
  runId,
  gateId,
  onResolved,
  compact = false,
  onOpenCodeTab,
  onTakeoverStarted,
}: GatePanelProps): JSX.Element {
  const g = useGate({ runId, gateId, onResolved });
  const {
    gate,
    summary,
    takeoverReview,
    defaultFocusPath,
    defaultWorkbenchPanel,
    loading,
    isInput,
    isApproval,
    canUseRework,
    isTakeoverInProgress,
    canStartTakeover,
    canContinueTakeover,
    isGateWaitingForAnotherRole,
    gateRoleWarningText,
    gateAssigneeRoleLabel,
    editablePaths,
    requiredPaths,
    viewedCount,
    totalFiles,
    showTakeoverEmptyDiffState,
    effectiveSessionPolicy,
    canSubmitRework,
    showSessionPolicySelector,
    isSharedRunSessionMode,
    reworkMode,
    reworkDiscardBlocked,
    reworkDiscardBlockedReason,
    takeoverPayload,
    activeTakeoverMode,
    takeoverStartMode,
    setTakeoverStartMode,
    selectedIsEditable,
    reworkDecorations,
    dataSource: gateDataSource,
    workbenchRefreshKey,
    setSelectedPath,
    handleViewedChange,
    handleBufferChange,
    refresh,
    approve,
    requestRework,
    submitInput,
    startTakeover,
    continueTakeover,
    reworkRequests,
    addReworkRequest,
    removeReworkRequest,
    requestDraft,
    setRequestDraft,
    addRequestModalOpen,
    setAddRequestModalOpen,
    openAddRequestFromContext,
    approveComment,
    setApproveComment,
    reworkComment,
    setReworkComment,
    reworkInstruction,
    setReworkInstruction,
    keepChanges,
    handleKeepChangesToggle,
    reworkSessionPolicy,
    setReworkSessionPolicy,
    takeoverComment,
    setTakeoverComment,
    takeoverExpectedRemoteHeadSha,
    setTakeoverExpectedRemoteHeadSha,
    takeoverPanelMode,
    setTakeoverPanelMode,
    chatOpen,
    setChatOpen,
    chatHistory,
    chatInput,
    setChatInput,
    chatModel,
    setChatModel,
    chatModelOptions,
    chatSession,
    chatSessionOptions,
    changeChatSession,
    chatLoading,
    openChat,
    sendChatMessage,
    chatBottomRef,
    submitting,
    activeActionPanel,
    setActiveActionPanel,
  } = g;

  const [portalContainer, setPortalContainer] = useState<HTMLElement | null>(() =>
    resolvePortalContainer(),
  );

  useEffect(() => {
    const handleFullscreenChange = () => setPortalContainer(resolvePortalContainer());
    document.addEventListener('fullscreenchange', handleFullscreenChange);
    handleFullscreenChange();
    return () => {
      document.removeEventListener('fullscreenchange', handleFullscreenChange);
    };
  }, []);

  const takeoverPanelConfig =
    takeoverPanelMode ? TAKEOVER_PANEL_CONFIG[takeoverPanelMode] || null : null;

  return (
    <ConfigProvider getPopupContainer={() => portalContainer || document.body}>
      {/*
        human_approval никогда не редактирует workspace из Source; human_input редактирует только
        объявленные editable-артефакты. Делаем это явной политикой workbench, а не побочным
        эффектом null/[] в editablePaths.
      */}
      <div className={compact ? 'human-approval-gate-compact' : 'human-approval-gate-page'}>
        {!compact && (
          <HeaderBreadcrumbChipsPortal>
            <StatusTag value={gate?.status || 'awaiting'} />
            {selectedIsEditable && <Tag color="green">Editable</Tag>}
          </HeaderBreadcrumbChipsPortal>
        )}
        {!compact && (
          <div className="page-header">
            <div>
              <Title level={3} style={{ margin: 0 }}>
                Human Gate
              </Title>
            </div>
          </div>
        )}

        <GateActionRail
          summary={summary}
          viewedCount={viewedCount}
          totalFiles={totalFiles}
          isGateWaitingForAnotherRole={isGateWaitingForAnotherRole}
          isApproval={isApproval}
          isInput={isInput}
          canUseRework={canUseRework}
          isTakeoverInProgress={isTakeoverInProgress}
          canStartTakeover={canStartTakeover}
          canContinueTakeover={canContinueTakeover}
          showPullDiff={isTakeoverInProgress && activeTakeoverMode === 'ide'}
          submitting={submitting}
          loading={loading}
          onAskAgent={openChat}
          onPullDiff={refresh}
          onApproveOpen={() => setActiveActionPanel('approve')}
          onReworkOpen={() => setActiveActionPanel('rework')}
          onSubmitInput={submitInput}
          onTakeoverStart={(mode) => {
            setTakeoverStartMode(mode);
            setTakeoverPanelMode('start');
          }}
          onTakeoverEnd={() => setTakeoverPanelMode('continue')}
          activeActionPanel={activeActionPanel}
          onActionPanelClose={() => setActiveActionPanel(null)}
          approveComment={approveComment}
          onApproveCommentChange={setApproveComment}
          onApprove={async () => {
            const ok = await approve();
            if (!ok) return;
            setActiveActionPanel(null);
          }}
          reworkComment={reworkComment}
          onReworkCommentChange={setReworkComment}
          reworkInstruction={reworkInstruction}
          onReworkInstructionChange={setReworkInstruction}
          reworkRequests={reworkRequests}
          onRemoveReworkRequest={removeReworkRequest}
          canSubmitRework={canSubmitRework}
          onRequestRework={async () => {
            const ok = await requestRework();
            if (!ok) return;
            setActiveActionPanel(null);
          }}
          keepChanges={keepChanges}
          onKeepChangesToggle={handleKeepChangesToggle}
          reworkMode={reworkMode}
          reworkDiscardBlocked={reworkDiscardBlocked}
          reworkDiscardBlockedReason={reworkDiscardBlockedReason}
          showSessionPolicySelector={showSessionPolicySelector}
          reworkSessionPolicy={reworkSessionPolicy}
          onSessionPolicyChange={setReworkSessionPolicy}
          effectiveSessionPolicy={effectiveSessionPolicy}
          isSharedRunSessionMode={isSharedRunSessionMode}
          getContainer={portalContainer || document.body}
        />

        <Row gutter={[16, 16]} className="human-gate-main-row">
          <Col xs={24} lg={24} className="human-gate-main-col">
            <Card className="human-gate-main-card" styles={{ body: { padding: 0, height: '100%' } }}>
              {isGateWaitingForAnotherRole ? (
                <div
                  className="human-gate-fill-pane"
                  style={{ display: 'grid', placeItems: 'center', padding: 24 }}
                >
                  <Alert
                    type="error"
                    showIcon
                    message={gateRoleWarningText}
                    description={`Only ${gateAssigneeRoleLabel} can continue this gate.`}
                    style={{ maxWidth: 560 }}
                  />
                </div>
              ) : showTakeoverEmptyDiffState ? (
                <GateTakeoverEmptyDiff onOpenCodeTab={onOpenCodeTab} takeoverMode={activeTakeoverMode} />
              ) : (
                <div style={{ height: '100%', minHeight: 0 }}>
                  <CodeChangesWorkbench
                    dataSource={gateDataSource}
                    refreshKey={workbenchRefreshKey}
                    showFullTree={false}
                    runScopeTab={isApproval}
                    editMode={isInput ? 'buffered' : 'readonly'}
                    actionPaths={isInput ? requiredPaths : null}
                    editablePaths={isInput ? editablePaths : []}
                    editPolicy={isInput ? 'editable-only' : 'none'}
                    editableTab={isInput}
                    viewedTracking
                    onViewedChange={handleViewedChange}
                    onSelectPath={setSelectedPath}
                    onBufferChange={handleBufferChange}
                    forms={isInput}
                    decorations={reworkDecorations}
                    contextMenu={canUseRework ? openAddRequestFromContext : undefined}
                    focusPath={defaultFocusPath || undefined}
                    defaultPanel={defaultWorkbenchPanel}
                    resolveChangeOpenMode={({ change, panel }) => {
                      if (panel === 'editable') {
                        return 'file';
                      }
                      if (panel === 'run' || change?.is_run_scope) {
                        return 'file';
                      }
                      return change?.status === 'modified' ? 'diff' : 'file';
                    }}
                  />
                </div>
              )}
            </Card>
          </Col>
        </Row>

        <RequestReworkModal
          open={addRequestModalOpen}
          draft={requestDraft}
          onDraftChange={setRequestDraft}
          onOk={addReworkRequest}
          onCancel={() => {
            setAddRequestModalOpen(false);
            setRequestDraft({ ...EMPTY_REQUEST_DRAFT });
          }}
          getContainer={portalContainer || document.body}
        />

        <GateTakeoverPanel
          mode={takeoverPanelMode}
          config={takeoverPanelConfig}
          payload={takeoverPayload}
          takeoverMode={takeoverPanelMode === 'start' ? takeoverStartMode : activeTakeoverMode}
          takeoverReview={takeoverReview}
          comment={takeoverComment}
          onCommentChange={setTakeoverComment}
          expectedRemoteHeadSha={takeoverExpectedRemoteHeadSha}
          onExpectedRemoteHeadShaChange={setTakeoverExpectedRemoteHeadSha}
          submitting={submitting}
          onClose={() => setTakeoverPanelMode(null)}
          onSubmit={async () => {
            if (takeoverPanelMode === 'continue') {
              await continueTakeover();
              return;
            }
            const result = await startTakeover(takeoverStartMode);
            if (result.status === 'started') {
              onTakeoverStarted?.({ mode: result.mode });
            }
          }}
          getContainer={portalContainer || document.body}
        />

        <GateChat
          open={chatOpen}
          onClose={() => setChatOpen(false)}
          history={chatHistory}
          input={chatInput}
          onInputChange={setChatInput}
          model={chatModel}
          modelOptions={chatModelOptions}
          onModelChange={setChatModel}
          session={chatSession}
          sessionOptions={chatSessionOptions}
          onSessionChange={changeChatSession}
          loading={chatLoading}
          onSend={sendChatMessage}
          bottomRef={chatBottomRef}
          getContainer={portalContainer || document.body}
        />
      </div>
    </ConfigProvider>
  );
}

export default GatePanel;
