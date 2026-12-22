import { usePermissionVisibility } from '@shared/rbac/PermissionVisibility';
import { useState } from 'react';
import type { ReactNode } from 'react';
import { Alert, Button, Card, Input, Modal, Space, Spin, Tag, Tooltip, Typography } from 'antd';
import { CheckOutlined, ClockCircleOutlined, CloseOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { UseGateReviewResult } from '../hooks/useGateReview';
import { isReviewClosed } from '../model/reviewTypes';
import type { GateReviewSlot, ReviewVerdict } from '../model/reviewTypes';
import { GateReviewParticipants } from './GateReviewParticipants';
const { Text, Paragraph } = Typography;
function StatusIcon({ label, status, getContainer }: { label: string; status: GateReviewSlot['status']; getContainer?: HTMLElement }) {
  const visible = usePermissionVisibility();
  const Icon = status === 'APPROVED' ? CheckOutlined : status === 'REWORK_REQUESTED' ? CloseOutlined : ClockCircleOutlined;
  return <Tooltip open={visible ? undefined : false} title={label} trigger={['hover', 'focus']} getPopupContainer={() => getContainer || document.body}>
    <span role="img" aria-label={label} tabIndex={0} className="gate-review-status-icon" data-status={status}>
      <Icon aria-hidden="true" />
    </span>
  </Tooltip>;
}
export interface GateReviewPanelProps {
  display?: 'full' | 'participants' | 'feedback';
  activeVerdict?: ReviewVerdict | null;
  onVerdictChange?: (verdict: ReviewVerdict | null) => void;
  review: UseGateReviewResult;
  /** Planned roles from the saved gate payload; actual review slots take precedence once started. */
  reviewerRoles?: readonly string[];
  decisionComment: string;
  onDecisionCommentChange: (value: string) => void;
  /** Persisted comment list/form supplied by group11, independent of workspace availability. */
  comments?: ReactNode;
  getContainer?: HTMLElement;
}
export function GateReviewPanel({ display = 'full', activeVerdict, onVerdictChange, review, reviewerRoles = [], decisionComment, onDecisionCommentChange, comments, getContainer }: GateReviewPanelProps): JSX.Element {
  const { t } = useTranslation();
  const visible = usePermissionVisibility();
  const [localVerdict, setLocalVerdict] = useState<ReviewVerdict | null>(null);
  const verdict = activeVerdict === undefined ? localVerdict : activeVerdict;
  const setVerdict = onVerdictChange ?? setLocalVerdict;
  const { state, error, conflict, reworkConflict, canRetry, submitting } = review;
  const errorTitle = conflict ? (reworkConflict ? 'gate.review.reworkConflict' : 'gate.review.conflict')
    : canRetry ? 'gate.review.transportError' : 'gate.review.loadFailed';
  const assigneeLabel = state && (state.assignee_roles ?? [state.assignee_role]).join(', ');
  const closed = isReviewClosed(state?.phase);
  const initialActor = state?.cycle?.initiated_by_display_name?.trim()
    ? state.cycle.initiated_by_display_name : state?.cycle?.initiated_by_username;
  const awaitingInitialDecision = state?.phase === 'AWAITING_ASSIGNEE_DECISION' && !state.cycle;
  const canDecide = !closed && state?.phase === 'REVIEW_IN_PROGRESS' && state.permissions.can_review_decide;
  const content = (
    <>
      {(display !== 'feedback' || error || canRetry) && <Space direction="vertical" size={12} style={{ width: '100%' }}>
        {display === 'participants' && review.loading && <Spin size="small" />}
        {display !== 'participants' && error && <Alert type={conflict ? 'warning' : 'error'} showIcon
          message={t(errorTitle)}
          description={error.message}
          action={<Button size="small" onClick={() => void review.refresh()} disabled={!!submitting}>{t('gate.review.reloadState')}</Button>} />}
        {display !== 'participants' && canRetry && <Button onClick={() => void review.retry()} loading={!!submitting}>{t('gate.review.retry')}</Button>}
        {display !== 'feedback' && state && <>
          <div className="gate-review-toolbar">
          <div className="gate-review-status-row">
            {state.phase !== 'REVIEW_IN_PROGRESS' && <Tag>{t(`gate.review.phase.${state.phase}`)}</Tag>}
            {awaitingInitialDecision && <>
              <Tag>{assigneeLabel} <StatusIcon
                label={`${assigneeLabel}: ${t('gate.review.slot.PENDING')}`}
                status="PENDING" getContainer={getContainer} />{display === 'participants' && t('gate.review.slot.PENDING')}</Tag>
              {reviewerRoles.map((role) => <Tag key={role}>{role} <StatusIcon
                label={`${role}: ${t('gate.review.slot.PENDING')}`}
                status="PENDING" getContainer={getContainer} />{display === 'participants' && t('gate.review.slot.PENDING')}</Tag>)}
            </>}
            {closed && <Text type="secondary">{t('gate.review.closedHistory')}</Text>}
            {state.phase === 'REVIEW_IN_PROGRESS' && state.cycle?.status === 'COMPLETED_UNANIMOUS'
              && <Text type="secondary">{t('gate.review.pendingApplication')}</Text>}
            {state.initial_verdict && <Tag>{assigneeLabel}{initialActor && <> · <span>{initialActor}</span></>} <StatusIcon
              label={`${assigneeLabel}: ${t('gate.review.initialVerdict')}: ${t(`gate.review.verdict.${state.initial_verdict}`)}${initialActor ? ` · ${initialActor}` : ''}`}
              status={state.initial_verdict === 'APPROVE' ? 'APPROVED' : 'REWORK_REQUESTED'} getContainer={getContainer} />{display === 'participants' && t(`gate.review.slot.${state.initial_verdict === 'APPROVE' ? 'APPROVED' : 'REWORK_REQUESTED'}`)}</Tag>}
            {state.slots.map((slot) => {
              const actor = slot.reviewer_display_name?.trim() ? slot.reviewer_display_name : slot.reviewer_username;
              return <Tag key={slot.id}><span>{slot.reviewer_role}</span>{actor && <> · <span>{actor}</span></>} <StatusIcon
                label={`${slot.reviewer_role}: ${t(`gate.review.slot.${slot.status}`)}${actor ? ` · ${actor}` : ''}`} status={slot.status} getContainer={getContainer} />{display === 'participants' && t(`gate.review.slot.${slot.status}`)}</Tag>;
            })}
          </div>
          {display === 'full' && canDecide && <Space className="gate-review-actions">
            <Button type="primary" onClick={() => setVerdict('APPROVE')}
              disabled={!review.canSend} loading={submitting === 'review-decision'}>{t('common.approve')}</Button>
            <Button danger onClick={() => setVerdict('REWORK')}
              disabled={!review.canSend} loading={submitting === 'review-decision'}>{t('gate.rework')}</Button>
          </Space>}
          </div>
          {comments}
        </>}
      </Space>}
      {display !== 'participants' && <Modal getContainer={getContainer} open={visible && !!verdict} styles={{ wrapper: { display: visible ? undefined : 'none' }, mask: { display: visible ? undefined : 'none' } }} title={verdict ? t(`gate.review.verdict.${verdict}`) : ''} okText={t('gate.review.confirmDecision')}
        okButtonProps={{ disabled: !review.canSend || !canDecide }} confirmLoading={submitting === 'review-decision'}
        onCancel={() => setVerdict(null)} onOk={async () => {
          setVerdict(null);
          if (visible && verdict) {
            const saved = await review.decide(verdict, decisionComment);
            if (saved && display === 'full') onDecisionCommentChange('');
          }
        }}>
        <Paragraph>{t('gate.review.immutableDecision')}</Paragraph>
        <Input.TextArea aria-label={t('gate.review.decisionComment')} placeholder={t('gate.review.decisionComment')} value={decisionComment}
          onChange={(event) => onDecisionCommentChange(event.target.value)} rows={3} disabled={!!submitting} />
      </Modal>}
    </>
  );
  return display === 'participants' ? <GateReviewParticipants state={state} reviewerRoles={reviewerRoles} loading={review.loading} />
    : display === 'full' ? <Card loading={review.loading} className="gate-review-summary">{content}</Card> : content;
}
