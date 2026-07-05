import { Button, Drawer, Empty, Input, Space, Tag, Typography } from 'antd';
import { shortSha } from './gateUtils.js';

const { Text } = Typography;

// Takeover Drawer (start/continue) — вынесено 1:1 из HumanGatePanel.jsx. Триггер-кнопки
// (Human Takeover / End Takeover / Pull Diff) остаются в action-rail панели: они читают
// canStartTakeover/canContinueTakeover/isTakeoverInProgress и не переплетены с содержимым
// drawer'а. Здесь — только сам drawer (mode управляет open) и submit-логика по config.
export default function GateTakeoverPanel({
  mode,
  config,
  payload,
  takeoverReview,
  comment,
  onCommentChange,
  expectedRemoteHeadSha,
  onExpectedRemoteHeadShaChange,
  submitting,
  onClose,
  onSubmit,
  getContainer,
}) {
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
            <Text className="human-gate-drawer-title">{config?.title || 'Human takeover action'}</Text>
            {config?.description && (
              <Text className="human-gate-drawer-copy">{config.description}</Text>
            )}
            {config?.followUp && (
              <Text className="human-gate-drawer-copy">{config.followUp}</Text>
            )}
          </div>

          <Space direction="vertical" size={12} style={{ width: '100%' }}>
            {payload.takeover_branch && (
              <>
                <Text className="muted">Takeover branch</Text>
                <Tag className="mono" style={{ width: 'fit-content' }}>{payload.takeover_branch}</Tag>
              </>
            )}

            {(payload.takeover_base_head_sha || takeoverReview.baseHeadSha) && (
              <>
                <Text className="muted">Base HEAD</Text>
                <Tag className="mono" style={{ width: 'fit-content' }}>
                  {shortSha(payload.takeover_base_head_sha || takeoverReview.baseHeadSha)}
                </Tag>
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
                  Optional. Use this to verify that the remote branch still points to the commit you reviewed.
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

// Empty-diff состояние во время takeover (когда changes пустые) — вынесено 1:1 из
// HumanGatePanel.jsx (условная ветка showTakeoverEmptyDiffState в основной панели).
export function GateTakeoverEmptyDiff({ onOpenCodeTab }) {
  return (
    <div className="human-gate-fill-pane" style={{ display: 'grid', placeItems: 'center', padding: 24 }}>
      <Empty
        image={Empty.PRESENTED_IMAGE_SIMPLE}
        description={(
          <Space direction="vertical" size={6} style={{ maxWidth: 520 }}>
            <Text strong>Diff is empty for now</Text>
            <Text type="secondary">
              Make changes in the remote repository, commit and push them, then click Pull Diff here to load the latest changes.
            </Text>
            <Text type="secondary">
              Or edit files directly in the
              {' '}
              {onOpenCodeTab ? (
                <Button
                  type="link"
                  size="small"
                  style={{ padding: 0, height: 'auto' }}
                  onClick={onOpenCodeTab}
                >
                  Code tab
                </Button>
              ) : (
                <Text strong>Code tab</Text>
              )}
              {' '}
              — no push needed during takeover.
            </Text>
          </Space>
        )}
      />
    </div>
  );
}
