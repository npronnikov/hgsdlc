import { render, screen, fireEvent, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { GateReviewComments } from './GateReviewComments';
import { GateReviewCommentModal } from './GateReviewCommentModal';
import { commentFixture, generalCommentFixture, selectionContext } from '../testing/commentFixtures';
import { i18n } from '@shared/index';
import type { CodeDiffContext } from '../../code/model/types';
import type { UseGateReviewCommentsResult } from '../hooks/useGateReviewComments';
beforeEach(async () => { await i18n.changeLanguage('en'); });
const visible: CodeDiffContext = { ...selectionContext, originalContent: 'old', modifiedContent: 'new', visibleSides: ['BASE', 'HEAD'] };
it('shows current profile names for code/general roots and replies as plain text', () => {
  const { container } = render(<GateReviewComments comments={[
    commentFixture({ author_display_name: 'Иван Петров', replies: [{
      id: 'named-reply', gate_id: 'gate-1', root_comment_id: 'server-1', author_user_id: 'sa',
      author_username: 'architect-login', author_display_name: '<b>Анна</b>', author_role: 'SA',
      body: 'answer', created_at: 'now', client_request_id: 'request',
    }] }), generalCommentFixture({ id: 'general', author_display_name: 'Мария' }),
  ]} />);
  expect(screen.getByText('Иван Петров')).toBeInTheDocument();
  expect(screen.getByText('Мария')).toBeInTheDocument();
  expect(screen.getByText('<b>Анна</b>')).toBeInTheDocument();
  expect(screen.queryByText('original-login')).toBeNull();
  expect(screen.queryByText('architect-login')).toBeNull();
  expect(container.querySelector('b')).toBeNull();
});

it.each([undefined, null, '', '   '])('falls back to saved login for unusable display name %s', (name) => {
  render(<GateReviewComments comments={[commentFixture({ author_display_name: name, replies: [{
    id: 'fallback-reply', gate_id: 'gate-1', root_comment_id: 'server-1', author_user_id: 'sa',
    author_username: 'reply-login', author_display_name: name, author_role: 'SA', body: 'reply',
    created_at: 'now', client_request_id: 'request',
  }] })]} />);
  expect(screen.getByText('original-login')).toBeInTheDocument();
  expect(screen.getByText('reply-login')).toBeInTheDocument();
});

describe('immutable review comment UI', () => {
  it('shows saved author/role/time and historical snippet independently of workspace, without mutation controls', () => {
    render(<GateReviewComments comments={[commentFixture()]} />);
    expect(screen.getByText('original-login')).toBeInTheDocument(); expect(screen.getByText('QA')).toBeInTheDocument();
    expect(screen.getByText('2026-10-08T10:00:00Z')).toBeInTheDocument(); expect(screen.getByText('old')).toBeInTheDocument();
    expect(screen.getByText(/backend.*src\/a.ts/)).toBeInTheDocument();
    expect(screen.getByText('Historical selection')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /edit|remove|delete|resolve|reply/i })).toBeNull();
  });
  it('jumps only on exact repo/path/side/revisions/range/snippet matching, otherwise retains historical snippet', () => {
    const onJump = vi.fn(); const comment = commentFixture();
    const { rerender } = render(<GateReviewComments comments={[comment]} currentContext={visible} onJump={onJump} />);
    fireEvent.click(screen.getByRole('link', { name: /backend.*src\/a.ts/ })); expect(onJump).toHaveBeenCalledWith(selectionContext);
    for (const currentContext of [
      { ...visible, repositoryAlias: 'frontend' }, { ...visible, filePath: 'renamed.ts' },
      { ...visible, headSha: 'c'.repeat(40) }, { ...visible, baseSha: 'd'.repeat(40) },
      { ...visible, originalContent: 'changed' }, { ...visible, visibleSides: ['HEAD'] as Array<'HEAD'> }, null,
    ]) {
      rerender(<GateReviewComments comments={[comment]} currentContext={currentContext} onJump={onJump} />);
      expect(screen.getByRole('link', { name: /backend.*src\/a.ts/ })).toBeInTheDocument(); expect(screen.getByText('old')).toBeInTheDocument();
    }
  });
  it('modal displays frozen metadata and preserves failed draft and explicit original replay controls', () => {
    const setBody = vi.fn(); const retry = vi.fn();
    const controller = { draft: { context: selectionContext, body: 'unsaved' }, canCreate: false,
      canRetry: true, submitting: false, error: new Error('network'), setBody, retry, close: vi.fn(), save: vi.fn() } as unknown as UseGateReviewCommentsResult;
    render(<GateReviewCommentModal comments={controller} />);
    expect(screen.getByText(/backend.*src\/a.ts/)).toBeInTheDocument(); expect(screen.getByText('old')).toBeInTheDocument();
    expect(screen.getByRole('textbox', { name: 'Review comment' })).toHaveValue('unsaved');
    expect(screen.getByRole('button', { name: 'Save comment' })).toBeDisabled();
    fireEvent.click(screen.getByRole('button', { name: 'Retry original request' })); expect(retry).toHaveBeenCalledTimes(1);
  });
  it('offers conflict recovery inside the masked dialog and protects draft while refreshing', () => {
    const refreshReview = vi.fn();
    const controller = { draft: { context: selectionContext, body: 'unsaved' }, canCreate: false,
      conflict: true, refreshing: true, refreshFailed: true, submitting: false,
      refreshReview, setBody: vi.fn(), close: vi.fn(), save: vi.fn() } as unknown as UseGateReviewCommentsResult;
    const { rerender } = render(<GateReviewCommentModal comments={controller} />);
    const modal = within(screen.getByRole('dialog'));
    expect(modal.getByRole('button', { name: /Refresh review$/ })).toBeInTheDocument();
    expect(modal.getByRole('button', { name: 'Cancel' })).toBeDisabled();
    expect(modal.getByRole('button', { name: 'Save comment' })).toBeDisabled();
    expect(modal.getByRole('textbox', { name: 'Review comment' })).toHaveValue('unsaved');
    expect(modal.getByText('Unable to load or update review')).toBeInTheDocument();
    rerender(<GateReviewCommentModal comments={{ ...controller, refreshing: false }} />);
    fireEvent.click(modal.getByRole('button', { name: 'Refresh review' }));
    expect(refreshReview).toHaveBeenCalledTimes(1);
    expect(controller.close).not.toHaveBeenCalled(); expect(controller.save).not.toHaveBeenCalled();
  });
  it.each(['en', 'ru'])('renders %s translations without raw comment keys', async (language) => {
    await i18n.changeLanguage(language);
    const { container } = render(<GateReviewComments comments={[commentFixture()]} />);
    expect(container.textContent).not.toContain('gate.review.comments.');
  });
});

it('renders flat replies and sends thread draft without losing historical context', () => {
  const setReplyBody = vi.fn(); const saveReply = vi.fn();
  const replyController = { canReply: true, canCreateReply: true, replyDrafts: { 'server-1': 'draft answer' }, replyErrors: {}, setReplyBody, saveReply } as unknown as UseGateReviewCommentsResult;
  render(<GateReviewComments comments={[{ ...commentFixture(), replies: [{ id: 'reply-1', gate_id: 'gate-1', root_comment_id: 'server-1', author_user_id: 'sa', author_username: 'architect', author_role: 'SA', body: 'persisted answer', created_at: 'now', client_request_id: 'request' }] }]} replyController={replyController} />);
  expect(screen.getByText('persisted answer')).toBeInTheDocument();
  expect(screen.getByText('architect')).toBeInTheDocument();
  expect(screen.getByRole('textbox', { name: 'Reply' })).toHaveValue('draft answer');
  fireEvent.click(screen.getByRole('button', { name: 'Send reply' }));
  expect(saveReply).toHaveBeenCalledWith('server-1');
});

it('filters roots by selected repository and file while preserving all threads by default', () => {
  render(<GateReviewComments comments={[commentFixture(), commentFixture({ id: 'other', repository_alias: 'frontend', body: 'different repository' })]} currentContext={visible} />);
  expect(screen.getByText('different repository')).toBeInTheDocument();
  fireEvent.click(screen.getByRole('checkbox', { name: 'Selected file only' }));
  expect(screen.queryByText('different repository')).toBeNull();
  expect(screen.getByText('fix this')).toBeInTheDocument();
});

it('disables reply submission while another command is pending without disabling the draft', () => {
  const replyController = { canReply: true, canCreateReply: false, replyDrafts: { 'server-1': 'draft' },
    replyErrors: {} } as unknown as UseGateReviewCommentsResult;
  render(<GateReviewComments comments={[commentFixture()]} replyController={replyController} />);
  expect(screen.getByRole('textbox', { name: 'Reply' })).toBeEnabled();
  expect(screen.getByRole('button', { name: 'Send reply' })).toBeDisabled();
});

it('keeps an edited reply draft visible but disables fresh sending until the original request is confirmed', () => {
  const replyController = { canReply: true, canCreateReply: true, replyDrafts: { 'server-1': 'edited draft' }, replyErrors: {},
    replyCanRetry: { 'server-1': true } } as unknown as UseGateReviewCommentsResult;
  render(<GateReviewComments comments={[commentFixture()]} replyController={replyController} />);
  expect(screen.getByRole('textbox', { name: 'Reply' })).toHaveValue('edited draft');
  expect(screen.getByRole('textbox', { name: 'Reply' })).toBeEnabled();
  expect(screen.getByRole('button', { name: 'Send reply' })).toBeDisabled();
  expect(screen.getByRole('button', { name: 'Retry original request' })).toBeEnabled();
});

it('shows closed-gate draft read-only and offers only an exact uncertain replay', () => {
  const retryReply = vi.fn();
  const replyController = { canReply: false, canCreateReply: false, replyDrafts: { 'server-1': 'retained draft' }, replyErrors: {}, replyCanRetry: { 'server-1': true }, retryReply } as unknown as UseGateReviewCommentsResult;
  render(<GateReviewComments comments={[commentFixture()]} replyController={replyController} />);
  expect(screen.getByRole('textbox', { name: 'Reply' })).toHaveValue('retained draft');
  expect(screen.getByRole('textbox', { name: 'Reply' })).toBeDisabled();
  expect(screen.queryByRole('button', { name: 'Send reply' })).toBeNull();
  fireEvent.click(screen.getByRole('button', { name: 'Retry original request' }));
  expect(retryReply).toHaveBeenCalledWith('server-1');
});

it('retains exact uncertain retry after the draft was cleared and gate closed', () => {
  const retryReply = vi.fn();
  const replyController = { canReply: false, canCreateReply: false, replyDrafts: { 'server-1': '' }, replyErrors: {}, replyCanRetry: { 'server-1': true }, retryReply } as unknown as UseGateReviewCommentsResult;
  render(<GateReviewComments comments={[commentFixture()]} replyController={replyController} />);
  fireEvent.click(screen.getByRole('button', { name: 'Retry original request' }));
  expect(retryReply).toHaveBeenCalledWith('server-1');
  expect(screen.queryByRole('button', { name: 'Send reply' })).toBeNull();
});


it('renders saved code as a code block and hides raw revisions in cards and the modal', () => {
  const { container } = render(<><GateReviewComments comments={[commentFixture()]} currentContext={visible} />
    <GateReviewCommentModal comments={{ draft: { context: selectionContext, body: 'draft' }, close: vi.fn() } as unknown as UseGateReviewCommentsResult} /></>);
  expect(container.querySelector('pre > code')?.textContent).toBe('old');
  expect(screen.queryByText(/BASE a{40}/)).toBeNull();
  expect(screen.queryByText(/HEAD b{40}/)).toBeNull();
});

it.each([visible, null])('keeps general discussions visible under the file filter, including without a selected file (%j)', (currentContext) => {
  render(<GateReviewComments comments={[
    generalCommentFixture({ id: 'general' }),
    commentFixture(),
    commentFixture({ id: 'other-file', file_path: 'src/b.ts', body: 'other file' }),
    commentFixture({ id: 'other-repository', repository_alias: 'frontend', body: 'other repository' }),
  ]} currentContext={currentContext} onJump={vi.fn()} />);
  expect(screen.getByText('general topic')).toBeInTheDocument();
  const general = screen.getByText('general topic').closest('[data-comment-id]')! as HTMLElement;
  expect(within(general).queryByRole('link')).toBeNull();
  expect(within(general).queryByText('Historical selection')).toBeNull();
  fireEvent.click(screen.getByRole('checkbox', { name: 'Selected file only' }));
  expect(screen.getByText('general topic')).toBeInTheDocument();
  expect(screen.queryByText('other file')).toBeNull();
  expect(screen.queryByText('other repository')).toBeNull();
  if (currentContext) expect(screen.getByText('fix this')).toBeInTheDocument();
  else expect(screen.queryByText('fix this')).toBeNull();
});


it('activates the file range anchor using Enter and retains the saved context', async () => {
  const onJump = vi.fn();
  render(<GateReviewComments comments={[commentFixture()]} currentContext={visible} onJump={onJump} />);
  const link = screen.getByRole('link', { name: /backend.*src\/a.ts/ });
  link.focus();
  await userEvent.keyboard('{Enter}');
  expect(onJump).toHaveBeenCalledWith(selectionContext);
});


it('does not label an unselected file historical merely because another file is visible', () => {
  render(<GateReviewComments comments={[commentFixture()]} currentContext={{ ...visible, filePath: 'other.ts' }} onJump={vi.fn()} />);
  expect(screen.queryByText('Historical selection')).toBeNull();
  expect(screen.getByText('old')).toBeInTheDocument();
});
