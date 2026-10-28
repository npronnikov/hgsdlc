import { usePermissionVisibility } from '@shared/rbac/PermissionVisibility';
import { useId } from 'react';
import { Button, Collapse, Drawer, Empty, Input, message, Space, Tag, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import { TESTIDS } from '@shared/index';
import { shortSha, takeoverModeLabel } from '../model/gateUtils';
import type {
  SubmittingKind,
  TakeoverPanelConfig,
} from '../model/types';

const { Text } = Typography;

const TAKEOVER_MODE_WARNING: Record<string, string[]> = {
  local: ['gate.takeoverWarnLocal1'],
  ide: ['gate.takeoverWarnIde1', 'gate.takeoverWarnIde2'],
};

export interface GateTakeoverPanelProps {
  panelConfig: TakeoverPanelConfig | null;
  payload: Record<string, unknown>;
  takeoverMode: string;
  takeoverReview: { baseHeadSha: string; headSha: string };
  comment: string;
  onCommentChange: (value: string) => void;
  expectedRemoteHeadSha: string;
  onExpectedRemoteHeadShaChange: (value: string) => void;
  submitting: SubmittingKind;
  onClose: () => void;
  onSubmit: () => Promise<boolean | void>;
  getContainer: false | HTMLElement;
}

// Takeover drawer for a single typed start/continue configuration.
export function GateTakeoverPanel({
  panelConfig,
  payload,
  takeoverMode,
  takeoverReview,
  comment,
  onCommentChange,
  expectedRemoteHeadSha,
  onExpectedRemoteHeadShaChange,
  submitting,
  onClose,
  onSubmit,
  getContainer,
}: GateTakeoverPanelProps): JSX.Element {
  const { t } = useTranslation();
  const visible = usePermissionVisibility();
  const expectedRemoteHeadShaLabelId = useId();
  const expectedRemoteHeadShaHintId = useId();
  const commentLabelId = useId();
  const effectiveTakeoverMode = takeoverMode || (payload?.takeover_mode as string) || '';
  const isIdeMode = effectiveTakeoverMode === 'ide';
  const isApprovalCompletion = panelConfig?.mode === 'continue'
    && panelConfig.completionMode === 'approve_and_continue';
  const modeWarning = TAKEOVER_MODE_WARNING[effectiveTakeoverMode] || null;
  const takeoverBranch = String(payload.takeover_branch || '');
  const baseHeadSha = String(payload.takeover_base_head_sha || '') || takeoverReview.baseHeadSha;
  const showExpectedRemoteHeadSha = panelConfig?.showExpectedRemoteHeadSha && isIdeMode;
  const technicalDetails = isApprovalCompletion && (baseHeadSha || (!isIdeMode && takeoverBranch) || showExpectedRemoteHeadSha);
  const expectedShaField = (
    <>
      <Text id={expectedRemoteHeadShaLabelId} className="muted">
        {t('gate.expectedRemoteHeadSha')}
      </Text>
      <Input
        aria-labelledby={expectedRemoteHeadShaLabelId}
        aria-describedby={expectedRemoteHeadShaHintId}
        value={expectedRemoteHeadSha}
        onChange={(event) => onExpectedRemoteHeadShaChange(event.target.value)}
        placeholder={takeoverReview.headSha || t('gate.optionalVerificationSha')}
      />
      <Text id={expectedRemoteHeadShaHintId} type="secondary">
        {t('gate.expectedShaHint')}
      </Text>
    </>
  );
  return (
    <Drawer
      rootStyle={{ display: visible ? undefined : 'none' }}
      title={t(isApprovalCompletion ? panelConfig.title : panelConfig?.drawerTitle || 'gate.humanTakeover')}
      placement="right"
      width={460}
      getContainer={getContainer}
      open={visible && panelConfig !== null}
      onClose={onClose}
    >
      <div className="human-gate-drawer-content">
        <div className="human-gate-drawer-body">
          <div className="human-gate-drawer-hero">
            {!isApprovalCompletion && (
              <>
                <Text className="human-gate-drawer-kicker">
                  {t(panelConfig?.kicker || 'gate.currentAction')}
                </Text>
                <Text className="human-gate-drawer-title">
                  {t(panelConfig?.title || 'gate.humanTakeoverAction')}
                </Text>
              </>
            )}
            {panelConfig?.description && (
              <Text className="human-gate-drawer-copy">
                {t(isApprovalCompletion
                  ? isIdeMode ? 'gate.takeoverApproveIdeDesc' : 'gate.takeoverApproveLocalDesc'
                  : panelConfig.description)}
              </Text>
            )}
            {panelConfig?.followUp && (
              <Text
                className={`human-gate-drawer-alert is-${panelConfig.followUp.tone}`}
              >
                {t(panelConfig.followUp.text)}
              </Text>
            )}
          </div>

          <Space direction="vertical" size={12} style={{ width: '100%' }}>
            {takeoverBranch && (!isApprovalCompletion || isIdeMode) ? (
              <>
                <Text className="muted">{t(isApprovalCompletion ? 'gate.branchToPush' : 'gate.takeoverBranch')}</Text>
                <div style={{ display: 'flex', alignItems: 'center', gap: 8, maxWidth: '100%', minWidth: 0 }}>
                  <Tag
                    className="mono"
                    title={takeoverBranch}
                    style={{
                      display: 'block',
                      flex: '0 1 auto',
                      marginInlineEnd: 0,
                      maxWidth: '100%',
                      minWidth: 0,
                      overflow: 'hidden',
                      textOverflow: 'ellipsis',
                      whiteSpace: 'nowrap',
                      width: 'fit-content',
                    }}
                  >
                    {takeoverBranch}
                  </Tag>
                  {isApprovalCompletion && (
                    <Button size="small" style={{ flexShrink: 0 }} onClick={async () => {
                      try {
                        await navigator.clipboard.writeText(takeoverBranch);
                        message.success(t('common.copied'));
                      } catch {
                        message.error(t('gate.copyBranchFailed'));
                      }
                    }}>
                      {t('common.copy')}
                    </Button>
                  )}
                </div>
              </>
            ) : null}

            {!isApprovalCompletion && baseHeadSha ? (
              <>
                <Text className="muted">{t('gate.baseHead')}</Text>
                <Tag className="mono" style={{ width: 'fit-content' }}>
                  {shortSha(baseHeadSha)}
                </Tag>
              </>
            ) : null}

            {effectiveTakeoverMode && !isApprovalCompletion && (
              <>
                <Text className="muted">{t('gate.mode')}</Text>
                <Tag style={{ width: 'fit-content' }}>
                  {t(takeoverModeLabel(effectiveTakeoverMode))}
                </Tag>
                {modeWarning && (
                  <Space direction="vertical" size={4} style={{ width: '100%' }}>
                    {modeWarning.map((line) => (
                      <Text key={line} className="human-gate-drawer-alert is-danger">
                        {t(line)}
                      </Text>
                    ))}
                  </Space>
                )}
              </>
            )}

            {panelConfig?.mode === 'continue' && !isApprovalCompletion && (
              <>
                <Text className="muted">{t('gate.outcome')}</Text>
                <Tag color={panelConfig.outcomeColor} style={{ width: 'fit-content' }}>
                  {t(panelConfig.outcomeLabel)}
                </Tag>
              </>
            )}

            {showExpectedRemoteHeadSha && !isApprovalCompletion && expectedShaField}

            {technicalDetails && (
              <Collapse
                ghost
                size="small"
                items={[{
                  key: 'technical',
                  label: t('gate.technicalDetails'),
                  children: (
                    <Space direction="vertical" size={8} style={{ width: '100%' }}>
                      {!isIdeMode && takeoverBranch && (
                        <>
                          <Text className="muted">{t('gate.takeoverBranch')}</Text>
                          <Tag className="mono" title={takeoverBranch} style={{ maxWidth: '100%', overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap', width: 'fit-content' }}>
                            {takeoverBranch}
                          </Tag>
                        </>
                      )}
                      {baseHeadSha && (
                        <>
                          <Text className="muted">{t('gate.baseHead')}</Text>
                          <Tag className="mono" style={{ width: 'fit-content' }}>{shortSha(baseHeadSha)}</Tag>
                        </>
                      )}
                      {showExpectedRemoteHeadSha && expectedShaField}
                    </Space>
                  ),
                }]}
              />
            )}

            <Text id={commentLabelId} className="muted">
              {t(isApprovalCompletion ? 'gate.approvalCommentOptional' : 'gate.comment')}
            </Text>
            <Input.TextArea
              aria-labelledby={commentLabelId}
              value={comment}
              onChange={(event) => onCommentChange(event.target.value)}
              placeholder={isApprovalCompletion ? undefined : t(panelConfig?.mode === 'start'
                ? 'gate.takeoverStartCommentPlaceholder'
                : 'gate.takeoverCommentPlaceholder')}
              autoSize={{ minRows: 2, maxRows: 4 }}
            />
          </Space>
        </div>

        <div className="human-gate-drawer-footer">
          <Button
            type="primary"
            data-testid={TESTIDS.gate.takeoverConfirm}
            onClick={async () => {
              if (!visible) return;
              const ok = await onSubmit();
              if (!ok) {
                return;
              }
              onClose();
            }}
            loading={submitting === panelConfig?.submitAction}
          >
            {t(isApprovalCompletion
              ? isIdeMode ? 'gate.fetchChangesAndApprove' : 'gate.approveAndContinue'
              : panelConfig?.submitText || 'common.confirm')}
          </Button>
        </div>
      </div>
    </Drawer>
  );
}

export default GateTakeoverPanel;

// Empty-diff состояние во время takeover (когда changes пустые).
export interface GateTakeoverEmptyDiffProps {
  onOpenCodeTab?: () => void;
  takeoverMode: string;
}

export function GateTakeoverEmptyDiff({
  onOpenCodeTab,
  takeoverMode,
}: GateTakeoverEmptyDiffProps): JSX.Element {
  const { t } = useTranslation();
  const isLocalTakeover = takeoverMode === 'local';
  const codeTabLabel = onOpenCodeTab ? (
    <Button type="link" size="small" style={{ padding: 0, height: 'auto' }} onClick={onOpenCodeTab}>
      {t('gate.codeTab')}
    </Button>
  ) : (
    <Text strong>{t('gate.codeTab')}</Text>
  );

  return (
    <div
      className="human-gate-fill-pane"
      style={{ display: 'grid', placeItems: 'center', padding: 24 }}
    >
      <Empty
        image={Empty.PRESENTED_IMAGE_SIMPLE}
        description={
          <Space direction="vertical" size={6} style={{ maxWidth: 520 }}>
            <Text strong>{t('gate.diffEmpty')}</Text>
            {isLocalTakeover ? (
              <Text type="secondary">
                {t('gate.emptyDiffLocalPrefix')} {codeTabLabel} {t('gate.emptyDiffLocalSuffix')}
              </Text>
            ) : (
              <Text type="secondary">{t('gate.emptyDiffIdeText')}</Text>
            )}
          </Space>
        }
      />
    </div>
  );
}
