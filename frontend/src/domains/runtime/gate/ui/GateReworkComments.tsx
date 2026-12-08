import { selectionPath } from '@domains/runtime/code';
import { useState } from 'react';
import { Button, Checkbox, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import type { FileSelectionContext } from '@domains/runtime/code';
import type { ReworkCommentSelectionController } from '../hooks/useReworkComments';
import { commentSelection } from '../model/commentTypes';
import type { GateReviewComment, GateReviewReply } from '../model/commentTypes';
import { reworkBranchState } from '../model/reworkComments';
import { GateReviewIcon } from './GateReviewPrimitives';

export interface GateReworkCommentsProps {
  selection: ReworkCommentSelectionController;
  onJump?: (context: FileSelectionContext) => void;
}

export function GateReworkComments({ selection, onJump }: GateReworkCommentsProps) {
  const { t } = useTranslation();
  const [expanded, setExpanded] = useState<Set<string>>(new Set());
  const groups = new Map<string, { context: FileSelectionContext; roots: GateReviewComment[] }>();
  for (const root of selection.comments) {
    const context = commentSelection(root);
    if (!context) continue;
    const key = JSON.stringify([context.contextType ?? 'CODE', selectionPath(context), context.contextType === 'RUN_ARTIFACT' ? context.artifactContext.content_sha256 : null]);
    const group = groups.get(key) ?? { context, roots: [] };
    group.roots.push(root);
    groups.set(key, group);
  }
  const expandable = selection.comments.filter((root) => root.replies?.length);
  const allExpanded = expandable.length > 0 && expandable.every((root) => expanded.has(root.id));
  const toggleExpanded = (id: string) => setExpanded((previous) => {
    const next = new Set(previous);
    if (next.has(id)) next.delete(id); else next.add(id);
    return next;
  });
  const row = (message: GateReviewComment | GateReviewReply, root?: GateReviewComment) => {
    const state = root ? reworkBranchState(root, selection.selectedIds)
      : { checked: selection.selectedIds.has(message.id), indeterminate: false };
    const repliesOpen = expanded.has(message.id);
    const expandable = !!root?.replies?.length;
    const context = root ? commentSelection(root) : null;
    return <div className={`gate-rework-comment-row${!root ? ' is-reply' : ''}`} key={message.id}>
      {expandable ? <button type="button" className="gate-rework-expand" aria-expanded={repliesOpen}
        aria-controls={`gate-rework-replies-${message.id}`}
        aria-label={t(`gate.review.reworkComments.${repliesOpen ? 'collapse' : 'expand'}`, { count: root!.replies!.length })}
        onClick={() => toggleExpanded(message.id)}><GateReviewIcon name={repliesOpen ? 'down' : 'right'} /></button>
        : <span className="gate-rework-expand-spacer" />}
      <Checkbox className="gate-rework-comment-choice" checked={state.checked} indeterminate={state.indeterminate}
        aria-label={t('gate.review.reworkComments.include', { body: message.body })}
        onChange={(event) => selection.toggle(message.id, event.target.checked)}>
        <span className="gate-rework-comment-copy">
          <span className="gate-rework-comment-by">{message.author_display_name?.trim() || message.author_username} · {message.author_role}
            {context && ` · ${context.contextType === 'RUN_ARTIFACT' ? '' : `${context.diffSide} · `}L${context.range.startLineNumber}–L${context.range.endLineNumber}`}</span>
          <span className="gate-rework-comment-text">{message.body}</span>
          {/* Индикатор ответов лежит внутри label чекбокса: без preventDefault клик
              переключал бы выбор ветки вместо сворачивания. Роль кнопки несёт шеврон рядом. */}
          {expandable && <span className="gate-rework-comment-more"
            onClick={(event) => { event.preventDefault(); event.stopPropagation(); toggleExpanded(message.id); }}>
            {t(`gate.review.reworkComments.${repliesOpen ? 'collapse' : 'expand'}`, { count: root!.replies!.length })}
          </span>}
        </span>
      </Checkbox>
    </div>;
  };
  return <section className="gate-rework-comments" aria-label={t('gate.review.reworkComments.title')}>
    <div className="gate-rework-comments-heading"><Typography.Text strong>{t('gate.review.reworkComments.title')}</Typography.Text>
      {selection.comments.length > 0 && <span className="gate-rework-selected-count" aria-live="polite">{t('gate.review.reworkComments.selected', { count: selection.selectedCount })}</span>}
    </div>
    <Typography.Paragraph type="secondary">{t('gate.review.reworkComments.hint')}</Typography.Paragraph>
    {selection.comments.length === 0 ? <Typography.Text type="secondary">{t('gate.review.reworkComments.empty')}</Typography.Text> : <>
      <div className="gate-rework-comments-toolbar">
        <Checkbox checked={selection.allSelected} indeterminate={!selection.allSelected && selection.selectedCount > 0}
          onChange={(event) => selection.toggleAll(event.target.checked)}>{t('gate.review.reworkComments.selectAll')}</Checkbox>
        {expandable.length > 0 && <Button type="link" size="small" onClick={() => setExpanded(allExpanded ? new Set() : new Set(expandable.map((root) => root.id)))}>
          {t(`gate.review.reworkComments.${allExpanded ? 'collapseAll' : 'expandAll'}`)}
        </Button>}
      </div>
      <div className="gate-rework-comments-scroll">
        {[...groups.entries()].map(([key, group]) => <section className="gate-rework-comment-group" key={key}>
          <header><GateReviewIcon name="file" /><span>{t(group.context.contextType === 'RUN_ARTIFACT' ? 'gate.review.comments.runSource' : 'gate.review.comments.projectSource')} · </span><a href={`#gate-comment-${group.roots[0]!.id}`} onClick={(event) => { event.preventDefault(); onJump?.(group.context); }}>
            {selectionPath(group.context)}
          </a></header>
          {group.roots.map((root) => {
            const repliesOpen = expanded.has(root.id);
            return <div className="gate-rework-comment-branch" key={root.id}>
              {row(root, root)}
              <details className="gate-rework-comment-snippet"><summary>{t('gate.review.comments.originalContext')}</summary><pre className="gate-discussion-code">{root.selected_text}</pre></details>
              {!!root.replies?.length && <>
                {repliesOpen && <div className="gate-rework-comment-replies" id={`gate-rework-replies-${root.id}`}>{root.replies.map((reply) => row(reply))}</div>}
              </>}
            </div>;
          })}
        </section>)}
      </div>
    </>}
  </section>;
}
