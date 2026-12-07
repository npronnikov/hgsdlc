import { TESTIDS } from '@shared/testids';
import { selectionLabel } from '@domains/runtime/code';
import { usePermissionVisibility } from '@shared/rbac/PermissionVisibility';
import { Alert, Button, Input, Modal, Space, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import type { UseGateReviewCommentsResult } from '../hooks/useGateReviewComments';
export interface GateReviewCommentModalProps {
  comments: UseGateReviewCommentsResult;
  getContainer?: HTMLElement;
}
export function GateReviewCommentModal({ comments, getContainer }: GateReviewCommentModalProps) {
  const { t } = useTranslation();
  const visible = usePermissionVisibility();
  const { draft } = comments;
  return <Modal open={visible && !!draft && !comments.rebinding} styles={{ wrapper: { display: visible ? undefined : 'none' }, mask: { display: visible ? undefined : 'none' } }} title={t('gate.review.comments.add')} getContainer={getContainer}
    onCancel={comments.close} closable={!comments.submitting && !comments.refreshing && !comments.canRetry} maskClosable={false}
    footer={<Space>
      <Button onClick={comments.close} disabled={comments.submitting || comments.refreshing || comments.canRetry}>{t('common.cancel')}</Button>
      {(comments.conflict || comments.refreshFailed || comments.refreshing) && <Button onClick={() => void comments.refreshReview()} loading={comments.refreshing}
        disabled={comments.submitting}>{t('gate.review.refresh')}</Button>}
      {comments.sourceConflict && <Button loading={comments.refreshing} onClick={() => void comments.rebindSource()}>{t('gate.review.comments.rebindSource')}</Button>}
      {comments.canRetry && <Button onClick={() => void comments.retry()} loading={comments.submitting} disabled={comments.refreshing}>{t('gate.review.retry')}</Button>}
      <Button type="primary" data-testid={TESTIDS.gate.commentSave} disabled={!comments.canCreate || !draft?.body.trim()} loading={comments.submitting}
        onClick={() => { if (visible) void comments.save(); }}>{t('gate.review.comments.save')}</Button>
    </Space>}>
    {draft && <>
      <Typography.Text code>{selectionLabel(draft.context)} · {draft.context.range.startLineNumber}:{draft.context.range.startColumn}–{draft.context.range.endLineNumber}:{draft.context.range.endColumn}</Typography.Text>
      <pre className="gate-discussion-code gate-review-comment-code"><code>{draft.context.selectedText}</code></pre>
      {comments.error && <Alert type="error" showIcon message={t('gate.review.comments.saveFailed')} description={comments.error.message} />}
      {comments.sourceConflict && <Alert type="warning" message={t('gate.review.comments.sourceConflict')} />}
      {comments.refreshFailed && <Alert type="error" showIcon message={t('gate.review.loadFailed')} />}
      {comments.conflict && <Typography.Paragraph>{t('gate.review.conflict')}</Typography.Paragraph>}
      <Input.TextArea data-testid={TESTIDS.gate.commentBody} className="instruction-textarea" aria-label={t('gate.review.comments.body')} value={draft.body}
        onChange={(event) => comments.setBody(event.target.value)} rows={5} disabled={comments.submitting} />
    </>}
  </Modal>;
}
