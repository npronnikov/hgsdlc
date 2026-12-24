import { TESTIDS } from '@shared/testids';
import { useState, type ReactNode } from 'react';
import { Alert, Button, Input, Tag, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import { useInlineCodeThreadNavigation } from '@domains/runtime/code';
import type { GateReviewComment } from '../model/commentTypes';
import type { UseGateReviewCommentsResult } from '../hooks/useGateReviewComments';
import { GateReviewAvatar, GateReviewDeleteButton, GateReviewIcon } from './GateReviewPrimitives';

export function GateInlineReviewThread({ comment, controller, outdated = false, originalContext }: {
  comment: GateReviewComment;
  controller?: UseGateReviewCommentsResult;
  outdated?: boolean;
  originalContext?: ReactNode;
}): JSX.Element {
  const { t } = useTranslation();
  const revealCode = useInlineCodeThreadNavigation();
  const [expanded, setExpanded] = useState(true);
  const id = `gate-inline-thread-${comment.id}`;
  const messages = [comment, ...(comment.replies ?? [])];
  const lines = comment.context_type === 'VISUAL' ? <>{comment.visual_context?.element_id ?? comment.visual_context?.element_path ?? t('designReview.entireImage')} · {comment.visual_context?.viewport.width} × {comment.visual_context?.viewport.height}</> : <>{comment.context_type === 'RUN_ARTIFACT' ? comment.artifact_context?.workspace_path : comment.diff_side} · {comment.range?.start_line}–{comment.range?.end_line}</>;
  const jumpLabel = t('gate.review.comments.jumpToCode', {
    side: comment.context_type === 'RUN_ARTIFACT' ? comment.artifact_context?.workspace_path : comment.diff_side, start: comment.range?.start_line, end: comment.range?.end_line,
  });
  return <section className={`gate-inline-review-thread${outdated ? ' is-outdated' : ''}`} data-comment-id={comment.id} data-code-thread-collapsed={!expanded ? 'true' : undefined}>
    <div className="gate-inline-thread-header">
      <button type="button" className="gate-inline-thread-toggle" aria-expanded={expanded} aria-controls={id}
        onClick={() => setExpanded((value) => !value)}>
        <GateReviewIcon name={expanded ? 'down' : 'right'} /> <GateReviewIcon name="comment" />
        <strong>{t('gate.review.comments.thread', { count: messages.length })}</strong>
        {outdated && <span className="gate-inline-thread-status">{t('gate.review.comments.outdated')}</span>}
      </button>
      {revealCode ? <button type="button" className="gate-inline-thread-line" onClick={revealCode}
        title={jumpLabel} aria-label={jumpLabel}>{lines}</button>
        : <span className="gate-inline-thread-line">{lines}</span>}
    </div>
    {outdated && <p className="gate-inline-thread-warning" role="note">{t('gate.review.comments.fileChanged')}</p>}
    {originalContext && <details className="gate-inline-thread-original">
      <summary>{t('gate.review.comments.originalContext')}</summary>
      {originalContext}
    </details>}
    <div id={id} hidden={!expanded}>
      {messages.map((message, index) => <article key={message.id} className={`gate-inline-comment${index ? ' is-reply' : ''}`}>
        <header className="gate-inline-comment-meta">
          <GateReviewAvatar name={message.author_display_name?.trim() || message.author_username} />
          <Typography.Text strong>{message.author_display_name?.trim() || message.author_username}</Typography.Text>
          <Tag>{message.author_role}</Tag><span className="gate-inline-comment-kind" title={new Date(message.created_at).toLocaleString()}>
            {t(`gate.review.comments.${index ? 'replyKind' : 'commentKind'}`)}
          </span><GateReviewDeleteButton message={message} controller={controller} /></header>
        <Typography.Paragraph className="gate-discussion-body">{message.body}</Typography.Paragraph>
      </article>)}
      {controller?.replyErrors[comment.id] && <Alert type="error" message={controller.replyErrors[comment.id]?.message} />}
      {controller && (controller.canReply || !!controller.replyDrafts[comment.id] || !!controller.replyCanRetry[comment.id]) &&
        <div className="gate-inline-reply-composer">
          <Input.TextArea data-testid={TESTIDS.gate.commentReplyBody} autoSize={{ minRows: 1, maxRows: 4 }} aria-label={t('gate.review.comments.reply')}
            placeholder={t('gate.review.comments.replyPlaceholder')} disabled={!controller.canReply}
            value={controller.replyDrafts[comment.id] ?? ''} onChange={(event) => controller.setReplyBody(comment.id, event.target.value)} />
          <div className="gate-inline-reply-actions">
            {controller.canReply && <Button size="small" loading={controller.replySubmitting === comment.id}
              data-testid={TESTIDS.gate.commentReplySend} aria-label={t('gate.review.comments.sendReply')}
              disabled={!controller.canCreateReply || !controller.replyDrafts[comment.id]?.trim() || !!controller.replySubmitting || !!controller.replyCanRetry[comment.id]}
              onClick={() => void controller.saveReply(comment.id)}>{t('gate.review.comments.replyAction')}</Button>}
            {controller.replyCanRetry[comment.id] && <Button size="small" disabled={!!controller.replySubmitting}
              onClick={() => void controller.retryReply(comment.id)}>{t('gate.review.retry')}</Button>}
            {(controller.conflict || controller.refreshFailed) && <Button size="small" loading={controller.refreshing}
              disabled={controller.submitting || !!controller.replySubmitting} onClick={() => void controller.refreshReview()}>
              {t('gate.review.refresh')}
            </Button>}
          </div>
        </div>}
    </div>
  </section>;
}
