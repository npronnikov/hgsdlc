import { usePermissionVisibility } from '@shared/rbac/PermissionVisibility';
import {
  Button,
  Checkbox,
  Collapse,
  Input,
  Modal,
  Select,
  Space,
  Switch,
  Tag,
  Typography,
} from 'antd';
import { DeleteOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { DISCARD_DESTRUCTIVE_WARNING, formatRange } from '../model/gateUtils';
import type { RequestDraft, ReworkRequest, SubmittingKind } from '../model/types';
import type { ReworkCommentSelectionController } from '../hooks/useReworkComments';
import { GateReviewAvatar } from './GateReviewPrimitives';

const { Text } = Typography;

function RollbackDisabledByFileCommentsNotice(): JSX.Element {
  const { t } = useTranslation();
  return <Text type="danger">{t('gate.rollbackDisabledByFileCommentsReason')}</Text>;
}

export function ReviewerReworkComments({ selection }: { selection: ReworkCommentSelectionController }): JSX.Element | null {
  const { t } = useTranslation();
  const { reasons, selectedReasonIds, toggleReason } = selection;
  if (!reasons.length) return null;
  return <section className="gate-reviewer-rework-comments" aria-label={t('gate.review.reworkReasons')}>
    <Text strong>{t('gate.review.reworkReasons')}</Text>
    <div className="gate-reviewer-rework-comments-list">
      {reasons.map((reason) => <article key={reason.id}>
        <Checkbox className="gate-rework-comment-choice" checked={selectedReasonIds.has(reason.id)}
          aria-label={t('gate.review.reworkComments.include', { body: `${reason.author} (${reason.role}): ${reason.body}` })}
          onChange={(event) => toggleReason(reason.id, event.target.checked)}>
          <span>
            <span className="gate-reviewer-rework-comment-meta"><GateReviewAvatar name={reason.author} /><strong>{reason.author}</strong><span>{reason.role}</span></span>
            <span className="gate-reviewer-rework-comment-body">{reason.body}</span>
          </span>
        </Checkbox>
      </article>)}
    </div>
  </section>;
}

// Local file/selection requests belong only to human_input; approval uses GateReviewCommentModal.
export interface RequestReworkModalProps {
  open: boolean;
  draft: RequestDraft;
  onDraftChange: (updater: (prev: RequestDraft) => RequestDraft) => void;
  onOk: () => void;
  onCancel: () => void;
  getContainer: false | HTMLElement;
}

export function RequestReworkModal({
  open,
  draft,
  onDraftChange,
  onOk,
  onCancel,
  getContainer,
}: RequestReworkModalProps): JSX.Element {
  const { t } = useTranslation();
  const visible = usePermissionVisibility();
  return (
    <Modal
      title={t('gate.requestReworkTitle')}
      open={visible && open}
      styles={{ wrapper: { display: visible ? undefined : 'none' }, mask: { display: visible ? undefined : 'none' } }}
      getContainer={getContainer}
      onCancel={onCancel}
      onOk={() => { if (visible) onOk(); }}
      okText={t('gate.addRequest')}
      okButtonProps={{ disabled: !(draft.instruction || '').trim() }}
    >
      {draft.scope === 'selection' ? (
        <Space direction="vertical" size={10} style={{ width: '100%' }}>
          <Text>{t('gate.reworkSelection')}</Text>
          <pre className="code-block" style={{ margin: 0, maxHeight: 220, overflow: 'auto' }}>
            {draft.selectedText || '—'}
          </pre>
          <Input.TextArea
            className="instruction-textarea"
            rows={4}
            value={draft.instruction}
            onChange={(event) =>
              onDraftChange((prev) => ({ ...prev, instruction: event.target.value }))
            }
            placeholder={t('gate.reworkSelectionPlaceholder')}
          />
        </Space>
      ) : (
        <Space direction="vertical" size={10} style={{ width: '100%' }}>
          <Text>{t('gate.reworkFile')}</Text>
          <Input.TextArea
            className="instruction-textarea"
            rows={4}
            value={draft.instruction}
            onChange={(event) =>
              onDraftChange((prev) => ({ ...prev, instruction: event.target.value }))
            }
            placeholder={t('gate.reworkFilePlaceholder')}
          />
        </Space>
      )}
    </Modal>
  );
}

// Collapse-список уже добавленных rework-запросов (reworkItems в оригинале).
export interface ReworkRequestListProps {
  requests: ReworkRequest[];
  onRemove: (id: string) => void;
}

export function ReworkRequestList({
  requests,
  onRemove,
}: ReworkRequestListProps): JSX.Element {
  const { t } = useTranslation();
  const items = requests.map((request, idx) => ({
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
          onRemove(request.id);
        }}
      />
    ),
    children: (
      <Space direction="vertical" size={8} style={{ width: '100%' }}>
        {request.range && (
          <Text type="secondary">{t('gate.range')}: {formatRange(request.range)}</Text>
        )}
        <Text>
          <Text strong>{t('gate.instruction')}:</Text> {request.instruction}
        </Text>
        {request.selectedText && (
          <pre className="code-block" style={{ margin: 0, maxHeight: 220, overflow: 'auto' }}>
            {request.selectedText}
          </pre>
        )}
      </Space>
    ),
  }));

  if (requests.length === 0) {
    return <Text type="secondary">{t('gate.noReworkRequests')}</Text>;
  }
  return <Collapse items={items} />;
}

// Блок "Changes handling policy" + "Session policy" из rework-Drawer.
export interface ReworkPolicyControlsProps {
  variant?: 'review';
  keepChanges: boolean;
  onKeepChangesToggle: (checked: boolean) => void;
  submitting: SubmittingKind;
  reworkMode: 'keep' | 'discard';
  reworkDiscardBlocked: boolean;
  reworkDiscardBlockedReason: string;
  keepChangesForcedByFileComments?: boolean;
  showSessionPolicySelector: boolean;
  reworkSessionPolicy: string;
  onSessionPolicyChange: (value: string) => void;
  effectiveSessionPolicy: string;
  isSharedRunSessionMode: boolean;
}

export function ReworkPolicyControls({
  variant,
  keepChanges,
  onKeepChangesToggle,
  submitting,
  reworkMode,
  reworkDiscardBlocked,
  reworkDiscardBlockedReason,
  keepChangesForcedByFileComments = false,
  showSessionPolicySelector,
  reworkSessionPolicy,
  onSessionPolicyChange,
  effectiveSessionPolicy,
  isSharedRunSessionMode,
}: ReworkPolicyControlsProps): JSX.Element {
  const { t } = useTranslation();
  const isDiscardPolicy = reworkMode === 'discard';
  if (variant === 'review') return <div className="gate-review-policy">
    <div className="gate-review-policy-heading">
      <label className="gate-review-policy-label" htmlFor="gate-review-keep-changes"><Text strong>{t('gate.changesHandlingPolicy')}</Text></label>
      <Text type="secondary">{t(DISCARD_DESTRUCTIVE_WARNING)}</Text>
    </div>
    <Switch
      id="gate-review-keep-changes"
      checked={keepChanges}
      onChange={onKeepChangesToggle}
      disabled={submitting !== null || keepChangesForcedByFileComments}
      checkedChildren={t('gate.keep')}
      unCheckedChildren={t('gate.discard')}
      style={{ width: 'fit-content' }}
    />
    {reworkDiscardBlocked && <Text type="danger">{t(reworkDiscardBlockedReason)}</Text>}
    {keepChangesForcedByFileComments && <RollbackDisabledByFileCommentsNotice />}
    <label className="gate-review-session-label" htmlFor="gate-review-session-policy">{t('gate.sessionPolicy')}</label>
    {showSessionPolicySelector ? <Select className="gate-rework-session-select" id="gate-review-session-policy" aria-label={t('gate.sessionPolicy')}
      value={reworkSessionPolicy} onChange={onSessionPolicyChange} disabled={submitting !== null}
      options={[
        { value: 'resume_previous_session', label: t('gate.resumePreviousSession') },
        { value: 'new_session', label: t('gate.startNewSession') },
      ]} /> : <>
      <Text>{t(effectiveSessionPolicy === 'new_session' ? 'gate.startNewSession' : 'gate.resumePreviousSession')}</Text>
      {keepChanges && isSharedRunSessionMode && <Text type="secondary">{t('gate.sessionModeFixedRunLevel')}</Text>}
    </>}
  </div>;
  return (
    <>
      <Text className="muted">{t('gate.changesHandlingPolicy')}</Text>
      <div style={{ display: 'grid', gap: 6 }}>
        <Tag color={isDiscardPolicy ? 'orange' : 'blue'} style={{ width: 'fit-content' }}>
          {isDiscardPolicy ? t('gate.discardToCheckpoint') : t('gate.keepChanges')}
        </Tag>
        <Switch
          checked={keepChanges}
          onChange={onKeepChangesToggle}
          disabled={submitting !== null || keepChangesForcedByFileComments}
          checkedChildren={t('gate.keep')}
          unCheckedChildren={t('gate.discard')}
          style={{ width: 'fit-content' }}
        />
        {reworkDiscardBlocked && <Text type="danger">{t(reworkDiscardBlockedReason)}</Text>}
        {keepChangesForcedByFileComments && <RollbackDisabledByFileCommentsNotice />}
        {!reworkDiscardBlocked && isDiscardPolicy && (
          <Text type="warning">{t(DISCARD_DESTRUCTIVE_WARNING)}</Text>
        )}
      </div>

      <Text className="muted">{t('gate.sessionPolicy')}</Text>
      {showSessionPolicySelector ? (
        <Select
          className="gate-rework-session-select"
          value={reworkSessionPolicy}
          onChange={onSessionPolicyChange}
          disabled={submitting !== null}
          options={[
            { value: 'resume_previous_session', label: t('gate.resumePreviousSession') },
            { value: 'new_session', label: t('gate.startNewSession') },
          ]}
        />
      ) : (
        <div style={{ display: 'grid', gap: 6 }}>
          <Tag style={{ width: 'fit-content' }}>
            {effectiveSessionPolicy === 'new_session'
              ? t('gate.startNewSession')
              : t('gate.resumePreviousSession')}
          </Tag>
          {keepChanges && isSharedRunSessionMode && (
            <Text type="secondary">{t('gate.sessionModeFixedRunLevel')}</Text>
          )}
        </div>
      )}
    </>
  );
}
