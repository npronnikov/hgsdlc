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
import { ReloadOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { TESTIDS } from '@shared/index';
import { takeoverModeLabel } from '../model/gateUtils';
import type {
  ReworkRequest,
  SubmittingKind,
  TakeoverCompletionMode,
  TakeoverStartMode,
} from '../model/types';
import { ReworkRequestList, ReworkPolicyControls } from './GateReworkPanel';

const { Text } = Typography;

const TAKEOVER_START_MODE_BY_MENU_KEY: Record<string, TakeoverStartMode> = {
  local: 'local',
  ide: 'ide',
};

const TAKEOVER_COMPLETION_MODE_BY_MENU_KEY: Record<string, TakeoverCompletionMode> = {
  with_approval: 'approve_and_continue',
  without_approval: 'return_to_gate',
};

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
  onPullDiff: () => void;
  onApproveOpen: () => void;
  onReworkOpen: () => void;
  onSubmitInput: () => void;
  onTakeoverStart: (mode: TakeoverStartMode) => void;
  onTakeoverEnd: (completionMode: TakeoverCompletionMode) => void;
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
  const { t } = useTranslation();
  return (
    <>
      <Card className="human-approval-summary" data-testid={TESTIDS.gate.summaryCard}>
        <div className="human-approval-summary-row">
          <Space size={16} wrap>
            <Text strong>{t('gate.filesChanged', { count: summary.files_changed || 0 })}</Text>
            <Text style={{ color: '#16a34a' }}>+{summary.added_lines || 0}</Text>
            <Text style={{ color: '#dc2626' }}>-{summary.removed_lines || 0}</Text>
            <Tag>{summary.status_label || (isInput ? t('gate.awaitingInput') : t('gate.readyForReview'))}</Tag>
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
              {isTakeoverInProgress && showPullDiff && (
                <Button size="small" icon={<ReloadOutlined />} onClick={onPullDiff} loading={loading}>
                  {t('gate.pullDiff')}
                </Button>
              )}
              {isApproval && !isTakeoverInProgress && (
                <Button
                  size="small"
                  type="primary"
                  data-testid={TESTIDS.gate.approveOpen}
                  onClick={onApproveOpen}
                >
                  {t('common.approve')}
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
                  {t('gate.submitInput')}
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
                  {t('gate.rework')}
                </Button>
              )}
              {canStartTakeover && (
                <Dropdown
                  trigger={['click']}
                  menu={{
                    items: [
                      { key: 'local', label: t(takeoverModeLabel('local')) },
                      { key: 'ide', label: t(takeoverModeLabel('ide')) },
                    ] satisfies MenuProps['items'],
                    onClick: ({ key }) => {
                      const takeoverStartMode = TAKEOVER_START_MODE_BY_MENU_KEY[key];
                      if (takeoverStartMode) onTakeoverStart(takeoverStartMode);
                    },
                  }}
                >
                  <Button size="small" data-testid={TESTIDS.gate.takeoverStart}>
                    {t('gate.humanTakeover')}
                  </Button>
                </Dropdown>
              )}
              {canContinueTakeover && (
                <Dropdown
                  trigger={['click']}
                  menu={{
                    items: [
                      { key: 'with_approval', label: t('gate.endTakeoverWithApproval') },
                      { key: 'without_approval', label: t('gate.endTakeoverWithoutApproval') },
                    ] satisfies MenuProps['items'],
                    onClick: ({ key }) => {
                      const completionMode = TAKEOVER_COMPLETION_MODE_BY_MENU_KEY[key];
                      if (completionMode) onTakeoverEnd(completionMode);
                    },
                  }}
                >
                  <Button size="small" type="primary" data-testid={TESTIDS.gate.takeoverEnd}>
                    {t('gate.endTakeover')}
                  </Button>
                </Dropdown>
              )}
            </Space>
          )}
        </div>
      </Card>

      <Drawer
        data-testid={TESTIDS.gate.actionDrawer}
        title={
          activeActionPanel === 'approve'
            ? t('gate.approveProjectChanges')
            : t('gate.requestProjectRework')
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
              <Text className="human-gate-drawer-kicker">{t('gate.currentAction')}</Text>
              <Text className="human-gate-drawer-title">
                {activeActionPanel === 'approve'
                  ? t('gate.approvingGate')
                  : t('gate.requestingRework')}
              </Text>
              {activeActionPanel === 'rework' && keepChanges && (
                <Text className="human-gate-drawer-alert is-danger">
                  {t('gate.approveKeepAlert')}
                </Text>
              )}
              {activeActionPanel === 'rework' && !keepChanges && (
                <Text className="human-gate-drawer-alert is-warning">
                  {t('gate.reworkDiscardAlert')}
                </Text>
              )}
            </div>

            {activeActionPanel === 'approve' && (
              <Space direction="vertical" size={12} style={{ width: '100%' }}>
                <Text className="muted">{t('gate.comment')}</Text>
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
                    <Text className="muted">{t('gate.reworkRequestsLabel')}</Text>
                    <ReworkRequestList requests={reworkRequests} onRemove={onRemoveReworkRequest} />
                  </>
                )}

                <Text className="muted">{t('gate.instruction')}</Text>
                <Input.TextArea
                  className="instruction-textarea"
                  rows={4}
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

                <Text className="muted">{t('gate.comment')}</Text>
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
                {t('common.approve')}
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
                {t('gate.requestReworkBtn')}
              </Button>
            )}
          </div>
        </div>
      </Drawer>
    </>
  );
}

export default GateActionRail;
