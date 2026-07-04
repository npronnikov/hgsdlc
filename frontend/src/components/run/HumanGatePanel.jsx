import { useEffect, useState } from 'react';
import {
  Alert,
  Button,
  Card,
  Col,
  ConfigProvider,
  Drawer,
  Input,
  Progress,
  Row,
  Space,
  Tag,
  Typography,
} from 'antd';
import {
  CommentOutlined,
  ReloadOutlined,
} from '@ant-design/icons';
import HeaderBreadcrumbChipsPortal from '../HeaderBreadcrumbChipsPortal.jsx';
import StatusTag from '../StatusTag.jsx';
import CodeChangesWorkbench from '../code/CodeChangesWorkbench.jsx';
import GateChat from './gate/GateChat.jsx';
import GateTakeoverPanel, { GateTakeoverEmptyDiff } from './gate/GateTakeoverPanel.jsx';
import { RequestReworkModal, ReworkRequestList, ReworkPolicyControls } from './gate/GateReworkPanel.jsx';
import { useGate } from './gate/useGate.js';
import { EMPTY_REQUEST_DRAFT, resolvePortalContainer } from './gate/gateUtils.js';

const { Title, Text } = Typography;

export default function HumanGatePanel({ runId, gateId, onResolved, compact = false }) {
  const g = useGate({ runId, gateId, onResolved });
  const {
    gate,
    summary,
    takeoverReview,
    focusFilePath,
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
    userInstructions,
    takeoverPayload,
    takeoverPanelConfig,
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
    chatLoading,
    openChat,
    sendChatMessage,
    chatBottomRef,
    submitting,
    activeActionPanel,
    setActiveActionPanel,
  } = g;

  const [portalContainer, setPortalContainer] = useState(() => resolvePortalContainer());

  useEffect(() => {
    const handleFullscreenChange = () => setPortalContainer(resolvePortalContainer());
    document.addEventListener('fullscreenchange', handleFullscreenChange);
    handleFullscreenChange();
    return () => {
      document.removeEventListener('fullscreenchange', handleFullscreenChange);
    };
  }, []);

  return (
    <ConfigProvider getPopupContainer={() => portalContainer || document.body}>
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
            <Title level={3} style={{ margin: 0 }}>Human Gate</Title>
          </div>
        </div>
      )}

      <Card className="human-approval-summary">
        <div className="human-approval-summary-row">
          <Space size={16} wrap>
            <Text strong>{summary.files_changed || 0} files changed</Text>
            <Text style={{ color: '#16a34a' }}>+{summary.added_lines || 0}</Text>
            <Text style={{ color: '#dc2626' }}>-{summary.removed_lines || 0}</Text>
            <Tag>{summary.status_label || (isInput ? 'Awaiting input' : 'Ready for review')}</Tag>
            {totalFiles > 0 && (
              <span className="hg-viewed-progress">
                <Progress
                  percent={Math.round((viewedCount / totalFiles) * 100)}
                  size="small"
                  style={{ width: 100, marginBottom: 0 }}
                  format={() => `${viewedCount}/${totalFiles}`}
                />
              </span>
            )}
          </Space>
          {!isGateWaitingForAnotherRole && (
            <Space className="human-approval-summary-actions">
              <Button size="small" type="primary" icon={<CommentOutlined />} onClick={openChat}>Ask Agent</Button>
              {isTakeoverInProgress && (
                <Button size="small" icon={<ReloadOutlined />} onClick={refresh} loading={loading}>
                  Pull Diff
                </Button>
              )}
              {isApproval && !isTakeoverInProgress && (
                <Button size="small" type="primary" onClick={() => setActiveActionPanel('approve')}>Approve</Button>
              )}
              {isInput && (
                <Button
                  size="small"
                  onClick={submitInput}
                  loading={submitting === 'submit'}
                  type="primary"
                >
                  Submit input
                </Button>
              )}
              {canUseRework && !isTakeoverInProgress && (
                <Button size="small" type="default" danger onClick={() => setActiveActionPanel('rework')}>Rework</Button>
              )}
              {canStartTakeover && (
                <Button
                  size="small"
                  onClick={() => setTakeoverPanelMode('start')}
                >
                  Human Takeover
                </Button>
              )}
              {canContinueTakeover && (
                <Button
                  size="small"
                  type="primary"
                  onClick={() => setTakeoverPanelMode('continue')}
                >
                  End Takeover
                </Button>
              )}
            </Space>
          )}
        </div>
      </Card>

      <Row gutter={[16, 16]} className="human-gate-main-row">
        <Col xs={24} lg={6} className="human-gate-sidebar-col">
          <div className="human-gate-sidebar-stack">
            <Card title="Node instruction" className="human-gate-node-instruction-card">
              <pre className="human-gate-main-instruction-content">
                {userInstructions || '—'}
              </pre>
            </Card>
          </div>
        </Col>

        <Col xs={24} lg={18} className="human-gate-main-col">
          <Card className="human-gate-main-card" styles={{ body: { padding: 0, height: '100%' } }}>
            {isGateWaitingForAnotherRole ? (
              <div className="human-gate-fill-pane" style={{ display: 'grid', placeItems: 'center', padding: 24 }}>
                <Alert
                  type="error"
                  showIcon
                  message={gateRoleWarningText}
                  description={`Only ${gateAssigneeRoleLabel} can continue this gate.`}
                  style={{ maxWidth: 560 }}
                />
              </div>
            ) : showTakeoverEmptyDiffState ? (
              <GateTakeoverEmptyDiff />
            ) : (
              <div style={{ height: '100%', minHeight: 0 }}>
                <CodeChangesWorkbench
                  dataSource={gateDataSource}
                  refreshKey={workbenchRefreshKey}
                  showFullTree={false}
                  editMode="buffered"
                  filterPaths={isInput ? editablePaths : null}
                  viewedTracking
                  onViewedChange={handleViewedChange}
                  onSelectPath={setSelectedPath}
                  onBufferChange={handleBufferChange}
                  forms={isInput}
                  decorations={reworkDecorations}
                  contextMenu={canUseRework ? openAddRequestFromContext : undefined}
                  focusPath={focusFilePath || undefined}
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
          setRequestDraft(EMPTY_REQUEST_DRAFT);
        }}
        getContainer={portalContainer || document.body}
      />

      <Drawer
        title={activeActionPanel === 'approve' ? 'Approve Project Changes' : 'Request Project Rework'}
        placement="right"
        width={460}
        getContainer={portalContainer || document.body}
        open={activeActionPanel !== null}
        onClose={() => setActiveActionPanel(null)}
      >
        <div className="human-gate-drawer-content">
          <div className="human-gate-drawer-body">
            <div className="human-gate-drawer-hero">
              <Text className="human-gate-drawer-kicker">Current action</Text>
              <Text className="human-gate-drawer-title">
                {activeActionPanel === 'approve'
                  ? 'You are approving this human gate.'
                  : 'You are requesting rework for this human gate.'}
              </Text>
              {activeActionPanel === 'rework' && keepChanges && (
                <Text className="human-gate-drawer-alert is-danger">
                  Attention! All current changes will be committed; next gates will show only requested modifications.
                </Text>
              )}
              {activeActionPanel === 'rework' && !keepChanges && (
                <Text className="human-gate-drawer-alert is-warning">
                  Attention! Changes will be rolled back to the latest checkpoint before rework.
                </Text>
              )}
            </div>

            {activeActionPanel === 'approve' && (
              <Space direction="vertical" size={12} style={{ width: '100%' }}>
                <Text className="muted">Comment</Text>
                <Input.TextArea
                  rows={4}
                  value={approveComment}
                  onChange={(event) => setApproveComment(event.target.value)}
                />
              </Space>
            )}

            {activeActionPanel === 'rework' && (
              <Space direction="vertical" size={12} style={{ width: '100%' }}>
                {canUseRework && (
                  <>
                    <Text className="muted">Rework requests</Text>
                    <ReworkRequestList requests={reworkRequests} onRemove={removeReworkRequest} />
                  </>
                )}

                <Text className="muted">Instruction</Text>
                <Input.TextArea
                  rows={3}
                  value={reworkInstruction}
                  onChange={(event) => setReworkInstruction(event.target.value)}
                />

                <ReworkPolicyControls
                  keepChanges={keepChanges}
                  onKeepChangesToggle={handleKeepChangesToggle}
                  submitting={submitting}
                  reworkMode={reworkMode}
                  reworkDiscardBlocked={reworkDiscardBlocked}
                  reworkDiscardBlockedReason={reworkDiscardBlockedReason}
                  showSessionPolicySelector={showSessionPolicySelector}
                  reworkSessionPolicy={reworkSessionPolicy}
                  onSessionPolicyChange={setReworkSessionPolicy}
                  effectiveSessionPolicy={effectiveSessionPolicy}
                  isSharedRunSessionMode={isSharedRunSessionMode}
                />

                <Text className="muted">Comment</Text>
                <Input.TextArea
                  rows={2}
                  value={reworkComment}
                  onChange={(event) => setReworkComment(event.target.value)}
                />
              </Space>
            )}
          </div>

          <div className="human-gate-drawer-footer">
            {activeActionPanel === 'approve' && (
              <Button
                type="primary"
                onClick={async () => {
                  const ok = await approve();
                  if (!ok) return;
                  setActiveActionPanel(null);
                }}
                loading={submitting === 'approve'}
              >
                Approve
              </Button>
            )}
            {activeActionPanel === 'rework' && (
              <Button
                type="default"
                onClick={async () => {
                  const ok = await requestRework();
                  if (!ok) return;
                  setActiveActionPanel(null);
                }}
                loading={submitting === 'rework'}
                disabled={!canSubmitRework}
              >
                Request rework
              </Button>
            )}
          </div>
        </div>
      </Drawer>

      <GateTakeoverPanel
        mode={takeoverPanelMode}
        config={takeoverPanelConfig}
        payload={takeoverPayload}
        takeoverReview={takeoverReview}
        comment={takeoverComment}
        onCommentChange={setTakeoverComment}
        expectedRemoteHeadSha={takeoverExpectedRemoteHeadSha}
        onExpectedRemoteHeadShaChange={setTakeoverExpectedRemoteHeadSha}
        submitting={submitting}
        onClose={() => setTakeoverPanelMode(null)}
        onSubmit={() => (takeoverPanelMode === 'continue' ? continueTakeover() : startTakeover())}
        getContainer={portalContainer || document.body}
      />

      <GateChat
        open={chatOpen}
        onClose={() => setChatOpen(false)}
        history={chatHistory}
        input={chatInput}
        onInputChange={setChatInput}
        loading={chatLoading}
        onSend={sendChatMessage}
        bottomRef={chatBottomRef}
        getContainer={portalContainer || document.body}
      />
      </div>
    </ConfigProvider>
  );
}
