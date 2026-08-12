import type { MenuProps } from 'antd';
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
import { CommentOutlined, ReloadOutlined } from '@ant-design/icons';
import { TESTIDS } from '@shared/index';
import type { ReworkRequest, SubmittingKind } from '../model/types';
import { ReworkRequestList, ReworkPolicyControls } from './GateReworkPanel';

const { Text } = Typography;

// Верхняя summary-панель (файлы/строки/статус/viewed-progress + кнопки-триггеры) и
// approve/rework Drawer — вынесено 1:1 из HumanGatePanel.jsx. Rail только рендерит кнопки и
// вызывает колбэки/сеттеры открытия — сами drawer'ы takeover/chat остаются в GatePanel.
export interface GateActionRailProps {
  summary: {
    files_changed?: number;
    added_lines?: number;
    removed_lines?: number;
    status_label?: string;
  };
  viewedCount: number;
  totalFiles: number;
  isGateWaitingForAnotherRole: boolean;
  isApproval: boolean;
  isInput: boolean;
  canUseRework: boolean;
  isTakeoverInProgress: boolean;
  canStartTakeover: boolean;
  canContinueTakeover: boolean;
  showPullDiff: boolean;
  submitting: SubmittingKind;
  loading: boolean;
  onAskAgent: () => void;
  onPullDiff: () => void;
  onApproveOpen: () => void;
  onReworkOpen: () => void;
  onSubmitInput: () => void;
  onTakeoverStart: (mode: 'local' | 'ide') => void;
  onTakeoverEnd: () => void;
  activeActionPanel: 'approve' | 'rework' | null;
  onActionPanelClose: () => void;
  approveComment: string;
  onApproveCommentChange: (value: string) => void;
  onApprove: () => void;
  reworkComment: string;
  onReworkCommentChange: (value: string) => void;
  reworkInstruction: string;
  onReworkInstructionChange: (value: string) => void;
  reworkRequests: ReworkRequest[];
  onRemoveReworkRequest: (id: string) => void;
  canSubmitRework: boolean;
  onRequestRework: () => void;
  keepChanges: boolean;
  onKeepChangesToggle: (checked: boolean) => void;
  reworkMode: 'keep' | 'discard';
  reworkDiscardBlocked: boolean;
  reworkDiscardBlockedReason: string;
  showSessionPolicySelector: boolean;
  reworkSessionPolicy: string;
  onSessionPolicyChange: (value: string) => void;
  effectiveSessionPolicy: string;
  isSharedRunSessionMode: boolean;
  getContainer: false | HTMLElement;
}

export function GateActionRail({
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
  showPullDiff,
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
}: GateActionRailProps): JSX.Element {
  return (
    <>
      <Card className="human-approval-summary" data-testid={TESTIDS.gate.summaryCard}>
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
              <Button size="small" type="primary" icon={<CommentOutlined />} onClick={onAskAgent}>
                Ask Agent
              </Button>
              {isTakeoverInProgress && showPullDiff && (
                <Button size="small" icon={<ReloadOutlined />} onClick={onPullDiff} loading={loading}>
                  Pull Diff
                </Button>
              )}
              {isApproval && !isTakeoverInProgress && (
                <Button
                  size="small"
                  type="primary"
                  data-testid={TESTIDS.gate.approveOpen}
                  onClick={onApproveOpen}
                >
                  Approve
                </Button>
              )}
              {isInput && (
                <Button
                  size="small"
                  data-testid={TESTIDS.gate.submitInput}
                  onClick={onSubmitInput}
                  loading={submitting === 'submit'}
                  type="primary"
                >
                  Submit input
                </Button>
              )}
              {canUseRework && !isTakeoverInProgress && (
                <Button
                  size="small"
                  type="default"
                  danger
                  data-testid={TESTIDS.gate.reworkOpen}
                  onClick={onReworkOpen}
                >
                  Rework
                </Button>
              )}
              {canStartTakeover && (
                <Dropdown
                  trigger={['click']}
                  menu={{
                    items: [
                      { key: 'local', label: 'Browser Editor' },
                      { key: 'ide', label: 'External IDE' },
                    ] as unknown as MenuProps['items'],
                    onClick: ({ key }) => onTakeoverStart(key as 'local' | 'ide'),
                  }}
                >
                  <Button size="small" data-testid={TESTIDS.gate.takeoverStart}>
                    Human Takeover
                  </Button>
                </Dropdown>
              )}
              {canContinueTakeover && (
                <Button
                  size="small"
                  type="primary"
                  data-testid={TESTIDS.gate.takeoverEnd}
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
        data-testid={TESTIDS.gate.actionDrawer}
        title={
          activeActionPanel === 'approve' ? 'Approve Project Changes' : 'Request Project Rework'
        }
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
                  Attention! All current changes will be committed; next gates will show only
                  requested modifications.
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
                  autoSize={{ minRows: 4, maxRows: 12 }}
                  data-testid={TESTIDS.gate.approveComment}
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
                  autoSize={{ minRows: 4, maxRows: 12 }}
                  data-testid={TESTIDS.gate.reworkInstruction}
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
                  autoSize={{ minRows: 4, maxRows: 12 }}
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
                data-testid={TESTIDS.gate.approveConfirm}
                onClick={onApprove}
                loading={submitting === 'approve'}
              >
                Approve
              </Button>
            )}
            {activeActionPanel === 'rework' && (
              <Button
                type="default"
                data-testid={TESTIDS.gate.reworkConfirm}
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

export default GateActionRail;
