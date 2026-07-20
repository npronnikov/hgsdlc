import {
  Button,
  Card,
  Dropdown,
  Drawer,
  Input,
  Progress,
  Space,
  Tag,
  Typography,
} from 'antd';
import {
  CommentOutlined,
  ReloadOutlined,
} from '@ant-design/icons';
import { ReworkRequestList, ReworkPolicyControls } from './GateReworkPanel.jsx';

const { Text } = Typography;

// Верхняя summary-панель (файлы/строки/статус/viewed-progress + кнопки-триггеры) и
// approve/rework Drawer — вынесено 1:1 из HumanGatePanel.jsx. Rail только рендерит кнопки и
// вызывает колбэки/сеттеры открытия — сами drawer'ы takeover/chat остаются в HumanGatePanel.
export default function GateActionRail({
  summary,
  viewedCount,
  totalFiles,
  isGateWaitingForAnotherRole,
  isApproval,
  isInput,
  canUseRework,
  isTakeoverInProgress,
  canStartTakeover,
  canContinueTakeover,
  submitting,
  loading,
  onAskAgent,
  onPullDiff,
  onApproveOpen,
  onReworkOpen,
  onSubmitInput,
  onTakeoverStart,
  onTakeoverEnd,
  activeActionPanel,
  onActionPanelClose,
  approveComment,
  onApproveCommentChange,
  onApprove,
  reworkComment,
  onReworkCommentChange,
  reworkInstruction,
  onReworkInstructionChange,
  reworkRequests,
  onRemoveReworkRequest,
  canSubmitRework,
  onRequestRework,
  keepChanges,
  onKeepChangesToggle,
  reworkMode,
  reworkDiscardBlocked,
  reworkDiscardBlockedReason,
  showSessionPolicySelector,
  reworkSessionPolicy,
  onSessionPolicyChange,
  effectiveSessionPolicy,
  isSharedRunSessionMode,
  getContainer,
}) {
  return (
    <>
      <Card className="human-approval-summary" data-testid="gate-summary-card">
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
              <Button size="small" type="primary" icon={<CommentOutlined />} onClick={onAskAgent}>Ask Agent</Button>
              {isTakeoverInProgress && (
                <Button size="small" icon={<ReloadOutlined />} onClick={onPullDiff} loading={loading}>
                  Pull Diff
                </Button>
              )}
              {isApproval && !isTakeoverInProgress && (
                <Button size="small" type="primary" data-testid="gate-approve-open" onClick={onApproveOpen}>Approve</Button>
              )}
              {isInput && (
                <Button
                  size="small"
                  data-testid="gate-submit-input"
                  onClick={onSubmitInput}
                  loading={submitting === 'submit'}
                  type="primary"
                >
                  Submit input
                </Button>
              )}
              {canUseRework && !isTakeoverInProgress && (
                <Button size="small" type="default" danger data-testid="gate-rework-open" onClick={onReworkOpen}>Rework</Button>
              )}
              {canStartTakeover && (
                <Dropdown
                  trigger={['click']}
                  menu={{
                    items: [
                      { key: 'local', label: 'Browser Editor' },
                      { key: 'ide', label: 'External IDE' },
                    ],
                    onClick: ({ key }) => onTakeoverStart(key),
                  }}
                >
                  <Button
                    size="small"
                    data-testid="gate-takeover-start"
                  >
                    Human Takeover
                  </Button>
                </Dropdown>
              )}
              {canContinueTakeover && (
                <Button
                  size="small"
                  type="primary"
                  data-testid="gate-takeover-end"
                  onClick={onTakeoverEnd}
                >
                  End Takeover
                </Button>
              )}
            </Space>
          )}
        </div>
      </Card>

      <Drawer
        data-testid="gate-action-drawer"
        title={activeActionPanel === 'approve' ? 'Approve Project Changes' : 'Request Project Rework'}
        placement="right"
        width={460}
        getContainer={getContainer}
        open={activeActionPanel !== null}
        onClose={onActionPanelClose}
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
                  data-testid="gate-approve-comment"
                  value={approveComment}
                  onChange={(event) => onApproveCommentChange(event.target.value)}
                />
              </Space>
            )}

            {activeActionPanel === 'rework' && (
              <Space direction="vertical" size={12} style={{ width: '100%' }}>
                {canUseRework && (
                  <>
                    <Text className="muted">Rework requests</Text>
                    <ReworkRequestList requests={reworkRequests} onRemove={onRemoveReworkRequest} />
                  </>
                )}

                <Text className="muted">Instruction</Text>
                <Input.TextArea
                  rows={3}
                  data-testid="gate-rework-instruction"
                  value={reworkInstruction}
                  onChange={(event) => onReworkInstructionChange(event.target.value)}
                />

                <ReworkPolicyControls
                  keepChanges={keepChanges}
                  onKeepChangesToggle={onKeepChangesToggle}
                  submitting={submitting}
                  reworkMode={reworkMode}
                  reworkDiscardBlocked={reworkDiscardBlocked}
                  reworkDiscardBlockedReason={reworkDiscardBlockedReason}
                  showSessionPolicySelector={showSessionPolicySelector}
                  reworkSessionPolicy={reworkSessionPolicy}
                  onSessionPolicyChange={onSessionPolicyChange}
                  effectiveSessionPolicy={effectiveSessionPolicy}
                  isSharedRunSessionMode={isSharedRunSessionMode}
                />

                <Text className="muted">Comment</Text>
                <Input.TextArea
                  rows={2}
                  value={reworkComment}
                  onChange={(event) => onReworkCommentChange(event.target.value)}
                />
              </Space>
            )}
          </div>

          <div className="human-gate-drawer-footer">
            {activeActionPanel === 'approve' && (
              <Button
                type="primary"
                data-testid="gate-approve-confirm"
                onClick={onApprove}
                loading={submitting === 'approve'}
              >
                Approve
              </Button>
            )}
            {activeActionPanel === 'rework' && (
              <Button
                type="default"
                data-testid="gate-rework-confirm"
                onClick={onRequestRework}
                loading={submitting === 'rework'}
                disabled={!canSubmitRework}
              >
                Request rework
              </Button>
            )}
          </div>
        </div>
      </Drawer>
    </>
  );
}
