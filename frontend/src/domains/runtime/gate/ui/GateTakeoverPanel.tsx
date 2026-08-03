import { Button, Drawer, Empty, Input, Space, Tag, Typography } from 'antd';
import { TESTIDS } from '@shared/index';
import { shortSha, takeoverModeLabel } from '../model/gateUtils';
import type { SubmittingKind, TakeoverPanelConfig } from '../model/types';

const { Text } = Typography;

const TAKEOVER_MODE_WARNING: Record<string, string[]> = {
  local: [
    'Runtime-scope artifacts can be edited only in Browser Editor.',
    'Changes stay inside the run workspace and do not require commit or push.',
  ],
  ide: [
    'Runtime-scope artifacts cannot be edited in External IDE.',
    'Use Browser Editor if you need to change runtime-scope artifacts.',
  ],
};

export interface GateTakeoverPanelProps {
  mode: 'start' | 'continue' | null;
  config: TakeoverPanelConfig | null;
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

// Takeover Drawer (start/continue) — вынесено 1:1 из HumanGatePanel.jsx.
export function GateTakeoverPanel({
  mode,
  config,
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
  const effectiveTakeoverMode = takeoverMode || (payload?.takeover_mode as string) || '';
  const modeWarning = TAKEOVER_MODE_WARNING[effectiveTakeoverMode] || null;
  return (
    <Drawer
      title={config?.drawerTitle || 'Human Takeover'}
      placement="right"
      width={460}
      getContainer={getContainer}
      open={mode !== null}
      onClose={onClose}
    >
      <div className="human-gate-drawer-content">
        <div className="human-gate-drawer-body">
          <div className="human-gate-drawer-hero">
            <Text className="human-gate-drawer-kicker">{config?.kicker || 'Current action'}</Text>
            <Text className="human-gate-drawer-title">
              {config?.title || 'Human takeover action'}
            </Text>
            {config?.description && (
              <Text className="human-gate-drawer-copy">{config.description}</Text>
            )}
            {config?.followUp && <Text className="human-gate-drawer-copy">{config.followUp}</Text>}
          </div>

          <Space direction="vertical" size={12} style={{ width: '100%' }}>
            {payload.takeover_branch ? (
              <>
                <Text className="muted">Takeover branch</Text>
                <Tag className="mono" style={{ width: 'fit-content' }}>
                  {String(payload.takeover_branch)}
                </Tag>
              </>
            ) : null}

            {(payload.takeover_base_head_sha || takeoverReview.baseHeadSha) ? (
              <>
                <Text className="muted">Base HEAD</Text>
                <Tag className="mono" style={{ width: 'fit-content' }}>
                  {shortSha(
                    String(payload.takeover_base_head_sha || '') || takeoverReview.baseHeadSha,
                  )}
                </Tag>
              </>
            ) : null}

            {effectiveTakeoverMode && (
              <>
                <Text className="muted">Mode</Text>
                <Tag style={{ width: 'fit-content' }}>
                  {takeoverModeLabel(effectiveTakeoverMode)}
                </Tag>
                {modeWarning && (
                  <Space direction="vertical" size={4} style={{ width: '100%' }}>
                    {modeWarning.map((line) => (
                      <Text key={line} className="human-gate-drawer-alert is-danger">
                        {line}
                      </Text>
                    ))}
                  </Space>
                )}
              </>
            )}

            {config?.showExpectedRemoteHeadSha && (
              <>
                <Text className="muted">Expected remote HEAD SHA</Text>
                <Input
                  value={expectedRemoteHeadSha}
                  onChange={(event) => onExpectedRemoteHeadShaChange(event.target.value)}
                  placeholder={takeoverReview.headSha || 'Optional verification SHA'}
                />
                <Text type="secondary">
                  Optional. Use this to verify that the remote branch still points to the commit you
                  reviewed.
                </Text>
              </>
            )}

            <Text className="muted">Comment</Text>
            <Input.TextArea
              value={comment}
              onChange={(event) => onCommentChange(event.target.value)}
              placeholder="Comment for takeover audit trail"
              autoSize={{ minRows: 2, maxRows: 4 }}
            />
          </Space>
        </div>

        <div className="human-gate-drawer-footer">
          <Button
            type="primary"
            data-testid={TESTIDS.gate.takeoverConfirm}
            onClick={async () => {
              const ok = await onSubmit();
              if (!ok) {
                return;
              }
              onClose();
            }}
            loading={submitting === config?.submitAction}
          >
            {config?.submitText || 'Confirm'}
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
  const isLocalTakeover = takeoverMode === 'local';
  const codeTabLabel = onOpenCodeTab ? (
    <Button type="link" size="small" style={{ padding: 0, height: 'auto' }} onClick={onOpenCodeTab}>
      Code tab
    </Button>
  ) : (
    <Text strong>Code tab</Text>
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
            <Text strong>Diff is empty for now</Text>
            {isLocalTakeover ? (
              <Text type="secondary">
                Edit files directly in the {codeTabLabel} to start making changes. No commit or push
                is needed during Browser Editor takeover.
              </Text>
            ) : (
              <Text type="secondary">
                Make changes in the remote repository, commit and push them, then click Pull Diff
                here to load the latest changes.
              </Text>
            )}
          </Space>
        }
      />
    </div>
  );
}
