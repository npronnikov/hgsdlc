import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { useState } from 'react';
import { apiRequest } from '@shared/api/request';
import { i18n } from '@shared/index';
import { GatePanel } from './GatePanel';
import { activeReviewFixture, reviewFixture } from '../testing/reviewFixtures';
import { commentFixture, generalCommentFixture, selectionContext } from '../testing/commentFixtures';
import type { GateReview } from '../model/reviewTypes';
import type { CodeChangesWorkbenchProps } from '../../code/ui/CodeChangesWorkbench';
const captureDecorations = vi.hoisted(() => vi.fn());
vi.mock('@shared/api/request', async () => ({ ...await vi.importActual('@shared/api/request'), apiRequest: vi.fn() }));
vi.mock('@shared/auth/AuthContext', () => ({ useAuth: () => ({ user: { roles: ['ADMIN'] }, loading: false }) }));
vi.mock('@domains/runtime/code', async () => ({ ...await vi.importActual('@domains/runtime/code'),
  CodeChangesWorkbench: ({ contextMenu, decorations, inlineThreads }: CodeChangesWorkbenchProps) => {
    captureDecorations(decorations);
    const [next, setNext] = useState(false);
    return <div data-testid="workbench">
      <button disabled={!contextMenu} onClick={() => contextMenu?.({ x: 0, y: 0, selectedText: next ? 'different' : 'old',
        range: selectionContext.range, selectionContext: next ? { ...selectionContext, repositoryAlias: 'frontend', filePath: 'new.ts', selectedText: 'different' } : selectionContext })}>Select code</button>
      <button onClick={() => setNext(true)}>Switch file</button>
      {inlineThreads?.map((thread) => <div key={thread.id}>{thread.content}</div>)}
    </div>;
  },
}));
let review: GateReview;
let stored: ReturnType<typeof commentFixture>[];
let postFailure: number | 'network' | null;
let readFailure: 'review' | 'comments' | null;
const gate = { gate_id: 'gate-1', gate_kind: 'human_approval', status: 'awaiting_assignee_decision',
  resource_version: 3, assignee_role: 'PRODUCT_OWNER', payload: { rework_discard_available: true } };
beforeEach(async () => {
  await i18n.changeLanguage('en'); review = activeReviewFixture(); stored = []; postFailure = null; readFailure = null;
  vi.mocked(apiRequest).mockReset();
  vi.mocked(apiRequest).mockImplementation(async (path, options) => {
    if (path === '/runs/run-1') return { run_id: 'run-1', status: 'waiting_gate', current_gate: gate };
    if (path === '/runtime/gates/gate-1/review') {
      if (readFailure === 'review') throw new Error('review unavailable');
      return review;
    }
    if (path === '/gates/gate-1/changes') return {};
    if (path.endsWith('/review-comments')) {
      if (options?.method === 'POST') {
        if (postFailure === 'network') throw new TypeError('network');
        if (postFailure) throw Object.assign(new Error('slot changed'), { status: postFailure });
        const command = JSON.parse(String(options.body));
        const comment = command.file_path ? commentFixture({ ...command, id: 'server-saved' }) : generalCommentFixture({ ...command, id: 'general-saved' }); stored = [...stored, comment];
        review = { ...review, slots: [{ ...review.slots[0]!, reviewer_user_id: 'owner', reviewer_username: 'qa-owner', status: 'IN_PROGRESS', version: '5' }],
          permissions: { ...review.permissions, reviewer_slot_version: '5' }, comment_summary: { count: 1, latest_created_at: comment.created_at } };
        return comment;
      }
      if (readFailure === 'comments') throw new Error('comments unavailable');
      return stored;
    }
    if (path.endsWith('/request-rework')) return { status: 'rework_requested' };
    if (path.endsWith('/start-review')) return activeReviewFixture();
    throw new Error(path);
  });
});
async function draft() {
  fireEvent.click(await screen.findByRole('button', { name: 'Select code' }));
  fireEvent.change(await screen.findByRole('textbox', { name: 'Review comment' }), { target: { value: 'saved inline body' } });
}
describe('selected gate persisted comments and10.3 integration', () => {
  it('reviewer saves immediately, freezes context over file switch, refreshes claimed owner, observes list and never resolves', async () => {
    const onResolved = vi.fn(); render(<GatePanel runId="run-1" gateId="gate-1" onResolved={onResolved} />);
    await draft(); fireEvent.click(screen.getByRole('button', { name: 'Switch file' }));
    fireEvent.click(screen.getByRole('button', { name: 'Save comment' }));
    expect(await screen.findByText('saved inline body')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Approval participants' }));
    expect(await screen.findByText('qa-owner')).toBeInTheDocument(); expect(onResolved).not.toHaveBeenCalled();
    expect(screen.queryByRole('textbox', { name: 'Review comment' })).toBeNull();
    const command = JSON.parse(String(vi.mocked(apiRequest).mock.calls.find(([,o]) => o?.method === 'POST')?.[1]?.body));
    expect(command).toMatchObject({ repository_alias: 'backend', file_path: 'src/a.ts', selected_text: 'old' });
    expect(screen.queryByTestId('gate-approve-open')).toBeNull();
  });
  it('assignee observes during review, can comment without claiming reviewer rights or direct actions', async () => {
    review.permissions = { ...reviewFixture().permissions, can_approve: false, can_rework: false, can_takeover: false };
    stored = [commentFixture()]; render(<GatePanel runId="run-1" gateId="gate-1" />);
    expect(await screen.findByText('original-login')).toBeInTheDocument(); await draft();
    fireEvent.click(screen.getByRole('button', { name: 'Save comment' }));
    await screen.findByText('saved inline body');
    const command = JSON.parse(String(vi.mocked(apiRequest).mock.calls.find(([,o]) => o?.method === 'POST')?.[1]?.body));
    expect(command).not.toHaveProperty('reviewer_role'); expect(command).not.toHaveProperty('expected_slot_version');
    expect(screen.queryByRole('button', { name: 'Approve' })).toBeNull(); expect(screen.queryByRole('button', { name: 'Rework' })).toBeNull();
  });
  it('final reviewer slot retains server discussion permissions', async () => {
    stored = [commentFixture()]; review.slots[0]!.status = 'APPROVED'; review.permissions.can_review_decide = false;
    render(<GatePanel runId="run-1" gateId="gate-1" />);
    await screen.findByText('original-login'); expect(screen.getByRole('button', { name: 'Select code' })).toBeEnabled();
  });
  it('closed noncurrent gate shows original persisted history without any workspace request or resolution', async () => {
    stored = [commentFixture()]; review = activeReviewFixture({ phase: 'APPROVED' });
    const implementation = vi.mocked(apiRequest).getMockImplementation()!;
    vi.mocked(apiRequest).mockImplementation(async (path, options) => {
      if (path === '/runs/run-1') return { run_id: 'run-1', status: 'completed', current_gate: { gate_id: 'next' } };
      if (path === '/runs/run-1/gates') return [{ ...gate, status: 'approved' }];
      if (path.endsWith('/changes') || path.includes('/diff')) throw new Error('workspace cleaned');
      return implementation(path, options);
    });
    const onResolved = vi.fn(); render(<GatePanel runId="run-1" gateId="gate-1" onResolved={onResolved} />);
    await screen.findByText('original-login'); expect(screen.getByText('old')).toBeInTheDocument();
    expect(screen.queryByTestId('workbench')).toBeNull(); expect(onResolved).not.toHaveBeenCalled();
    expect(vi.mocked(apiRequest).mock.calls.some(([p]) => p.endsWith('/changes') || p.includes('/diff'))).toBe(false);
  });
  it('comment409 retains draft and refreshes selected state/list, with deliberate refresh before save', async () => {
    postFailure = 409; render(<GatePanel runId="run-1" gateId="gate-1" />); await draft();
    fireEvent.click(screen.getByRole('button', { name: 'Save comment' }));
    await screen.findAllByText('slot changed'); expect(screen.getByRole('textbox', { name: 'Review comment' })).toHaveValue('saved inline body');
    expect(screen.getByRole('button', { name: 'Save comment' })).toBeDisabled();
    const afterPost = vi.mocked(apiRequest).mock.calls.slice(vi.mocked(apiRequest).mock.calls.findIndex(([,o]) => o?.method === 'POST') + 1);
    expect(afterPost.some(([p]) => p.endsWith('/review'))).toBe(true); expect(afterPost.some(([p]) => p.endsWith('/review-comments'))).toBe(true);
    postFailure = null; fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Refresh review' }));
    await waitFor(() => expect(screen.getByRole('button', { name: 'Save comment' })).toBeEnabled());
    fireEvent.click(screen.getByRole('button', { name: 'Save comment' })); await screen.findByText('saved inline body');
  });
  it.each(['review', 'comments'] as const)('modal refresh failure in %s retains frozen draft and guard until successful explicit recovery', async (failure) => {
    const onResolved = vi.fn(); postFailure = 409;
    render(<GatePanel runId="run-1" gateId="gate-1" onResolved={onResolved} />); await draft();
    fireEvent.click(screen.getByRole('button', { name: 'Save comment' }));
    await screen.findAllByText('slot changed');
    const modal = within(screen.getByRole('dialog'));
    readFailure = failure;
    fireEvent.click(modal.getByRole('button', { name: 'Refresh review' }));
    await modal.findByText('Unable to load or update review');
    expect(modal.getByRole('textbox', { name: 'Review comment' })).toHaveValue('saved inline body');
    expect(modal.getByText(/backend.*src\/a.ts/)).toBeInTheDocument();
    expect(modal.getByText('old')).toBeInTheDocument();
    expect(modal.getByRole('button', { name: 'Save comment' })).toBeDisabled();
    expect(vi.mocked(apiRequest).mock.calls.filter(([,o]) => o?.method === 'POST')).toHaveLength(1);
    readFailure = null; postFailure = null;
    review.permissions.reviewer_slot_version = '6';
    fireEvent.click(modal.getByRole('button', { name: 'Refresh review' }));
    await waitFor(() => expect(modal.getByRole('button', { name: 'Save comment' })).toBeEnabled());
    expect(vi.mocked(apiRequest).mock.calls.filter(([,o]) => o?.method === 'POST')).toHaveLength(1);
    fireEvent.click(modal.getByRole('button', { name: 'Save comment' })); await screen.findByText('saved inline body');
    const posts = vi.mocked(apiRequest).mock.calls.filter(([,o]) => o?.method === 'POST');
    expect(JSON.parse(String(posts[1]?.[1]?.body))).toMatchObject({ selected_text: 'old', body: 'saved inline body' });
    expect(onResolved).not.toHaveBeenCalled();
  });
  it.each(['direct', 'start'] as const)('sends selected code comments and manual instruction through %s Rework', async (kind) => {
    stored = [commentFixture({ body: 'persisted inline body' })]; review = reviewFixture(); review.permissions.can_start_review = true;
    render(<GatePanel runId="run-1" gateId="gate-1" />); await screen.findByText('persisted inline body');
    fireEvent.click(screen.getByRole('button', { name: 'Actions' }));
    fireEvent.click(await screen.findByRole('menuitem', { name: 'Send for rework' }));
    fireEvent.change(screen.getByTestId('gate-rework-instruction'), { target: { value: 'general only' } });
    expect(screen.queryByText('No rework requests yet')).toBeNull(); expect(screen.queryByRole('button', { name: /remove/i })).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: kind === 'start' ? 'Send for review' : 'Send for rework' }));
    await waitFor(() => expect(vi.mocked(apiRequest).mock.calls.some(([,o]) => o?.method === 'POST')).toBe(true));
    const command = JSON.parse(String(vi.mocked(apiRequest).mock.calls.find(([,o]) => o?.method === 'POST')?.[1]?.body));
    const instruction = kind === 'start' ? command.rework.instruction : command.instruction;
    expect(instruction).toContain('general only');
    expect(instruction).toContain('persisted inline body');
  });
});

it('replaces auxiliary discussion controls with anchored code threads and excludes general topics', async () => {
  stored = [commentFixture(), generalCommentFixture({ id: 'general' })];
  captureDecorations.mockClear();
  render(<GatePanel runId="run-1" gateId="gate-1" />);
  await screen.findByText('original-login');
  expect(screen.queryByRole('button', { name: 'Files' })).toBeNull();
  expect(screen.queryByRole('button', { name: 'Discussions' })).toBeNull();
  expect(screen.queryByRole('textbox', { name: 'General comment' })).toBeNull();
  expect(screen.queryByText('general topic')).toBeNull();
  expect(captureDecorations.mock.lastCall?.[0]).toBeUndefined();
  expect(screen.getByTestId('workbench')).toBeInTheDocument();
});

it('keeps closed code history available without loading a cleared workspace', async () => {
  stored = [commentFixture(), generalCommentFixture({ id: 'general' })];
  review = activeReviewFixture({ phase: 'APPROVED' });
  const implementation = vi.mocked(apiRequest).getMockImplementation()!;
  vi.mocked(apiRequest).mockImplementation(async (path, options) => {
    if (path === '/runs/run-1') return { run_id: 'run-1', status: 'completed', current_gate: { gate_id: 'next' } };
    if (path === '/runs/run-1/gates') return [{ ...gate, status: 'approved' }];
    return implementation(path, options);
  });
  render(<GatePanel runId="run-1" gateId="gate-1" />);
  await screen.findByText('original-login');
  expect(screen.getByText('old')).toBeInTheDocument();
  expect(screen.queryByText('general topic')).toBeNull();
  expect(screen.queryByRole('textbox', { name: 'General comment' })).toBeNull();
  expect(vi.mocked(apiRequest).mock.calls.some(([path]) => path.endsWith('/changes') || path.includes('/diff'))).toBe(false);
});


it('keeps an uncertain reply visible and replays it exactly after the gate closes', async () => {
  stored = [commentFixture()];
  const implementation = vi.mocked(apiRequest).getMockImplementation()!;
  const posts: unknown[] = [];
  vi.mocked(apiRequest).mockImplementation(async (path, options) => {
    if (path.endsWith('/replies')) {
      posts.push({ body: options?.body, headers: options?.headers });
      if (posts.length === 1) throw new TypeError('response lost');
      const command = JSON.parse(String(options?.body));
      return { id: 'reply-saved', gate_id: 'gate-1', root_comment_id: 'server-1',
        author_user_id: 'qa', author_username: 'reply-author', author_role: 'QA',
        created_at: '2026-10-20T10:00:00Z', ...command };
    }
    return implementation(path, options);
  });
  render(<GatePanel runId="run-1" gateId="gate-1" />);
  fireEvent.change(await screen.findByRole('textbox', { name: 'Reply' }), { target: { value: 'uncertain reply' } });
  fireEvent.click(screen.getByRole('button', { name: 'Send reply' }));
  await screen.findByRole('button', { name: 'Retry original request' });
  review = activeReviewFixture({ phase: 'APPROVED' });
  await screen.findByRole('button', { name: 'Show diff' }, { timeout: 5000 });
  expect(screen.getByRole('textbox', { name: 'Reply' })).toHaveValue('uncertain reply');
  expect(screen.getByRole('textbox', { name: 'Reply' })).toBeDisabled();
  expect(screen.queryByRole('button', { name: 'Send reply' })).toBeNull();
  fireEvent.click(screen.getByRole('button', { name: 'Retry original request' }));
  await screen.findByText('uncertain reply');
  expect(posts).toHaveLength(2);
  expect(posts[1]).toEqual(posts[0]);
});
