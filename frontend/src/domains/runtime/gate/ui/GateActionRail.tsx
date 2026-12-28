import { usePermissionVisibility } from '@shared/rbac/PermissionVisibility';
import { useEffect, useState } from 'react';
import type { ReactNode } from 'react';
import type { MenuProps } from 'antd';
import {
  Button,
  Card,
  Dropdown,
  Drawer,
  Input,
  Progress,
  Popover,
  Space,
  Tag,
  Tooltip,
  Typography,
} from 'antd';
import { CompressOutlined, ExpandOutlined, HolderOutlined, ReloadOutlined, UndoOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { TESTIDS } from '@shared/index';
import { takeoverModeLabel } from '../model/gateUtils';
import type {
  ReworkRequest,
  SubmittingKind,
  TakeoverCompletionMode,
  TakeoverStartMode,
} from '../model/types';
import { ReworkRequestList, ReworkPolicyControls, ReviewerReworkComments } from './GateReworkPanel';
import { GateReworkComments } from './GateReworkComments';
import { GateReviewIcon } from './GateReviewPrimitives';
import type { ReworkCommentSelectionController } from '../hooks/useReworkComments';
import type { GateReviewCommentTarget } from '../model/commentTypes';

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
  participants?: ReactNode;
  discussionHistory?: { count: number; open: boolean; onToggle: () => void };
  canReviewDecide?: boolean;
  onReviewApproveOpen?: () => void;
  onReviewReworkOpen?: () => void;
  reworkComments?: ReworkCommentSelectionController;
  onJumpToComment?: (context: GateReviewCommentTarget) => void;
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
  canApprove: boolean;
  canRework: boolean;
  canStartReview: boolean;
  actionsDisabled: boolean;
  onStartReviewApprove: () => void;
  onStartReviewRework: () => void;
  isInput: boolean;
  canSubmitInput?: boolean;
  canRetryInput?: boolean;
  canRetryRework?: boolean;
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
  onRevertInputFile?: () => void;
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
  reworkInstructionPreview?: string;
  onReworkInstructionChange: (value: string) => void;
  reworkRequests?: ReworkRequest[];
  onRemoveReworkRequest?: (id: string) => void;
  canSubmitRework: boolean;
  onRequestRework: () => void;
  keepChanges: boolean;
  onKeepChangesToggle: (checked: boolean) => void;
  reworkMode: 'keep' | 'discard';
  reworkDiscardBlocked: boolean;
  reworkDiscardBlockedReason: string;
  keepChangesForcedByFileComments?: boolean;
  showSessionPolicySelector: boolean;
  reworkSessionPolicy: string;
  onSessionPolicyChange: (value: string) => void;
  effectiveSessionPolicy: string;
  isSharedRunSessionMode: boolean;
  getContainer: false | HTMLElement;
}

export function GateActionRail({
  participants,
  discussionHistory,
  canReviewDecide = false,
  onReviewApproveOpen,
  onReviewReworkOpen,
  reworkComments,
  onJumpToComment,
  summary,
  viewedCount,
  totalFiles,
  isGateWaitingForAnotherRole,
  isApproval, canApprove, canRework, canStartReview, actionsDisabled, onStartReviewApprove, onStartReviewRework,
  isInput,
  canSubmitInput,
  canRetryInput,
  canRetryRework,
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
  onRevertInputFile,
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
  reworkInstructionPreview,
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
  keepChangesForcedByFileComments,
  showSessionPolicySelector,
  reworkSessionPolicy,
  onSessionPolicyChange,
  effectiveSessionPolicy,
  isSharedRunSessionMode,
  getContainer,
}: GateActionRailProps): JSX.Element {
  const { t } = useTranslation();
  const visible = usePermissionVisibility();
  // Выбор в подменю определяет, отправляет ли «Ок» решение на ревью или применяет напрямую.
  const [approveIntent, setApproveIntent] = useState<'review' | 'direct'>('direct');
  const [reworkIntent, setReworkIntent] = useState<'review' | 'direct'>('direct');
  const [actionPanelExpanded, setActionPanelExpanded] = useState(false);
  useEffect(() => {
    setActionPanelExpanded(false);
  }, [activeActionPanel, visible]);
  const approveViaReview = canStartReview && approveIntent === 'review';
  const reworkViaReview = canStartReview && reworkIntent === 'review';
  const isApprovalRework = isApproval && activeActionPanel === 'rework';
  const actionLabel = (label: string, testIdProps?: { 'data-testid'?: string }) => <span className="gate-review-action-copy" aria-label={label} {...testIdProps}>
    {label}
  </span>;
  const actionItems: MenuProps['items'] = [];
  if (isInput && (canSubmitInput === true || canRetryInput)) actionItems.push({
    key: 'submit', disabled: actionsDisabled,
    icon: <GateReviewIcon name="check" className="gate-review-outline-icon is-approve" />,
    label: actionLabel(t(canRetryInput ? 'gate.review.retry' : 'gate.submitInput'), { 'data-testid': TESTIDS.gate.submitInput }),
  });
  if (isApproval && !isTakeoverInProgress && canApprove && canStartReview) actionItems.push({
    key: 'approve', disabled: actionsDisabled,
    icon: <GateReviewIcon name="check" className="gate-review-outline-icon is-approve" />,
    label: actionLabel(t('gate.review.actionApprove')),
    children: [
      { key: 'approve:review', disabled: actionsDisabled,
        label: <span data-testid={TESTIDS.gate.approveReviewOpen}>{t('gate.review.withReview')}</span> },
      { key: 'approve:direct', disabled: actionsDisabled,
        label: <span data-testid={TESTIDS.gate.approveOpen}>{t('gate.review.withoutReview')}</span> },
    ],
  });
  else if (isApproval && !isTakeoverInProgress && (canApprove || canReviewDecide)) actionItems.push({
    key: 'approve', disabled: actionsDisabled,
    icon: <GateReviewIcon name="check" className="gate-review-outline-icon is-approve" />,
    label: actionLabel(t('gate.review.actionApprove'), { 'data-testid': canApprove ? TESTIDS.gate.approveOpen : undefined }),
  });
  if (isApproval && !isTakeoverInProgress && canRework && canStartReview) actionItems.push({
    key: 'rework', disabled: actionsDisabled,
    icon: <GateReviewIcon name="close" className="gate-review-outline-icon is-rework" />,
    label: actionLabel(t('gate.review.actionRework')),
    children: [
      { key: 'rework:review', disabled: actionsDisabled,
        label: <span data-testid={TESTIDS.gate.reworkReviewOpen}>{t('gate.review.withReview')}</span> },
      { key: 'rework:direct', disabled: actionsDisabled,
        label: <span data-testid={TESTIDS.gate.reworkOpen}>{t('gate.review.withoutReview')}</span> },
    ],
  });
  else if (!isTakeoverInProgress && (canRework || canReviewDecide || (isInput && canRetryRework))) actionItems.push({
    key: 'rework', disabled: actionsDisabled,
    icon: <GateReviewIcon name="close" className="gate-review-outline-icon is-rework" />,
    label: actionLabel(t(isInput && canRetryRework ? 'gate.retryRework' : 'gate.review.actionRework'), {
      'data-testid': canRework || (isInput && canRetryRework) ? TESTIDS.gate.reworkOpen : undefined,
    }),
  });
  if (isInput && canSubmitInput) {
    if (actionItems.length) actionItems.push({ type: 'divider' });
    actionItems.push({
      key: 'revert-input-file', icon: <UndoOutlined aria-hidden="true" />, disabled: actionsDisabled || !onRevertInputFile,
      label: actionLabel(t('gate.revertInputFile')),
    });
  }
  if ((canStartTakeover || canContinueTakeover) && actionItems.length) actionItems.push({ type: 'divider' });
  if (canStartTakeover) actionItems.push({ key: 'takeover', icon: <GateReviewIcon name="takeover" />,
    label: actionLabel(t('gate.humanTakeover'), { 'data-testid': TESTIDS.gate.takeoverStart }), children: [
    { key: 'takeover:local', label: t(takeoverModeLabel('local')), disabled: actionsDisabled },
    { key: 'takeover:ide', label: t(takeoverModeLabel('ide')), disabled: actionsDisabled },
  ] });
  if (canContinueTakeover) actionItems.push({ key: 'continue', icon: <GateReviewIcon name="takeover" />,
    label: actionLabel(t('gate.endTakeover'), { 'data-testid': TESTIDS.gate.takeoverEnd }), children: [
    { key: 'continue:with_approval', label: t('gate.endTakeoverWithApproval'), disabled: actionsDisabled },
    { key: 'continue:without_approval', label: t('gate.endTakeoverWithoutApproval'), disabled: actionsDisabled },
  ] });
  const refreshAction: NonNullable<MenuProps['items']>[number] = {
    key: 'refresh', icon: <ReloadOutlined />, disabled: loading,
    label: actionLabel(t(showPullDiff ? 'gate.pullDiff' : 'common.refresh')),
  };
  if (isTakeoverInProgress) {
    if (actionItems.length) actionItems.push({ type: 'divider' });
    actionItems.push(refreshAction);
  }
  const onAction: MenuProps['onClick'] = ({ key }) => {
    if (!visible) return;
    if (key === 'refresh' && isTakeoverInProgress && !loading) { onPullDiff(); return; }
    if (actionsDisabled) return;
    if (key === 'submit' && isInput && (canSubmitInput === true || canRetryInput)) onSubmitInput();
    else if (key === 'revert-input-file' && isInput && canSubmitInput) onRevertInputFile?.();
    else if (key === 'approve:review' && canStartReview) { setApproveIntent('review'); onApproveOpen(); }
    else if (key === 'approve:direct') { setApproveIntent('direct'); onApproveOpen(); }
    else if (key === 'approve') { if (canReviewDecide) onReviewApproveOpen?.(); else if (canApprove) { setApproveIntent('direct'); onApproveOpen(); } }
    else if (key === 'rework:review' && canRework && canStartReview) { setReworkIntent('review'); onReworkOpen(); }
    else if (key === 'rework:direct' && canRework) { setReworkIntent('direct'); onReworkOpen(); }
    else if (key === 'rework') {
      if (isInput && canRetryRework) onRequestRework();
      else if (canReviewDecide) onReviewReworkOpen?.();
      else if (canRework) { setReworkIntent('direct'); onReworkOpen(); }
    }
    else if (key.startsWith('takeover:') && canStartTakeover) {
      const mode = TAKEOVER_START_MODE_BY_MENU_KEY[key.slice('takeover:'.length)];
      if (mode) onTakeoverStart(mode);
    } else if (key.startsWith('continue:') && canContinueTakeover) {
      const mode = TAKEOVER_COMPLETION_MODE_BY_MENU_KEY[key.slice('continue:'.length)];
      if (mode) onTakeoverEnd(mode);
    }
  };
  const reworkPolicyControls = <ReworkPolicyControls
    variant={isApproval ? 'review' : undefined}
    keepChanges={keepChanges}
    onKeepChangesToggle={onKeepChangesToggle}
    submitting={submitting}
    reworkMode={reworkMode}
    reworkDiscardBlocked={reworkDiscardBlocked}
    reworkDiscardBlockedReason={reworkDiscardBlockedReason}
    keepChangesForcedByFileComments={keepChangesForcedByFileComments}
    showSessionPolicySelector={showSessionPolicySelector}
    reworkSessionPolicy={reworkSessionPolicy}
    onSessionPolicyChange={onSessionPolicyChange}
    effectiveSessionPolicy={effectiveSessionPolicy}
    isSharedRunSessionMode={isSharedRunSessionMode}
  />;
  const discussionHistoryButton = discussionHistory && discussionHistory.count > 0 && (
    <Tooltip title={t('gate.review.comments.history')} trigger={['hover', 'focus']}
      open={visible ? undefined : false} getPopupContainer={() => getContainer || document.body}>
      <Button icon={<GateReviewIcon name="comment" />} size={isApproval ? 'middle' : 'small'}
        type={discussionHistory.open ? 'primary' : 'default'} aria-label={t('gate.review.comments.history')}
        aria-pressed={discussionHistory.open} onClick={discussionHistory.onToggle}>
        {discussionHistory.count}
      </Button>
    </Tooltip>
  );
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
          <Space className="human-approval-summary-actions">
            {discussionHistoryButton}
            {isApproval && participants && <Popover trigger="click" placement="bottomRight" arrow={false}
              align={{ overflow: { shiftX: true, adjustX: true, adjustY: true } }}
              open={visible ? undefined : false} content={participants} overlayClassName="gate-participants-popover"
              getPopupContainer={() => getContainer || document.body}>
              <Button className="gate-review-people-button" aria-label={t('gate.review.participants')} icon={<GateReviewIcon name="user" />} />
            </Popover>}
            {(!isGateWaitingForAnotherRole || canReviewDecide || (isInput && (canRetryInput || canRetryRework))) && actionItems.length > 0 && <Dropdown
              overlayClassName="gate-review-actions-menu"
              destroyOnHidden
              trigger={['click']} open={visible ? undefined : false} menu={{ items: actionItems, onClick: onAction, triggerSubMenuAction: 'hover' }}
              getPopupContainer={() => getContainer || document.body}>
              <Button type="primary" icon={<HolderOutlined aria-hidden="true" />}
                loading={isInput && (submitting === 'submit' || submitting === 'rework')}
                disabled={isInput && actionsDisabled}>{t('gate.review.actions')} <GateReviewIcon name="down" /></Button>
            </Dropdown>}
          </Space>
        </div>
      </Card>

      <Drawer
        rootClassName={isApproval ? 'gate-review-decision-drawer' : undefined}
        rootStyle={{ display: visible ? undefined : 'none' }}
        data-testid={TESTIDS.gate.actionDrawer}
        title={
          activeActionPanel === 'approve'
            ? t('gate.approveProjectChanges')
            : t('gate.requestProjectRework')
        }
        placement="right"
        width={actionPanelExpanded ? '100%' : 460}
        extra={activeActionPanel !== null && (
          <Button
            className="flow-debugger-hide-btn"
            type="text"
            size="small"
            icon={actionPanelExpanded ? <CompressOutlined /> : <ExpandOutlined />}
            title={t(actionPanelExpanded ? 'gate.restoreActionPanel' : 'gate.expandActionPanel')}
            aria-label={t(actionPanelExpanded ? 'gate.restoreActionPanel' : 'gate.expandActionPanel')}
            aria-pressed={actionPanelExpanded}
            onClick={() => setActionPanelExpanded((expanded) => !expanded)}
          />
        )}
        getContainer={getContainer}
        open={visible && (activeActionPanel === 'approve' ? canApprove : activeActionPanel === 'rework' && canRework && !canRetryRework)}
        onClose={onActionPanelClose}
      >
        <div className={`human-gate-drawer-content${isApprovalRework ? ' gate-rework-drawer-content' : ''}`}>
          <div className="human-gate-drawer-body">
            {!isApproval && <div className="human-gate-drawer-hero">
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
            </div>}

            {activeActionPanel === 'approve' && (
              <Space direction="vertical" size={12} style={{ width: '100%' }}>
                {isApproval && <p className="gate-review-decision-note">{t('gate.review.approveHint')}</p>}
                <Text className={isApproval ? 'gate-review-field-title' : 'muted'}>{t(isApproval ? 'gate.review.approveComment' : 'gate.comment')}</Text>
                <Input.TextArea
                  aria-label={t(isApproval ? 'gate.review.approveComment' : 'gate.comment')}
                  placeholder={isApproval ? t('gate.review.optionalComment') : undefined}
                  autoSize={{ minRows: 4, maxRows: 12 }}
                  data-testid={TESTIDS.gate.approveComment}
                  value={approveComment}
                  onChange={(event) => onApproveCommentChange(event.target.value)}
                />
              </Space>
            )}

            {activeActionPanel === 'rework' && (
              <Space direction="vertical" size={12} style={{ width: '100%' }}>
                {isInput && canUseRework && onRemoveReworkRequest && (
                  <>
                    <Text className="muted">{t('gate.reworkRequestsLabel')}</Text>
                    <ReworkRequestList requests={reworkRequests ?? []} onRemove={onRemoveReworkRequest} />
                  </>
                )}

                {isApproval && reworkComments && <ReviewerReworkComments selection={reworkComments} />}
                {reworkComments && <GateReworkComments selection={reworkComments} onJump={onJumpToComment} />}
                <Text className={isApproval ? 'gate-review-field-title' : 'muted'}>{t(isApproval ? 'gate.review.reworkComments.additionalInstruction' : 'gate.instruction')}</Text>
                <Input.TextArea
                  className="instruction-textarea"
                  aria-label={t(isApproval ? 'gate.review.reworkComments.additionalInstruction' : 'gate.instruction')}
                  placeholder={isApproval ? t('gate.review.reworkComments.instructionPlaceholder') : undefined}
                  rows={isApproval ? 3 : 4}
                  data-testid={TESTIDS.gate.reworkInstruction}
                  value={reworkInstruction}
                  onChange={(event) => onReworkInstructionChange(event.target.value)}
                />

                {reworkInstructionPreview !== undefined && <details><summary>{t('gate.review.reworkComments.preview')}</summary>
                  <pre data-testid={TESTIDS.gate.reworkPreview} className="gate-discussion-code">{reworkInstructionPreview}</pre></details>}

                {!isApproval && reworkPolicyControls}

                {!isApproval && <><Text className="muted">{t('gate.comment')}</Text>
                <Input.TextArea
                  autoSize={{ minRows: 4, maxRows: 12 }}
                  value={reworkComment}
                  onChange={(event) => onReworkCommentChange(event.target.value)}
                /></>}
              </Space>
            )}
          </div>

          {isApprovalRework && <div className="gate-rework-policy-panel">{reworkPolicyControls}</div>}

          <div className={`human-gate-drawer-footer${isApproval ? ' human-gate-decision-footer' : ''}`}>
            {(activeActionPanel === 'approve' ? approveViaReview : activeActionPanel === 'rework' && reworkViaReview) && <Text className="muted human-gate-review-choice-hint">
              {t('gate.review.choiceHint')}
            </Text>}
            {activeActionPanel === 'approve' && (
              <Button
                type="primary"
                data-testid={TESTIDS.gate.approveConfirm}
                onClick={approveViaReview ? onStartReviewApprove : onApprove}
                loading={submitting === (approveViaReview ? 'start-review' : 'approve')}
                disabled={approveViaReview ? actionsDisabled : actionsDisabled || !canApprove}
              >
                {t('common.ok')}
              </Button>
            )}
            {activeActionPanel === 'rework' && (
              <Button
                type={isApproval ? 'primary' : 'default'}
                data-testid={TESTIDS.gate.reworkConfirm}
                onClick={reworkViaReview ? onStartReviewRework : onRequestRework}
                loading={submitting === (reworkViaReview ? 'start-review' : 'rework')}
                disabled={!canRework || !canSubmitRework || actionsDisabled}
              >
                {t(isApproval ? 'common.ok' : 'gate.requestReworkBtn')}
              </Button>
            )}
          </div>
        </div>
      </Drawer>
    </>
  );
}

export default GateActionRail;
