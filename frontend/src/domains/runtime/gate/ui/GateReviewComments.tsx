import { useEffect, useState } from 'react';
import type { UseGateReviewCommentsResult } from '../hooks/useGateReviewComments';
import { Alert, Button, Card, Checkbox, Input, Space, Spin, Tag, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import type { FileDiffContext } from '@domains/runtime/code';
import { matchesSelection, sameFile, selectionLabel } from '@domains/runtime/code';
import { commentSelection, visualCommentTarget, commentTargetLabel } from '../model/commentTypes';
import type { GateReviewComment, GateReviewCommentTarget } from '../model/commentTypes';
import { GateReviewDeleteButton } from './GateReviewPrimitives';
export interface GateReviewCommentsProps {
  comments: GateReviewComment[];
  replyController?: UseGateReviewCommentsResult;
  loading?: boolean;
  error?: Error | null;
  currentContext?: FileDiffContext | null;
  onJump?: (context: GateReviewCommentTarget) => void;
}
export function GateReviewComments({ comments, loading, error, currentContext, onJump, replyController }: GateReviewCommentsProps) {
  const { t } = useTranslation();
  const [selectedOnly, setSelectedOnly] = useState(false);
  useEffect(() => { setSelectedOnly(false); }, [replyController?.generalSavedVersion]);
  const visible = selectedOnly ? comments.filter((root) => { const visual = visualCommentTarget(root); const context = commentSelection(root); return visual ? sameFile(visual.revision, currentContext) : !context || sameFile(context, currentContext); }) : comments;
  return <section aria-label={t('gate.review.comments.title')}>
    <Typography.Title level={5}>{t('gate.review.comments.title')}</Typography.Title>
    {loading && <Spin size="small" />}
    {error && <Alert type="error" showIcon message={t('gate.review.comments.loadFailed')} description={error.message} />}
    {!loading && comments.length === 0 && <Typography.Text type="secondary">{t('gate.review.comments.empty')}</Typography.Text>}
    <Checkbox checked={selectedOnly} onChange={(event) => setSelectedOnly(event.target.checked)}>{t('gate.review.comments.selectedOnly')}</Checkbox>
    <Space direction="vertical" className="gate-discussion-threads" style={{ width: '100%' }}>
      {visible.map((comment) => {
        const selection = commentSelection(comment);
        const visual = visualCommentTarget(comment);
        const exact = !!selection && matchesSelection(selection, currentContext);
        const historical = !!selection && !exact && (!currentContext || sameFile(selection, currentContext));
        return <Card key={comment.id} id={`gate-comment-${comment.id}`} size="small" data-comment-id={comment.id} className="gate-discussion-thread">
          <header className="gate-discussion-author"><Typography.Text strong>{comment.author_display_name?.trim() ? comment.author_display_name : comment.author_username}</Typography.Text><Tag>{comment.author_role}</Tag>
            <time dateTime={comment.created_at}>{comment.created_at}</time><GateReviewDeleteButton message={comment} controller={replyController} /></header>
          {visual && <>
            <div className="gate-discussion-context">{onJump
              ? <a className="gate-discussion-file-link" href={`#gate-comment-${comment.id}`} onClick={event => { event.preventDefault(); onJump(visual); }}>{commentTargetLabel(visual)}</a>
              : <Typography.Text>{commentTargetLabel(visual)}</Typography.Text>}</div>
            <Typography.Text type="secondary">{visual.visualContext.viewport.width} × {visual.visualContext.viewport.height}</Typography.Text>
            {visual.visualContext.quote ? <pre className="gate-discussion-code"><code>{visual.visualContext.quote}</code></pre>
              : !visual.visualContext.element_id && !visual.visualContext.element_path && <div>{t('designReview.entireImage')}</div>}
          </>}
          {selection && <>
            <div className="gate-discussion-context">{onJump
              ? <a className="gate-discussion-file-link" href={`#gate-comment-${comment.id}`} onClick={(event) => { event.preventDefault(); onJump(selection); }}>
                {selectionLabel(selection)} · {selection.range.startLineNumber}:{selection.range.startColumn}–{selection.range.endLineNumber}:{selection.range.endColumn}
              </a>
              : <Typography.Text className="gate-discussion-file-label">{selectionLabel(selection)} · {selection.range.startLineNumber}:{selection.range.startColumn}–{selection.range.endLineNumber}:{selection.range.endColumn}</Typography.Text>}
              {historical && <Typography.Text type="secondary" className="gate-discussion-historical">{t('gate.review.comments.historical')}</Typography.Text>}
            </div>
            <pre className="gate-discussion-code"><code>{selection.selectedText}</code></pre>
          </>}
          <Typography.Paragraph className="gate-discussion-body">{comment.body}</Typography.Paragraph>
          {(comment.replies ?? []).map((reply) => <div key={reply.id} className="gate-discussion-reply">
            <header className="gate-discussion-author"><Typography.Text strong>{reply.author_display_name?.trim() ? reply.author_display_name : reply.author_username}</Typography.Text><Tag>{reply.author_role}</Tag><time dateTime={reply.created_at}>{reply.created_at}</time><GateReviewDeleteButton message={reply} controller={replyController} /></header>
            <Typography.Paragraph className="gate-discussion-body">{reply.body}</Typography.Paragraph>
          </div>)}
          {replyController?.replyErrors[comment.id] && <Alert type="error" message={replyController.replyErrors[comment.id]?.message} />}
          {replyController && (replyController.canReply || !!replyController.replyDrafts[comment.id] || !!replyController.replyCanRetry?.[comment.id]) && <Space direction="vertical" className="gate-discussion-reply-composer" style={{ width: '100%' }}>
            <Input.TextArea disabled={!replyController.canReply} aria-label={t('gate.review.comments.reply')} value={replyController.replyDrafts[comment.id] ?? ''} onChange={(event) => replyController.setReplyBody(comment.id, event.target.value)} rows={2} />
            {replyController.canReply && <Button disabled={!replyController.canCreateReply || !replyController.replyDrafts[comment.id]?.trim() || !!replyController.replySubmitting || !!replyController.replyCanRetry?.[comment.id]} loading={replyController.replySubmitting === comment.id} onClick={() => void replyController.saveReply(comment.id)}>{t('gate.review.comments.sendReply')}</Button>}
            {replyController.replyCanRetry?.[comment.id] && <Button disabled={!!replyController.replySubmitting} onClick={() => void replyController.retryReply(comment.id)}>{t('gate.review.retry')}</Button>}
          </Space>}
        </Card>;
      })}
    </Space>
    {replyController && <div className="gate-discussion-composer" data-testid="gate-general-comment-composer">
      <Typography.Text strong>{t('gate.review.comments.general')}</Typography.Text>
      <Input.TextArea data-testid="gate-general-comment-body" aria-label={t('gate.review.comments.general')}
        placeholder={t('gate.review.comments.generalPlaceholder')} rows={3} value={replyController.generalBody ?? ''}
        disabled={!replyController.canReply || replyController.generalSubmitting}
        onChange={(event) => replyController.setGeneralBody(event.target.value)} />
      {replyController.generalError && <Alert type="error" showIcon message={t('gate.review.comments.saveFailed')} description={replyController.generalError.message} />}
      {replyController.refreshFailed && <Alert type="error" message={t('gate.review.loadFailed')} />}
      <Space wrap>
        <Button data-testid="gate-general-comment-save" type="primary" size="small"
          disabled={!replyController.canCreateGeneral || !replyController.generalBody?.trim()} loading={replyController.generalSubmitting}
          onClick={() => void replyController.saveGeneral()}>{t('gate.review.comments.sendGeneral')}</Button>
        {replyController.generalCanRetry && <Button data-testid="gate-general-comment-retry" size="small"
          disabled={replyController.submitting || replyController.refreshing} loading={replyController.generalSubmitting}
          onClick={() => void replyController.retryGeneral()}>{t('gate.review.retry')}</Button>}
        {(replyController.conflict || replyController.refreshFailed || replyController.refreshing) && <Button size="small"
          loading={replyController.refreshing} disabled={replyController.submitting || replyController.generalSubmitting}
          onClick={() => void replyController.refreshReview()}>{t('gate.review.refresh')}</Button>}
      </Space>
    </div>}
  </section>;
}
