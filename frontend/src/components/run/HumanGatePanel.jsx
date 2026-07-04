import { useEffect, useState } from 'react';
import {
  Alert,
  Button,
  Card,
  Col,
  Collapse,
  ConfigProvider,
  Drawer,
  Empty,
  Input,
  Modal,
  Progress,
  Row,
  Select,
  Space,
  Switch,
  Tag,
  Typography,
} from 'antd';
import {
  CommentOutlined,
  DeleteOutlined,
  ReloadOutlined,
  SendOutlined,
} from '@ant-design/icons';
import HeaderBreadcrumbChipsPortal from '../HeaderBreadcrumbChipsPortal.jsx';
import StatusTag from '../StatusTag.jsx';
import CodeChangesWorkbench from '../code/CodeChangesWorkbench.jsx';
import { useGate } from './gate/useGate.js';
import {
  DISCARD_DESTRUCTIVE_WARNING,
  EMPTY_REQUEST_DRAFT,
  shortSha,
  formatRange,
  resolvePortalContainer,
} from './gate/gateUtils.js';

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
    isDiscardPolicy,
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

  const reworkItems = reworkRequests.map((request, idx) => ({
    key: request.id,
    label: `#${idx + 1} • ${request.path} • ${request.scope}`,
    extra: (
      <Button
        type="text"
        danger
        size="small"
        icon={<DeleteOutlined />}
        onClick={(event) => {
          event.stopPropagation();
          removeReworkRequest(request.id);
        }}
      />
    ),
    children: (
      <Space direction="vertical" size={8} style={{ width: '100%' }}>
        {request.range && <Text type="secondary">Range: {formatRange(request.range)}</Text>}
        <Text><Text strong>Instruction:</Text> {request.instruction}</Text>
        {request.selectedText && (
          <pre className="code-block" style={{ margin: 0, maxHeight: 220, overflow: 'auto' }}>{request.selectedText}</pre>
        )}
      </Space>
    ),
  }));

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
              <div className="human-gate-fill-pane" style={{ display: 'grid', placeItems: 'center', padding: 24 }}>
                <Empty
                  image={Empty.PRESENTED_IMAGE_SIMPLE}
                  description={(
                    <Space direction="vertical" size={6} style={{ maxWidth: 520 }}>
                      <Text strong>Diff is empty for now</Text>
                      <Text type="secondary">
                        Make changes in the remote repository, commit and push them, then click Pull Diff here to load the latest changes.
                      </Text>
                    </Space>
                  )}
                />
              </div>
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

      <Modal
        title="Request Rework"
        open={addRequestModalOpen}
        getContainer={portalContainer || document.body}
        onCancel={() => {
          setAddRequestModalOpen(false);
          setRequestDraft(EMPTY_REQUEST_DRAFT);
        }}
        onOk={addReworkRequest}
        okText="Add request"
        okButtonProps={{ disabled: !(requestDraft.instruction || '').trim() }}
      >
        {requestDraft.scope === 'selection' ? (
          <Space direction="vertical" size={10} style={{ width: '100%' }}>
            <Text>Rework will be requested only for the selected code fragment.</Text>
            <pre className="code-block" style={{ margin: 0, maxHeight: 220, overflow: 'auto' }}>{requestDraft.selectedText || '—'}</pre>
            <Input.TextArea
              rows={4}
              value={requestDraft.instruction}
              onChange={(event) => setRequestDraft((prev) => ({ ...prev, instruction: event.target.value }))}
              placeholder="Describe what should be reworked in this fragment"
            />
          </Space>
        ) : (
          <Space direction="vertical" size={10} style={{ width: '100%' }}>
            <Text>Rework will be requested for the whole file.</Text>
            <Input.TextArea
              rows={4}
              value={requestDraft.instruction}
              onChange={(event) => setRequestDraft((prev) => ({ ...prev, instruction: event.target.value }))}
              placeholder="Describe what should be reworked in the file"
            />
          </Space>
        )}
      </Modal>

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
                    {reworkRequests.length === 0 ? (
                      <Text type="secondary">No rework requests added yet.</Text>
                    ) : (
                      <Collapse items={reworkItems} />
                    )}
                  </>
                )}

                <Text className="muted">Instruction</Text>
                <Input.TextArea
                  rows={3}
                  value={reworkInstruction}
                  onChange={(event) => setReworkInstruction(event.target.value)}
                />

                <Text className="muted">Changes handling policy</Text>
                <div style={{ display: 'grid', gap: 6 }}>
                  <Tag color={isDiscardPolicy ? 'orange' : 'blue'} style={{ width: 'fit-content' }}>
                    {isDiscardPolicy ? 'Discard to checkpoint' : 'Keep changes'}
                  </Tag>
                  <Switch
                    checked={keepChanges}
                    onChange={handleKeepChangesToggle}
                    disabled={submitting !== null}
                    checkedChildren="Keep"
                    unCheckedChildren="Discard"
                    style={{ width: 'fit-content' }}
                  />
                  {reworkDiscardBlocked && (
                    <Text type="danger">{reworkDiscardBlockedReason}</Text>
                  )}
                  {!reworkDiscardBlocked && isDiscardPolicy && (
                    <Text type="warning">{DISCARD_DESTRUCTIVE_WARNING}</Text>
                  )}
                </div>

                <Text className="muted">Session policy</Text>
                {showSessionPolicySelector ? (
                  <Select
                    value={reworkSessionPolicy}
                    onChange={setReworkSessionPolicy}
                    disabled={submitting !== null}
                    options={[
                      { value: 'resume_previous_session', label: 'Resume Previous Session' },
                      { value: 'new_session', label: 'Start New Session' },
                    ]}
                  />
                ) : (
                  <div style={{ display: 'grid', gap: 6 }}>
                    <Tag style={{ width: 'fit-content' }}>
                      {effectiveSessionPolicy === 'new_session' ? 'Start New Session' : 'Resume Previous Session'}
                    </Tag>
                    {keepChanges && isSharedRunSessionMode && (
                      <Text type="secondary">Session mode is fixed at run level.</Text>
                    )}
                  </div>
                )}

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

      <Drawer
        title={takeoverPanelConfig?.drawerTitle || 'Human Takeover'}
        placement="right"
        width={460}
        getContainer={portalContainer || document.body}
        open={takeoverPanelMode !== null}
        onClose={() => setTakeoverPanelMode(null)}
      >
        <div className="human-gate-drawer-content">
          <div className="human-gate-drawer-body">
            <div className="human-gate-drawer-hero">
              <Text className="human-gate-drawer-kicker">{takeoverPanelConfig?.kicker || 'Current action'}</Text>
              <Text className="human-gate-drawer-title">{takeoverPanelConfig?.title || 'Human takeover action'}</Text>
              {takeoverPanelConfig?.description && (
                <Text className="human-gate-drawer-copy">{takeoverPanelConfig.description}</Text>
              )}
              {takeoverPanelConfig?.followUp && (
                <Text className="human-gate-drawer-copy">{takeoverPanelConfig.followUp}</Text>
              )}
            </div>

            <Space direction="vertical" size={12} style={{ width: '100%' }}>
              {takeoverPayload.takeover_branch && (
                <>
                  <Text className="muted">Takeover branch</Text>
                  <Tag className="mono" style={{ width: 'fit-content' }}>{takeoverPayload.takeover_branch}</Tag>
                </>
              )}

              {(takeoverPayload.takeover_base_head_sha || takeoverReview.baseHeadSha) && (
                <>
                  <Text className="muted">Base HEAD</Text>
                  <Tag className="mono" style={{ width: 'fit-content' }}>
                    {shortSha(takeoverPayload.takeover_base_head_sha || takeoverReview.baseHeadSha)}
                  </Tag>
                </>
              )}

              {takeoverPanelConfig?.showExpectedRemoteHeadSha && (
                <>
                  <Text className="muted">Expected remote HEAD SHA</Text>
                  <Input
                    value={takeoverExpectedRemoteHeadSha}
                    onChange={(event) => setTakeoverExpectedRemoteHeadSha(event.target.value)}
                    placeholder={takeoverReview.headSha || 'Optional verification SHA'}
                  />
                  <Text type="secondary">
                    Optional. Use this to verify that the remote branch still points to the commit you reviewed.
                  </Text>
                </>
              )}

              <Text className="muted">Comment</Text>
              <Input.TextArea
                value={takeoverComment}
                onChange={(event) => setTakeoverComment(event.target.value)}
                placeholder="Comment for takeover audit trail"
                autoSize={{ minRows: 2, maxRows: 4 }}
              />
            </Space>
          </div>

          <div className="human-gate-drawer-footer">
            <Button
              type="primary"
              onClick={async () => {
                const ok = takeoverPanelMode === 'continue'
                  ? await continueTakeover()
                  : await startTakeover();
                if (!ok) {
                  return;
                }
                setTakeoverPanelMode(null);
              }}
              loading={submitting === takeoverPanelConfig?.submitAction}
            >
              {takeoverPanelConfig?.submitText || 'Confirm'}
            </Button>
          </div>
        </div>
      </Drawer>

      <Drawer
        title="Ask agent"
        placement="right"
        width={480}
        getContainer={portalContainer || document.body}
        open={chatOpen}
        onClose={() => setChatOpen(false)}
        styles={{ body: { display: 'flex', flexDirection: 'column', padding: 0, height: '100%' } }}
      >
        <div style={{ flex: 1, overflowY: 'auto', padding: '16px 16px 0' }}>
          {chatHistory.length === 0 && !chatLoading && (
            <Text type="secondary">Ask any question about the changes made by the agent.</Text>
          )}
          {chatHistory.map((msg) => (
            <div
              key={msg.id}
              style={{
                marginBottom: 12,
                display: 'flex',
                flexDirection: 'column',
                alignItems: msg.role === 'user' ? 'flex-end' : 'flex-start',
              }}
            >
              <div
                style={{
                  maxWidth: '85%',
                  padding: '8px 12px',
                  borderRadius: 8,
                  background: msg.role === 'user' ? 'var(--primary)' : 'var(--surface-2)',
                  color: msg.role === 'user' ? 'var(--btn-primary-text)' : 'var(--text)',
                  whiteSpace: 'pre-wrap',
                  wordBreak: 'break-word',
                  fontSize: 13,
                }}
              >
                {msg.content}
              </div>
            </div>
          ))}
          {chatLoading && (
            <div style={{ marginBottom: 12 }}>
              <Text type="secondary" style={{ fontSize: 12 }}>Agent is thinking…</Text>
            </div>
          )}
          <div ref={chatBottomRef} />
        </div>
        <div style={{ padding: 12, borderTop: '1px solid var(--border)' }}>
          <Input.TextArea
            rows={3}
            value={chatInput}
            onChange={(e) => setChatInput(e.target.value)}
            placeholder="Ask about the changes…"
            disabled={chatLoading}
            onKeyDown={(e) => {
              if (e.key === 'Enter' && (e.ctrlKey || e.metaKey)) {
                e.preventDefault();
                sendChatMessage();
              }
            }}
            style={{ marginBottom: 8 }}
          />
          <Button
            type="primary"
            icon={<SendOutlined />}
            onClick={sendChatMessage}
            loading={chatLoading}
            disabled={!chatInput.trim()}
            block
          >
            Send
          </Button>
        </div>
      </Drawer>
      </div>
    </ConfigProvider>
  );
}
