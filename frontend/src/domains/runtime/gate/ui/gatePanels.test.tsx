// Слитный сьют: 8 исходных файлов (рецепт merge-suites v2 + канонический мок-харнесс).

import { useState } from 'react';
import type { ComponentType } from 'react';
import { beforeEach, describe, expect, it, vi, afterEach } from 'vitest';
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { apiRequest } from '@shared/api/request';
import { i18n } from '@shared/index';
import { GatePanel } from './GatePanel';
import { activeReviewFixture, reviewFixture } from '../testing/reviewFixtures';
import { commentFixture, generalCommentFixture, selectionContext } from '../testing/commentFixtures';
import type { GateReview } from '../model/reviewTypes';
import type { CodeChangesWorkbenchProps } from '../../code/ui/CodeChangesWorkbench';
import { GateActionRail } from './GateActionRail';
import userEvent from '@testing-library/user-event';
import { GateReviewComments } from './GateReviewComments';
import { GateReviewCommentModal, GateVisualEditor } from './GateReviewCommentModal';
import type { CodeDiffContext } from '../../code/model/types';
import type { UseGateReviewCommentsResult } from '../hooks/useGateReviewComments';
import { GateReviewPanel } from './GateReviewPanel';
import { GateReviewParticipants } from './GateReviewParticipants';
import type { UseGateReviewResult } from '../hooks/useGateReview';
import { useReworkComments } from '../hooks/useReworkComments';
import { GateReworkComments } from './GateReworkComments';
import { RequestReworkModal, ReworkRequestList, ReworkPolicyControls } from './GateReworkPanel';
import type { RequestDraft, ReworkRequest } from '../model/types';
import { GateTakeoverPanel, GateTakeoverEmptyDiff } from './GateTakeoverPanel';
import { TAKEOVER_PANEL_CONFIG } from '../model/gateUtils';
import { PermissionVisibilityContext } from '@shared/rbac/PermissionVisibility';

// Канонический мок-харнесс gate-ui: importActual-spread + точечные override.
// apiRequest → vi.fn; useAuth → мутабельный authState; CodeChangesWorkbench → сменный
// дубль через workbenchMock.Component (null = настоящий компонент). Сброс — в файловом beforeEach.

vi.mock('@shared/api/request', async () => ({ ...await vi.importActual('@shared/api/request'), apiRequest: vi.fn() }));

const authState = vi.hoisted(() => ({ user: null as null | { roles: string[] }, loading: false }));
vi.mock('@shared/auth/AuthContext', async () => ({ ...await vi.importActual('@shared/auth/AuthContext'), useAuth: () => authState }));

const workbenchMock = vi.hoisted(() => ({ Component: null as null | ComponentType<CodeChangesWorkbenchProps> }));
vi.mock('@domains/runtime/code', async () => {
  const actual = await vi.importActual<typeof import('@domains/runtime/code')>('@domains/runtime/code');
  return {
    ...actual,
    CodeChangesWorkbench: (props: CodeChangesWorkbenchProps) => {
      const Stub = workbenchMock.Component ?? actual.CodeChangesWorkbench;
      return <Stub {...props} />;
    },
  };
});

// Дубль CodeChangesWorkbench для GatePanel.comments: захватывает decorations/contextMenu
// и играет сценарий «заморозки контекста при переключении файла» (кнопки Select code / Switch file).
const CapturingWorkbench = ({ contextMenu, decorations, inlineThreads, jumpTo }: CodeChangesWorkbenchProps) => {
  captureDecorations(decorations);
  const [next, setNext] = useState(false);
  return <div data-testid="workbench" data-jump-path={jumpTo?.contextType === 'RUN_ARTIFACT' ? jumpTo.artifactContext.workspace_path : undefined}>
    <button disabled={!contextMenu} onClick={() => contextMenu?.({ x: 0, y: 0, selectedText: next ? 'different' : 'old',
      range: selectionContext.range, selectionContext: next ? { ...selectionContext, repositoryAlias: 'frontend', filePath: 'new.ts', selectedText: 'different' } : selectionContext })}>Select code</button>
    <button onClick={() => setNext(true)}>Switch file</button>
    {inlineThreads?.map((thread) => <div key={thread.id}>{typeof thread.content === 'function' ? thread.content({ outdated: false, originalContext: null }) : thread.content}</div>)}
  </div>;
};

beforeEach(() => {
  authState.user = null;
  authState.loading = false;
  workbenchMock.Component = null;
});

const captureDecorations = vi.hoisted(() => vi.fn());

describe('GatePanel.comments.test', () => {
let review: GateReview;
let stored: ReturnType<typeof commentFixture>[];
let postFailure: number | 'network' | null;
let readFailure: 'review' | 'comments' | null;
let latestCommand: string | null;
let commandStatus: 'accepted' | 'applied';
let confirmedContextRequired: boolean;
let ownerAvailable: boolean;
const gate = { gate_id: 'gate-1', gate_kind: 'human_approval', status: 'awaiting_assignee_decision',
  resource_version: 3, assignee_role: 'PRODUCT_OWNER', payload: { rework_discard_available: true } };
beforeEach(async () => {
  authState.user = { roles: ['ADMIN'] };
  workbenchMock.Component = CapturingWorkbench;
  await i18n.changeLanguage('en'); review = activeReviewFixture(); stored = []; postFailure = null; readFailure = null;
  latestCommand = null; commandStatus = 'accepted'; confirmedContextRequired = false; ownerAvailable = true;
  vi.mocked(apiRequest).mockReset();
  vi.mocked(apiRequest).mockImplementation(async (path, options) => {
    if (path === '/runs/run-1') return { run_id: 'run-1', status: latestCommand ? 'queued' : 'waiting_gate',
      current_gate: { ...gate, latest_command_id: latestCommand } };
    if (path === '/gates/gate-1/commands/command-1') return { gate_id: 'gate-1', run_id: 'run-1',
      command_id: 'command-1', status: commandStatus };
    if (path === '/runtime/gates/gate-1/review') {
      if (readFailure === 'review') throw new Error('review unavailable');
      return review;
    }
    if (path === '/gates/gate-1/changes') return {};
    if (path === '/runtime/gates/gate-1/review-comments/context') {
      if (!ownerAvailable) throw Object.assign(new Error('worker offline'), { status: 503 });
      return { context_signature: 'confirmed-selection' };
    }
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
      return confirmedContextRequired ? { comments: stored, discussion_version: 'version',
        confirmed_context_required: true } : stored;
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
  it('keeps the confirmed selection when the worker goes offline before the comment is sent', async () => {
    confirmedContextRequired = true;
    render(<GatePanel runId="run-1" gateId="gate-1" />);
    await draft();
    await waitFor(() => {
      const confirmed = vi.mocked(apiRequest).mock.calls.find(([path]) => path.endsWith('/review-comments/context'));
      expect(JSON.parse(String(confirmed?.[1]?.body))).toMatchObject({
        file_path: 'src/a.ts', selected_text: 'old',
      });
    });
    const submit = await screen.findByRole('button', { name: 'Save comment' });
    await waitFor(() => expect(submit).toBeEnabled());
    ownerAvailable = false;
    fireEvent.click(submit);
    await waitFor(() => {
      const submitted = vi.mocked(apiRequest).mock.calls.find(([path, opts]) =>
        path.endsWith('/review-comments') && opts?.method === 'POST');
      expect(JSON.parse(String(submitted?.[1]?.body))).toMatchObject({
        context_signature: 'confirmed-selection', selected_text: 'old', body: 'saved inline body',
      });
    });
  });

  it('shows acceptance separately from the result reported by the worker', async () => {
    latestCommand = 'command-1';
    render(<GatePanel runId="run-1" gateId="gate-1" />);
    expect(await screen.findByText('Decision accepted. Waiting to apply.')).toBeInTheDocument();
    expect(screen.queryByText('Decision applied.')).toBeNull();

    commandStatus = 'applied';
    expect(await screen.findByText('Decision applied.', {}, { timeout: 7000 })).toBeInTheDocument();
  }, 10000);

  it('opens artifact Source when a saved discussion is selected from explicit history', async () => {
    const path = '.hgsdlc/nodes/produce/attempt-1/report.md';
    stored = [commentFixture({ context_type: 'RUN_ARTIFACT', artifact_context: { workspace_path: path, content_sha256: 'a'.repeat(64) },
      repository_alias: null, file_path: null, diff_side: null, base_sha: null, head_sha: null })];
    render(<GatePanel runId="run-1" gateId="gate-1" />);
    await screen.findByText('fix this');
    const history = within(screen.getByTestId('gate-summary-card')).getByRole('button', { name: 'Discussion history' });
    expect(history).toHaveTextContent('1');
    expect(history).toHaveAttribute('aria-pressed', 'false');
    fireEvent.click(history);
    expect(history).toHaveAttribute('aria-pressed', 'true');
    expect(screen.queryByTestId('workbench')).toBeNull();
    fireEvent.click(history);
    expect(history).toHaveAttribute('aria-pressed', 'false');
    expect(screen.getByTestId('workbench')).toBeInTheDocument();
    fireEvent.click(history);
    fireEvent.click(screen.getByRole('link', { name: new RegExp(path.replaceAll('.', '\\.')) }));
    expect(screen.getByTestId('workbench')).toHaveAttribute('data-jump-path', path);
    expect(history).toHaveAttribute('aria-pressed', 'false');
  });

  it('refreshes gate changes when its kept-alive tab becomes active again', async () => {
    workbenchMock.Component = ({ refreshKey }) => <div data-testid="workbench" data-refresh-key={refreshKey} />;
    let changedFiles = 1;
    const original = vi.mocked(apiRequest).getMockImplementation()!;
    vi.mocked(apiRequest).mockImplementation((path, options) => path === '/gates/gate-1/changes'
      ? Promise.resolve({ git_summary: { files_changed: changedFiles } })
      : original(path, options));

    const { rerender } = render(<GatePanel runId="run-1" gateId="gate-1" active />);
    await screen.findByText('1 file changed');
    const workbench = await screen.findByTestId('workbench');
    const refreshBefore = Number(workbench.getAttribute('data-refresh-key'));
    const changeReads = () => vi.mocked(apiRequest).mock.calls.filter(([url]) => url === '/gates/gate-1/changes').length;
    const readsBefore = changeReads();

    rerender(<GatePanel runId="run-1" gateId="gate-1" active={false} />);
    expect(changeReads()).toBe(readsBefore);
    changedFiles = 2;
    rerender(<GatePanel runId="run-1" gateId="gate-1" active />);

    await screen.findByText('2 files changed');
    expect(changeReads()).toBe(readsBefore + 1);
    await waitFor(() => {
      expect(Number(screen.getByTestId('workbench').getAttribute('data-refresh-key'))).toBeGreaterThan(refreshBefore);
    });
  });
  it('reviewer saves immediately, freezes context over file switch, refreshes claimed owner, observes list and never resolves', async () => {
    const onResolved = vi.fn(); render(<GatePanel runId="run-1" gateId="gate-1" onResolved={onResolved} />);
    await draft(); fireEvent.click(screen.getByRole('button', { name: 'Switch file' }));
    fireEvent.click(screen.getByRole('button', { name: 'Save comment' }));
    expect(await screen.findByText('saved inline body')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Participants' }));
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
    fireEvent.click(await modal.findByRole('button', { name: 'Refresh review' }));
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
    await userEvent.hover(await screen.findByText('Rework'));
    fireEvent.click(await screen.findByTestId(kind === 'start' ? 'gate-rework-review-open' : 'gate-rework-open'));
    fireEvent.change(screen.getByTestId('gate-rework-instruction'), { target: { value: 'general only' } });
    expect(screen.queryByText('No rework requests yet')).toBeNull(); expect(screen.queryByRole('button', { name: /remove/i })).toBeNull();
    fireEvent.click(screen.getByTestId('gate-rework-confirm'));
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
  await screen.findByRole('button', { name: 'Back to gate' }, { timeout: 7000 });
  expect(screen.getByRole('textbox', { name: 'Reply' })).toHaveValue('uncertain reply');
  expect(screen.getByRole('textbox', { name: 'Reply' })).toBeDisabled();
  expect(screen.queryByRole('button', { name: 'Send reply' })).toBeNull();
  fireEvent.click(screen.getByRole('button', { name: 'Retry original request' }));
  await screen.findByText('uncertain reply');
  expect(posts).toHaveLength(2);
  expect(posts[1]).toEqual(posts[0]);
}, 10000);
});

describe('GatePanel.review.test', () => {
let review: GateReview;
const gate = { gate_id: 'gate-1', gate_kind: 'human_approval', status: 'awaiting_assignee_decision',
  resource_version: 3, assignee_role: 'PRODUCT_OWNER', payload: { rework_discard_available: true } };
beforeEach(async () => {
  authState.user = { roles: ['ADMIN'] };
  workbenchMock.Component = () => <div data-testid="workbench">Diff view</div>;
  await i18n.changeLanguage('en'); review = reviewFixture();
  vi.mocked(apiRequest).mockReset();
  vi.mocked(apiRequest).mockImplementation(async (path) => {
    if (path === '/runs/run-1') return { run_id: 'run-1', status: 'waiting_gate', current_gate: gate };
    if (path === '/runtime/gates/gate-1/review-comments') return [];
    if (path === '/runtime/gates/gate-1/review') return review;
    if (path === '/gates/gate-1/changes') return { git_changes: [], git_summary: {} };
    throw new Error(String(path));
  });
});
async function openActions() {
  fireEvent.click(await screen.findByRole('button', { name: i18n.t('gate.review.actions') }));
}
async function showParticipants() {
  fireEvent.click(await screen.findByRole('button', { name: i18n.t('gate.review.participants') }));
}
describe('GatePanel actor and phase permissions', () => {
  it.each(['ru', 'en'] as const)('shows reviewer rework reasons with profile names in the %s assignee drawer', async (language) => {
    await i18n.changeLanguage(language);
    review = activeReviewFixture({ phase: 'AWAITING_FINAL_ASSIGNEE_DECISION', permissions: { ...reviewFixture().permissions } });
    review.cycle!.status = 'RETURNED_TO_ASSIGNEE';
    const slot = review.slots[0]!;
    review.slots = [
      { ...slot, reviewer_user_id: 'qa', reviewer_username: 'qa-login', reviewer_display_name: 'Иван Петров',
        status: 'REWORK_REQUESTED', decision_comment: 'Add validation before saving.\nCover the empty value case.' },
      { ...slot, id: 'second-rework', reviewer_role: 'BA', reviewer_username: 'analyst-login', reviewer_display_name: '  ',
        status: 'REWORK_REQUESTED', decision_comment: 'Clarify the acceptance criteria.' },
      { ...slot, id: 'approved', reviewer_role: 'SA', status: 'APPROVED', decision_comment: 'Approval-only remark' },
      { ...slot, id: 'empty', reviewer_role: 'DEV', status: 'REWORK_REQUESTED', decision_comment: '  ' },
    ];
    render(<GatePanel runId="run-1" gateId="gate-1" />);
    await openActions();
    fireEvent.click(await screen.findByTestId('gate-rework-open'));
    const reasons = screen.getByRole('region', { name: language === 'ru' ? 'Причины доработки' : 'Reasons for rework' });
    expect(within(reasons).getByText('Иван Петров')).toBeVisible();
    expect(within(reasons).getByText('QA')).toBeVisible();
    expect(within(reasons).getByText(/Add validation before saving/)).toHaveTextContent('Cover the empty value case.');
    expect(within(reasons).queryByText('qa-login')).toBeNull();
    expect(within(reasons).getByText('analyst-login')).toBeVisible();
    expect(within(reasons).getByText('Clarify the acceptance criteria.')).toBeVisible();
    expect(within(reasons).queryByText('Approval-only remark')).toBeNull();
    expect(within(reasons).queryByText('DEV')).toBeNull();
    const firstChoice = within(reasons).getByRole('checkbox', { name: /Add validation before saving/ });
    const secondChoice = within(reasons).getByRole('checkbox', { name: /Clarify the acceptance criteria/ });
    expect(firstChoice).toBeChecked(); expect(secondChoice).toBeChecked();
    fireEvent.click(firstChoice);
    expect(screen.getByTestId('gate-rework-confirm')).toBeEnabled();
    fireEvent.click(secondChoice);
    expect(screen.getByTestId('gate-rework-confirm')).toBeDisabled();
    fireEvent.click(firstChoice);
    expect(screen.getByTestId('gate-rework-confirm')).toBeEnabled();
    const reads = vi.mocked(apiRequest).getMockImplementation()!;
    vi.mocked(apiRequest).mockImplementation(async (path, options) => {
      if (path.endsWith('/request-rework')) return { status: 'rework_requested' };
      return reads(path, options);
    });
    fireEvent.click(screen.getByTestId('gate-rework-confirm'));
    const command = await waitFor(() => {
      const call = vi.mocked(apiRequest).mock.calls
        .find(([path, options]) => path.endsWith('/request-rework') && options?.method === 'POST');
      expect(call).toBeDefined();
      return JSON.parse(String(call![1]!.body));
    });
    expect(command.instruction).toContain('Add validation before saving.');
    expect(command.instruction).not.toContain('Clarify the acceptance criteria.');
  });

  it('shows the saved approval route to an observer without claiming slots or sending commands', async () => {
    const reads = vi.mocked(apiRequest).getMockImplementation()!;
    review.permissions = { ...review.permissions, can_approve: false, can_rework: false, can_takeover: false };
    vi.mocked(apiRequest).mockImplementation(async (path, options) => {
      if (path === '/runs/run-1') return { run_id: 'run-1', status: 'waiting_gate',
        current_gate: { ...gate, payload: { ...gate.payload, reviewers: ['QA', 'SA'] } } };
      return reads(path, options);
    });
    render(<GatePanel runId="run-1" gateId="gate-1" />);
    await showParticipants();
    expect(await screen.findByRole('img', { name: 'PRODUCT_OWNER: Pending' })).toBeInTheDocument();
    expect(await screen.findByRole('img', { name: 'QA: Pending' })).toBeInTheDocument();
    expect(screen.getByRole('img', { name: 'SA: Pending' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Approve' })).toBeNull();
    expect(vi.mocked(apiRequest).mock.calls.filter(([, options]) => options?.method === 'POST')).toHaveLength(0);
    expect(review.slots).toEqual([]);
  });
  const copy = {
    ru: {
      startApprove: 'Ревью', startRework: 'Ревью',
      approve: 'Одобрить результат', rework: 'Отправить на доработку',
      withReview: 'С ревью', withoutReview: 'Без ревью', ok: 'ОК',
      hint: 'Ревьюеры проверят ваше решение. При расхождении окончательное решение останется за вами',
    },
    en: {
      startApprove: 'Send for review', startRework: 'Send for review',
      approve: 'Approve', rework: 'Rework',
      withReview: 'With review', withoutReview: 'Without review', ok: 'OK',
      hint: 'Reviewers will check your decision. If they disagree, the final decision remains yours.',
    },
  };
  describe.each(['ru', 'en'] as const)('%s decision wording', (language) => {
    it('approve offers review and direct variants behind one Ok following the review choice', async () => {
      await i18n.changeLanguage(language);
      review.permissions.can_start_review = true;
      render(<GatePanel runId="run-1" gateId="gate-1" />);
      await openActions();
      const text = copy[language];
      await userEvent.hover(await screen.findByText(text.approve));
      expect(await screen.findByTestId('gate-approve-review-open')).toHaveTextContent(text.withReview);
      expect(await screen.findByTestId('gate-approve-open')).toHaveTextContent(text.withoutReview);
      fireEvent.click(await screen.findByTestId('gate-approve-review-open'));
      expect(screen.getByTestId('gate-approve-confirm')).toHaveTextContent(text.ok);
      expect(screen.queryByRole('button', { name: text.startApprove })).toBeNull();
      expect(screen.getByText(text.hint)).toBeInTheDocument();
    });
    it('approve direct variant confirms with Ok and no review hint', async () => {
      await i18n.changeLanguage(language);
      review.permissions.can_start_review = true;
      render(<GatePanel runId="run-1" gateId="gate-1" />);
      await openActions();
      const text = copy[language];
      await userEvent.hover(await screen.findByText(text.approve));
      fireEvent.click(await screen.findByTestId('gate-approve-open'));
      expect(screen.getByTestId('gate-approve-confirm')).toHaveTextContent(text.ok);
      expect(screen.queryByText(text.hint)).toBeNull();
    });
    it.each(['review', 'direct'] as const)('rework %s choice has one Ok and requires an instruction', async (kind) => {
      await i18n.changeLanguage(language);
      review.permissions.can_start_review = true;
      render(<GatePanel runId="run-1" gateId="gate-1" />);
      await openActions();
      const text = copy[language];
      await userEvent.hover(await screen.findByText(text.rework));
      expect(await screen.findByTestId('gate-rework-review-open')).toHaveTextContent(text.withReview);
      expect(await screen.findByTestId('gate-rework-open')).toHaveTextContent(text.withoutReview);
      fireEvent.click(await screen.findByTestId(kind === 'review' ? 'gate-rework-review-open' : 'gate-rework-open'));
      const confirm = screen.getByTestId('gate-rework-confirm');
      expect(confirm).toHaveTextContent(text.ok);
      expect(screen.getAllByRole('button', { name: text.ok })).toHaveLength(1);
      expect(screen.queryByRole('button', { name: text.startRework })).toBeNull();
      expect(screen.queryByRole('button', { name: text.rework })).toBeNull();
      expect(confirm).toBeDisabled();
      fireEvent.change(screen.getByTestId('gate-rework-instruction'), { target: { value: 'fix validation' } });
      expect(confirm).toBeEnabled();
      if (kind === 'review') expect(screen.getByText(text.hint)).toBeInTheDocument();
      else expect(screen.queryByText(text.hint)).toBeNull();
    });
    describe.each(['without reviewers', 'after review'] as const)('%s', (phase) => {
      it.each(['approve', 'rework'] as const)('uses ordinary %s confirmation without review hint', async (panel) => {
        await i18n.changeLanguage(language);
        if (phase === 'after review') {
          review = activeReviewFixture({ phase: 'AWAITING_FINAL_ASSIGNEE_DECISION' });
          review.cycle!.status = 'RETURNED_TO_ASSIGNEE';
          review.permissions = { ...reviewFixture().permissions };
        }
        render(<GatePanel runId="run-1" gateId="gate-1" />);
        await openActions();
        fireEvent.click(await screen.findByTestId(`gate-${panel}-open`));
        const text = copy[language];
        expect(screen.getByTestId(`gate-${panel}-confirm`)).toHaveTextContent(text.ok);
        expect(screen.getByTestId(`gate-${panel}-confirm`)).not.toHaveTextContent(/без ревью|without review/);
        expect(screen.queryByText(text.hint)).toBeNull();
        expect(screen.queryByRole('button', { name: panel === 'approve' ? text.startApprove : text.startRework })).toBeNull();
      });
    });
  });
  it.each([
    ['approve', 'review', '/runtime/gates/gate-1/start-review'],
    ['approve', 'direct', '/gates/gate-1/approve'],
    ['rework', 'review', '/runtime/gates/gate-1/start-review'],
    ['rework', 'direct', '/gates/gate-1/request-rework'],
  ] as const)('%s %s choice sends the corresponding command', async (panel, kind, endpoint) => {
    await i18n.changeLanguage('en');
    review.permissions.can_start_review = true;
    const reads = vi.mocked(apiRequest).getMockImplementation()!;
    vi.mocked(apiRequest).mockImplementation(async (path, options) => {
      if (options?.method === 'POST') return { status: panel === 'approve' ? 'approved' : 'rework_requested' };
      return reads(path, options);
    });
    const onDraftSubmitted = vi.fn();
    render(<GatePanel runId="run-1" gateId="gate-1" onDraftSubmitted={onDraftSubmitted} />);
    await openActions();
    if (panel === 'approve') {
      await userEvent.hover(await screen.findByText(i18n.t('gate.review.actionApprove')));
      fireEvent.click(await screen.findByTestId(kind === 'review' ? 'gate-approve-review-open' : 'gate-approve-open'));
      fireEvent.change(screen.getByTestId('gate-approve-comment'), { target: { value: 'decision note' } });
      fireEvent.click(screen.getByTestId('gate-approve-confirm'));
    } else {
      await userEvent.hover(await screen.findByText(i18n.t('gate.review.actionRework')));
      fireEvent.click(await screen.findByTestId(kind === 'review' ? 'gate-rework-review-open' : 'gate-rework-open'));
      fireEvent.change(screen.getByTestId('gate-rework-instruction'), { target: { value: 'fix validation' } });
      fireEvent.click(screen.getByTestId('gate-rework-confirm'));
    }
    await waitFor(() => expect(vi.mocked(apiRequest).mock.calls.filter(([, options]) => options?.method === 'POST')).toHaveLength(1));
    const [path, options] = vi.mocked(apiRequest).mock.calls.find(([, options]) => options?.method === 'POST')!;
    expect(path).toBe(endpoint);
    expect(onDraftSubmitted).toHaveBeenCalledWith('gate-1', panel === 'approve'
      ? { 'approve:comment': 'decision note' } : { 'rework:instruction': 'fix validation' }, undefined);
    const body = JSON.parse(String(options?.body));
    expect(body.expected_gate_version).toBe(3);
    if (kind === 'review') expect(body.initial_verdict).toBe(panel === 'approve' ? 'APPROVE' : 'REWORK');
    if (panel === 'approve') expect(body.comment).toBe('decision note');
    else expect(kind === 'review' ? body.rework : body).toMatchObject({ instruction: 'fix validation', keep_changes: true });
  });
  it.each(['Approve', 'Rework'])('initial gate without reviewers keeps direct %s but offers no review action', async (action) => {
    // The current review read model exposes availability through permissions, not a YAML reviewer list.
    review = reviewFixture({ slots: [], cycle: null });
    review.permissions.can_start_review = false;
    render(<GatePanel runId="run-1" gateId="gate-1" />);
    await openActions();
    fireEvent.click(await screen.findByRole('menuitem', { name: action }));
    expect(screen.queryByRole('button', { name: /send for review/i })).toBeNull();
    expect(screen.getByTestId(action === 'Approve' ? 'gate-approve-confirm' : 'gate-rework-confirm')).toBeInTheDocument();
  });
  it('final assignee keeps direct commands and takeover but cannot start a second cycle', async () => {
    review = activeReviewFixture({ phase: 'AWAITING_FINAL_ASSIGNEE_DECISION' });
    review.cycle!.status = 'RETURNED_TO_ASSIGNEE';
    review.permissions = { ...reviewFixture().permissions, can_start_review: false };
    render(<GatePanel runId="run-1" gateId="gate-1" />);
    await openActions();
    fireEvent.click(await screen.findByRole('menuitem', { name: 'Approve' }));
    expect(screen.queryByRole('button', { name: /send for review/i })).toBeNull();
    expect(screen.getByRole('dialog')).toBeInTheDocument();
  });
  it('reviewer uses server own-slot predicates and reads diff without direct assignee actions', async () => {
    review = activeReviewFixture();
    render(<GatePanel runId="run-1" gateId="gate-1" />);
    await showParticipants();
    expect(await screen.findByRole('img', { name: 'QA: Pending' })).toBeInTheDocument();
    expect(screen.queryByRole('textbox', { name: 'Decision comment' })).toBeNull();
    await openActions();
    fireEvent.click(await screen.findByRole('menuitem', { name: 'Approve' }));
    expect(screen.getByRole('textbox', { name: 'Decision comment' })).toBeInTheDocument();
    expect(screen.queryByTestId('gate-approve-open')).toBeNull();
    expect(screen.queryByRole('button', { name: 'Human Takeover' })).toBeNull();
    expect(screen.getByTestId('workbench')).toBeInTheDocument();
  });
  it.each(['decision', 'takeover'])('acknowledges the exact %s comment after SSE closes the Gate', async kind => {
    review = kind === 'decision' ? activeReviewFixture() : reviewFixture({ phase: 'TAKEOVER_IN_PROGRESS' });
    const reads = vi.mocked(apiRequest).getMockImplementation()!;
    let finish!: (value: unknown) => void;
    const pending = new Promise(resolve => { finish = resolve; });
    vi.mocked(apiRequest).mockImplementation(async (path, options) => {
      if (kind === 'takeover' && path === '/runs/run-1') return { run_id: 'run-1', status: 'human_takeover',
        current_gate: { ...gate, status: 'takeover_in_progress', payload: { takeover_mode: 'local' } } };
      return options?.method === 'POST' ? pending : reads(path, options);
    });
    const onDraftChange = vi.fn();
    const onDraftSubmitted = vi.fn();
    const { unmount } = render(<GatePanel runId="run-1" gateId="gate-1"
      onDraftChange={onDraftChange} onDraftSubmitted={onDraftSubmitted} />);
    await openActions();
    if (kind === 'decision') {
      fireEvent.click(await screen.findByRole('menuitem', { name: 'Approve' }));
    } else {
      await userEvent.hover(await screen.findByText('End Takeover'));
      fireEvent.click(await screen.findByText('End and approve'));
    }
    fireEvent.change(await screen.findByRole('textbox', { name: /comment/i }), { target: { value: 'my note' } });
    fireEvent.click(kind === 'decision' ? screen.getByRole('button', { name: 'Confirm decision' })
      : screen.getByTestId('gate-takeover-confirm'));
    expect(vi.mocked(apiRequest).mock.calls.filter(([, options]) => options?.method === 'POST')).toHaveLength(1);
    expect(onDraftChange).toHaveBeenLastCalledWith('gate-1', { [kind + ':comment']: 'my note' });
    unmount();
    await act(async () => finish(kind === 'takeover' ? { status: 'approved' }
      : { ...review, phase: 'APPROVED', cycle: { ...review.cycle, status: 'COMPLETED_UNANIMOUS' } }));
    expect(onDraftSubmitted).toHaveBeenCalledWith('gate-1', { [kind + ':comment']: 'my note' }, undefined);
  });

  it('operator observation does not grant reviewer actions', async () => {
    review = activeReviewFixture();
    review.permissions.can_review_decide = false;
    review.permissions.reviewer_role = null;
    render(<GatePanel runId="run-1" gateId="gate-1" />);
    await showParticipants();
    await screen.findByRole('img', { name: 'QA: Pending' });
    expect(screen.queryByRole('button', { name: 'Approve' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Rework' })).toBeNull();
  });
  it('closed selected history stays visible when another gate is current and workspace is unavailable', async () => {
    review = activeReviewFixture({ phase: 'APPROVED' });
    review.permissions = { ...review.permissions, can_review_decide: false, can_comment: false };
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      if (path === '/runs/run-1') return { run_id: 'run-1', status: 'completed', current_gate: { gate_id: 'next' } };
      if (path === '/runs/run-1/gates') return [{ ...gate, status: 'approved' }];
      if (path === '/runtime/gates/gate-1/review-comments') return [];
      if (path === '/runtime/gates/gate-1/review') return review;
      throw new Error('workspace absent');
    });
    const onResolved = vi.fn();
    render(<GatePanel runId="run-1" gateId="gate-1" onResolved={onResolved} />);
    expect(screen.queryByTestId('workbench')).toBeNull();
    await showParticipants();
    expect(await screen.findByRole('heading', { name: 'Participants' })).toBeInTheDocument();
    expect(screen.getByRole('img', { name: 'QA: Pending' })).toBeInTheDocument();
    expect(onResolved).not.toHaveBeenCalled();
    expect(screen.queryByTestId('workbench')).toBeNull();
    expect(vi.mocked(apiRequest).mock.calls.some(([p]) => p.endsWith('/changes'))).toBe(false);
    fireEvent.click(screen.getByRole('button', { name: 'Back to gate' }));
    expect(screen.getByTestId('workbench')).toBeInTheDocument();
  });
  it('409 keeps approval draft and blocks fresh verdict until explicit refresh and deliberate submit', async () => {
    let rejected = false;
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      if (path === '/runs/run-1') return { run_id: 'run-1', status: 'waiting_gate', current_gate: gate };
      if (path === '/runtime/gates/gate-1/review-comments') return [];
      if (path === '/runtime/gates/gate-1/review') return review;
      if (path === '/gates/gate-1/changes') return {};
      if (path === '/gates/gate-1/approve') {
        if (!rejected) { rejected = true; review = { ...review, gate_version: 9 }; throw Object.assign(new Error('stale version'), { status: 409 }); }
        review = { ...review, phase: 'APPROVED' }; return { status: 'approved' };
      }
      throw new Error(path);
    });
    const onResolved = vi.fn();
    const onDraftChange = vi.fn();
    render(<GatePanel runId="run-1" gateId="gate-1" onResolved={onResolved} onDraftChange={onDraftChange} />);
    await openActions();
    fireEvent.click(await screen.findByRole('menuitem', { name: 'Approve' }));
    fireEvent.change(screen.getByTestId('gate-approve-comment'), { target: { value: 'keep this draft' } });
    fireEvent.click(screen.getByTestId('gate-approve-confirm'));
    await screen.findByText(/Review changed/);
    expect(screen.getByTestId('gate-approve-comment')).toHaveValue('keep this draft');
    expect(onDraftChange).toHaveBeenLastCalledWith('gate-1', { 'approve:comment': 'keep this draft' });
    expect(screen.getByTestId('gate-approve-confirm')).toBeDisabled();
    expect(onResolved).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole('button', { name: 'Reload current state' }));
    await waitFor(() => expect(screen.getByTestId('gate-approve-confirm')).toBeEnabled());
    fireEvent.click(screen.getByTestId('gate-approve-confirm'));
    await waitFor(() => expect(onResolved).toHaveBeenCalledTimes(1));
    await waitFor(() => expect(onDraftChange).toHaveBeenLastCalledWith('gate-1', {}));
    const posts = vi.mocked(apiRequest).mock.calls.filter(([,o]) => o?.method === 'POST');
    expect(posts).toHaveLength(2);
    expect(posts[0]?.[1]?.headers).not.toEqual(posts[1]?.[1]?.headers);
    expect(JSON.parse(String(posts[1]?.[1]?.body))).toMatchObject({ comment: 'keep this draft', expected_gate_version: 9 });
  });
});
});

describe('GateActionRail.test', () => {
const base = {
  summary: { files_changed: 2, added_lines: 3, removed_lines: 1, status_label: 'Ready' },
  viewedCount: 1, totalFiles: 2,
  isGateWaitingForAnotherRole: false, isApproval: true, isInput: false, canUseRework: true,
  canApprove: true, canRework: true, canStartReview: false, actionsDisabled: false,
  onStartReviewApprove: vi.fn(), onStartReviewRework: vi.fn(),
  isTakeoverInProgress: false, canStartTakeover: true, canContinueTakeover: false,
  showPullDiff: false,
  submitting: null, loading: false,
  onPullDiff: vi.fn(), onApproveOpen: vi.fn(), onReworkOpen: vi.fn(),
  onSubmitInput: vi.fn(), onTakeoverStart: vi.fn(), onTakeoverEnd: vi.fn(),
  activeActionPanel: null, onActionPanelClose: vi.fn(),
  approveComment: '', onApproveCommentChange: vi.fn(), onApprove: vi.fn(),
  reworkComment: '', onReworkCommentChange: vi.fn(), reworkInstruction: '', onReworkInstructionChange: vi.fn(),
  reworkRequests: [], onRemoveReworkRequest: vi.fn(), canSubmitRework: false, onRequestRework: vi.fn(),
  keepChanges: true, onKeepChangesToggle: vi.fn(), reworkMode: 'keep' as const,
  reworkDiscardBlocked: false, reworkDiscardBlockedReason: '',
  showSessionPolicySelector: false, reworkSessionPolicy: 'new_session', onSessionPolicyChange: vi.fn(),
  effectiveSessionPolicy: 'resume_previous_session', isSharedRunSessionMode: true,
  getContainer: document.body as unknown as false | HTMLElement,
};

describe('GateActionRail', () => {
  it('approval rework has one editable instruction field without a second decision comment', () => {
    render(<GateActionRail {...base} activeActionPanel="rework" reworkInstruction="Fix access checks" />);
    expect(screen.getAllByRole('textbox')).toHaveLength(1);
    expect(screen.getByRole('textbox', { name: 'Additional instruction' })).toHaveValue('Fix access checks');
    expect(screen.queryByText('Comment', { exact: true })).toBeNull();
  });
  it('opens approval actions from one menu and places participants before the trigger', async () => {
    render(<GateActionRail {...base} participants={<span>QA: Pending</span>} />);
    expect(screen.queryByRole('button', { name: 'Approve' })).toBeNull();
    const people = screen.getByRole('button', { name: 'Participants' });
    const actions = screen.getByRole('button', { name: 'Actions' });
    expect(people.compareDocumentPosition(actions) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    fireEvent.click(people);
    expect(await screen.findByText('QA: Pending')).toBeInTheDocument();
    fireEvent.click(actions);
    fireEvent.click(await screen.findByRole('menuitem', { name: 'Approve' }));
    expect(base.onApproveOpen).toHaveBeenCalled();
  });

  it('offers reviewer decisions through Actions without assignee permissions', async () => {
    const onReviewApproveOpen = vi.fn();
    render(<GateActionRail {...base} canApprove={false} canRework={false} canStartTakeover={false}
      isGateWaitingForAnotherRole canReviewDecide onReviewApproveOpen={onReviewApproveOpen} />);
    fireEvent.click(screen.getByRole('button', { name: 'Actions' }));
    fireEvent.click(await screen.findByRole('menuitem', { name: 'Approve' }));
    expect(onReviewApproveOpen).toHaveBeenCalledOnce();
    expect(screen.queryByRole('menuitem', { name: 'Human Takeover' })).toBeNull();
  });

  it('offers input submission and rework through the common Actions menu', async () => {
    const onSubmitInput = vi.fn();
    const onReworkOpen = vi.fn();
    render(<GateActionRail {...base} isApproval={false} isInput canSubmitInput canStartTakeover={false}
      onSubmitInput={onSubmitInput} onReworkOpen={onReworkOpen} />);
    expect(screen.queryByRole('button', { name: 'Submit input' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Rework' })).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'Actions' }));
    expect(screen.queryByRole('menuitem', { name: 'Approve' })).toBeNull();
    fireEvent.click(await screen.findByRole('menuitem', { name: 'Submit input' }));
    expect(onSubmitInput).toHaveBeenCalledOnce();
    fireEvent.click(screen.getByRole('button', { name: 'Actions' }));
    fireEvent.click(await screen.findByRole('menuitem', { name: 'Rework' }));
    expect(onReworkOpen).toHaveBeenCalledOnce();
  });

  it('input actions require explicit server submit permission', async () => {
    render(<GateActionRail {...base} isApproval={false} isInput canSubmitInput={false} />);
    fireEvent.click(screen.getByRole('button', { name: 'Actions' }));
    await screen.findByRole('menuitem', { name: 'Rework' });
    expect(screen.queryByRole('menuitem', { name: 'Submit input' })).toBeNull();
    expect(screen.queryByRole('menuitem', { name: 'Revert file changes' })).toBeNull();
  });

  it('offers receipt recovery while a new input submission is disabled', async () => {
    const onSubmitInput = vi.fn();
    render(<GateActionRail {...base} isApproval={false} isInput canSubmitInput={false}
      isGateWaitingForAnotherRole canRetryInput onSubmitInput={onSubmitInput} />);
    fireEvent.click(screen.getByRole('button', { name: 'Actions' }));
    expect(screen.queryByRole('menuitem', { name: 'Submit input' })).toBeNull();
    fireEvent.click(await screen.findByRole('menuitem', { name: 'Retry original request' }));
    expect(onSubmitInput).toHaveBeenCalledOnce();
  });

  it('waiting-for-another-role скрывает кнопки действий', () => {
    render(<GateActionRail {...base} isGateWaitingForAnotherRole />);
    expect(screen.queryByRole('button', { name: 'Actions' })).toBeNull();
  });

  it('Browser Editor takeover offers Refresh in Actions', async () => {
    const onPullDiff = vi.fn();
    render(<GateActionRail {...base} isTakeoverInProgress showPullDiff={false} onPullDiff={onPullDiff} />);
    expect(screen.queryByRole('button', { name: /Refresh/ })).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'Actions' }));
    fireEvent.click(await screen.findByRole('menuitem', { name: /Refresh/ }));
    expect(onPullDiff).toHaveBeenCalledOnce();
  });

  it('offers Refresh in Actions for a non-approval gate during takeover', async () => {
    const onPullDiff = vi.fn();
    render(<GateActionRail {...base} isApproval={false} isTakeoverInProgress
      canStartTakeover={false} canContinueTakeover onPullDiff={onPullDiff} />);
    fireEvent.click(screen.getByRole('button', { name: 'Actions' }));
    fireEvent.click(await screen.findByRole('menuitem', { name: /Refresh/ }));
    expect(onPullDiff).toHaveBeenCalledOnce();
  });

  it('External IDE takeover offers Pull Diff in Actions', async () => {
    render(<GateActionRail {...base} isTakeoverInProgress showPullDiff />);
    expect(screen.queryByRole('button', { name: /Pull Diff/i })).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'Actions' }));
    expect(await screen.findByRole('menuitem', { name: /Pull Diff/i })).toBeInTheDocument();
  });

  it.each([
    ['End and approve', 'approve_and_continue'],
    ['End without approval', 'return_to_gate'],
  ] as const)('End Takeover: %s передаёт явный completion mode %s', async (label, completionMode) => {
    const onTakeoverEnd = vi.fn();
    render(
      <GateActionRail
        {...base}
        canStartTakeover={false}
        canContinueTakeover
        onTakeoverEnd={onTakeoverEnd}
      />,
    );

    fireEvent.click(screen.getByRole('button', { name: 'Actions' }));
    await userEvent.hover(await screen.findByText('End Takeover'));
    fireEvent.click(await screen.findByText(label));

    expect(onTakeoverEnd).toHaveBeenCalledWith(completionMode);
  });

  it('approve-Drawer открыт → кнопка Ok внутри зовёт onApprove', () => {
    const onApprove = vi.fn();
    render(<GateActionRail {...base} activeActionPanel="approve" onApprove={onApprove} />);
    // в Drawer footer — единственная кнопка Ok (direct-вариант по умолчанию)
    fireEvent.click(screen.getByTestId('gate-approve-confirm'));
    expect(onApprove).toHaveBeenCalled();
  });

  it('Ok в approve-Drawer повторяет выбор из подменю «Одобрить»', async () => {
    const onStartReviewApprove = vi.fn();
    const onApprove = vi.fn();
    render(<GateActionRail {...base} canStartReview activeActionPanel="approve"
      onStartReviewApprove={onStartReviewApprove} onApprove={onApprove} />);
    fireEvent.click(screen.getByRole('button', { name: 'Actions' }));
    await userEvent.hover(await screen.findByText('Approve'));
    fireEvent.click(await screen.findByTestId('gate-approve-review-open'));
    expect(screen.getByText('Reviewers will check your decision. If they disagree, the final decision remains yours.')).toBeInTheDocument();
    fireEvent.click(screen.getByTestId('gate-approve-confirm'));
    expect(onStartReviewApprove).toHaveBeenCalled();
    expect(onApprove).not.toHaveBeenCalled();
  });
});
});

describe('GateReviewComments.test', () => {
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
  it('shows the visual element and its text with a plain comment field', () => {
    const setBody = vi.fn();
    const controller = { draft: { context: {
      contextType: 'VISUAL', sourceKey: 'gate:gate-1', revision: selectionContext, elementTag: 'div',
      visualContext: { element_id: 'summary.card', point: { x: .5, y: .5 },
        viewport: { width: 1440, height: 900 }, file_sha256: 'a'.repeat(64), quote: 'Order summary' },
    }, body: '' }, canCreate: true, setBody, close: vi.fn(), save: vi.fn() } as unknown as UseGateReviewCommentsResult;
    render(<GateReviewCommentModal comments={controller} />);

    const modal = within(screen.getByRole('dialog'));
    expect(modal.getByText('Element')).toBeInTheDocument();
    expect(modal.getByText('<div>')).toBeInTheDocument();
    expect(modal.getByText('summary.card')).toBeInTheDocument();
    expect(modal.getByText('Order summary')).toBeInTheDocument();
    expect(modal.queryByText(/backend.*src\/a.ts/)).not.toBeInTheDocument();
    expect(modal.queryByRole('combobox')).not.toBeInTheDocument();
    fireEvent.change(modal.getByRole('textbox', { name: 'Review comment' }), { target: { value: 'Adjust the summary' } });
    expect(setBody).toHaveBeenCalledWith('Adjust the summary');
  });
  it('previews valid spacing and submits the selected property from the floating editor', () => {
    const controller = { canCreate: true, setPreview: vi.fn(), save: vi.fn() } as unknown as UseGateReviewCommentsResult;
    const target = { contextType: 'VISUAL' as const, sourceKey: 'gate:g1', revision: selectionContext, elementTag: 'div',
      visualContext: { element_id: 'summary.card', point: { x: .5, y: .5 },
        viewport: { width: 1440, height: 900 }, file_sha256: 'a'.repeat(64), quote: 'Order summary' } };
    render(<GateVisualEditor comments={controller} target={target} />);
    const modal = within(screen.getByRole('group', { name: 'Action' }).parentElement!.parentElement!);
    fireEvent.click(screen.getByRole('button', { name: 'Padding' }));
    const control = modal.getByRole('textbox', { name: 'New value' });
    fireEvent.click(modal.getByRole('button', { name: '16' }));
    expect(control).toHaveValue('16px');
    fireEvent.click(modal.getByRole('button', { name: 'Reset value' }));
    expect(control).toHaveValue('');
    expect(controller.setPreview).toHaveBeenLastCalledWith(undefined);
    fireEvent.change(control, { target: { value: '12em' } });
    expect(modal.getByRole('button', { name: 'Suggest change' })).toBeDisabled();
    fireEvent.change(control, { target: { value: '12' } });
    fireEvent.click(screen.getByRole('button', { name: 'Text color' }));
    fireEvent.click(screen.getByRole('button', { name: '#2563eb' }));
    fireEvent.click(screen.getByRole('button', { name: 'Background color' }));
    fireEvent.click(screen.getByRole('button', { name: '#ffffff' }));
    fireEvent.click(screen.getByRole('button', { name: 'Padding' }));
    expect(modal.getByRole('textbox', { name: 'New value' })).toHaveValue('12');
    fireEvent.click(modal.getByRole('button', { name: 'Suggest change (3)' }));
    const proposal = { type: 'batch', changes: [
      { type: 'set_style_value', property: 'padding', old: null, new: '12px' },
      { type: 'set_style_value', property: 'color', old: null, new: '#2563eb' },
      { type: 'set_style_value', property: 'background-color', old: null, new: '#ffffff' },
    ] };
    expect(controller.setPreview).toHaveBeenLastCalledWith(proposal);
    expect(controller.save).toHaveBeenCalledTimes(1);
    expect(controller.save).toHaveBeenCalledWith(proposal);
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
});

describe('GateReviewPanel.test', () => {
function hook(state: GateReview): UseGateReviewResult {
  return { state, permissions: state.permissions, error: null, conflict: false, reworkConflict: false, canRetry: false,
    loading: false, submitting: null, canSend: true, refresh: vi.fn(), handleConflict: vi.fn(),
    approve: vi.fn(), rework: vi.fn(), start: vi.fn(), decide: vi.fn(), retry: vi.fn() };
}
beforeEach(async () => { await i18n.changeLanguage('en'); });
describe('GateReviewPanel', () => {
  it.each([
    ['en', 'Participants', 'Anyone on the list can approve'],
    ['ru', 'Участники', 'Может согласовать любой из списка'],
  ])('shows the one-decision subtitle for initial assignees in %s', async (language, heading, subtitle) => {
    await i18n.changeLanguage(language);
    render(<GateReviewParticipants state={reviewFixture()} reviewerRoles={[]} loading={false} />);
    expect(screen.getByRole('heading', { name: heading }).parentElement).toHaveTextContent(subtitle);
  });

  it.each([
    ['en', 'Participants', 'The assignee decides first', 'DEV · assignee', 'QA · reviewer', 'SA · reviewer'],
    ['ru', 'Участники', 'Сначала решает ответственный', 'DEV · ответственный', 'QA · ревьюер', 'SA · ревьюер'],
  ])('labels the assignee and planned reviewers in %s', async (language, heading, subtitle, assignee, qa, sa) => {
    await i18n.changeLanguage(language);
    const state = reviewFixture({ assignee_role: 'DEV' });
    render(<GateReviewParticipants state={state} reviewerRoles={['QA', 'SA']} loading={false} />);
    expect(screen.getByRole('heading', { name: heading }).parentElement).toHaveTextContent(subtitle);
    expect(screen.getByText(assignee)).toBeInTheDocument();
    expect(screen.getByText(qa)).toBeInTheDocument();
    expect(screen.getByText(sa)).toBeInTheDocument();
  });

  it.each([
    ['en', 'Participants', 'One decision from each reviewer role'],
    ['ru', 'Участники', 'По одному решению от каждой роли ревьюера'],
  ])('shows the per-role subtitle during review in %s', async (language, heading, subtitle) => {
    await i18n.changeLanguage(language);
    render(<GateReviewParticipants state={activeReviewFixture()} reviewerRoles={['QA']} loading={false} />);
    expect(screen.getByRole('heading', { name: heading }).parentElement).toHaveTextContent(subtitle);
  });

  it.each([
    ['en', 'Participants', 'The assignee decides'],
    ['ru', 'Участники', 'Решает ответственный'],
  ])('shows the assignee subtitle after disagreement in %s', async (language, heading, subtitle) => {
    await i18n.changeLanguage(language);
    const state = activeReviewFixture({ phase: 'AWAITING_FINAL_ASSIGNEE_DECISION' });
    state.cycle!.status = 'RETURNED_TO_ASSIGNEE';
    render(<GateReviewParticipants state={state} reviewerRoles={['QA']} loading={false} />);
    expect(screen.getByRole('heading', { name: heading }).parentElement).toHaveTextContent(subtitle);
  });

  it('does not show a decision subtitle after the gate closes', () => {
    const state = activeReviewFixture({ phase: 'APPROVED' });
    render(<GateReviewParticipants state={state} reviewerRoles={['QA']} loading={false} />);
    expect(screen.getByRole('heading', { name: 'Participants' }).parentElement?.querySelector('p')).toBeNull();
  });

  it('shows candidates from every default assignee role', () => {
    const state = reviewFixture({ assignee_role: 'TEAM_MEMBER' });
    Object.assign(state, {
      assignee_roles: ['TEAM_MEMBER', 'DEV', 'QA', 'SA'],
      role_candidates: [
        { user_id: 'dev', role: 'DEV', username: 'dev-login', display_name: 'Developer' },
        { user_id: 'qa', role: 'QA', username: 'qa-login', display_name: 'Tester' },
      ],
    });
    render(<GateReviewPanel display="participants" review={hook(state)}
      decisionComment="" onDecisionCommentChange={vi.fn()} />);
    expect(screen.getByText('Developer')).toBeInTheDocument();
    expect(screen.getByText('Tester')).toBeInTheDocument();
    expect(screen.getByText('DEV · assignee')).toBeInTheDocument();
    expect(screen.getByText('QA · assignee')).toBeInTheDocument();
  });
  it('shows profile display names for project-team candidates before a review starts', () => {
    const state = reviewFixture();
    Object.assign(state, { role_candidates: [
      { user_id: 'po', role: 'PRODUCT_OWNER', username: 'po-login', display_name: 'Иван Петров' },
      { user_id: 'qa', role: 'QA', username: 'qa-login', display_name: 'Анна Смирнова' },
    ] });
    render(<GateReviewPanel display="participants" review={hook(state)} reviewerRoles={['QA']}
      decisionComment="" onDecisionCommentChange={vi.fn()} />);
    const names = screen.getAllByRole('listitem').map((row) => row.querySelector('strong')?.textContent);
    expect(names).toEqual(['Иван Петров', 'Анна Смирнова']);
    expect(screen.queryByText('po-login')).toBeNull();
    expect(screen.queryByText('qa-login')).toBeNull();
  });
  it('replaces candidate names with the actual slot owner when the role is claimed', () => {
    const state = activeReviewFixture();
    Object.assign(state, { role_candidates: [
      { user_id: 'other-qa', role: 'QA', username: 'other', display_name: 'Другой ревьюер' },
      { user_id: 'owner-qa', role: 'QA', username: 'owner', display_name: 'Анна Смирнова' },
    ] });
    const props = { display: 'participants' as const, decisionComment: '', onDecisionCommentChange: vi.fn() };
    const { rerender } = render(<GateReviewPanel {...props} review={hook(state)} />);
    expect(screen.getByText('Другой ревьюер')).toBeInTheDocument();
    state.slots[0] = { ...state.slots[0]!, reviewer_user_id: 'owner-qa', reviewer_username: 'owner', reviewer_display_name: 'Анна Смирнова', status: 'APPROVED' };
    rerender(<GateReviewPanel {...props} review={hook({ ...state })} />);
    expect(screen.queryByText('Другой ревьюер')).toBeNull();
    expect(screen.getByText('Анна Смирнова')).toBeInTheDocument();
  });
  it('attributes a direct closed decision to its actual user rather than every assignee candidate', () => {
    const state = reviewFixture({ phase: 'APPROVED', final_decision: {
      verdict: 'APPROVE', actor_type: 'HUMAN', actor_id: 'po-login', decided_at: '2026-10-08T10:05:00Z', payload: {},
    } });
    Object.assign(state.final_decision!, { actor_display_name: 'Иван Петров' });
    Object.assign(state, { role_candidates: [
      { user_id: 'other-po', role: 'PRODUCT_OWNER', username: 'other', display_name: 'Другой пользователь' },
    ] });
    render(<GateReviewPanel display="participants" review={hook(state)} decisionComment="" onDecisionCommentChange={vi.fn()} />);
    const people = screen.getAllByRole('listitem');
    expect(people).toHaveLength(1);
    expect(within(people[0]!).getByText('Иван Петров')).toBeInTheDocument();
    expect(within(people[0]!).getByRole('img', { name: 'PRODUCT_OWNER: Approved · Иван Петров' })).toBeInTheDocument();
    expect(screen.queryByText('Другой пользователь')).toBeNull();
  });
  it('participant popup lists names and roles with status descriptions on hover and keyboard focus', async () => {
    const user = userEvent.setup();
    const state = activeReviewFixture();
    Object.assign(state.cycle!, { initiated_by_display_name: 'Иван Петров' });
    Object.assign(state.slots[0]!, { reviewer_display_name: 'Анна Смирнова', status: 'REWORK_REQUESTED' });
    render(<GateReviewPanel display="participants" review={hook(state)} decisionComment="" onDecisionCommentChange={vi.fn()} />);
    expect(screen.getByRole('heading', { name: 'Participants' })).toBeInTheDocument();
    const people = within(screen.getByRole('list', { name: 'Participants' })).getAllByRole('listitem');
    expect(people).toHaveLength(2);
    expect(within(people[0]!).getByText('Иван Петров')).toBeInTheDocument();
    expect(within(people[0]!).getByText('PRODUCT_OWNER · assignee')).toBeInTheDocument();
    const approved = within(people[0]!).getByRole('img', { name: 'PRODUCT_OWNER: Initial verdict: Approve · Иван Петров' });
    expect(approved).toBeInTheDocument();
    expect(within(people[0]!).queryByText('Approved')).toBeNull();
    expect(within(people[1]!).getByText('Анна Смирнова')).toBeInTheDocument();
    expect(within(people[1]!).getByText('QA · reviewer')).toBeInTheDocument();
    const rework = within(people[1]!).getByRole('img', { name: 'QA: Rework requested · Анна Смирнова' });
    expect(within(people[1]!).queryByText('Rework requested')).toBeNull();
    await user.hover(rework);
    expect(await screen.findByRole('tooltip')).toHaveTextContent('Rework requested');
    await user.unhover(rework);
    await waitFor(() => expect(screen.queryByRole('tooltip')).not.toBeInTheDocument());
    await user.tab();
    expect(approved).toHaveFocus();
    expect(await screen.findByRole('tooltip')).toHaveTextContent('Approved');
    await user.tab();
    expect(rework).toHaveFocus();
    await waitFor(() => expect(screen.getByRole('tooltip')).toHaveTextContent('Rework requested'));
    await user.tab();
    await waitFor(() => expect(screen.queryByRole('tooltip')).not.toBeInTheDocument());
  });
  it('shows the initial assignee and every configured reviewer before any slots exist', () => {
    const state = reviewFixture();
    const { rerender } = render(<GateReviewPanel review={hook(state)} reviewerRoles={['QA', 'SA']}
      decisionComment="" onDecisionCommentChange={vi.fn()} />);
    expect(screen.getByText('Assignee decision')).toBeInTheDocument();
    expect(screen.getByRole('img', { name: 'PRODUCT_OWNER: Pending' })).toHaveAttribute('data-status', 'PENDING');
    expect(screen.getByRole('img', { name: 'QA: Pending' })).toHaveAttribute('data-status', 'PENDING');
    expect(screen.getByRole('img', { name: 'SA: Pending' })).toHaveAttribute('data-status', 'PENDING');
    expect(screen.queryByText('owner')).toBeNull();
    rerender(<GateReviewPanel review={hook(activeReviewFixture())} reviewerRoles={['QA', 'SA']}
      decisionComment="" onDecisionCommentChange={vi.fn()} />);
    expect(screen.getByRole('img', { name: 'PRODUCT_OWNER: Initial verdict: Approve · owner' })).toBeInTheDocument();
    expect(screen.getAllByRole('img', { name: 'QA: Pending' })).toHaveLength(1);
    expect(screen.queryByRole('img', { name: 'SA: Pending' })).toBeNull();
  });
  it('shows only the assignee when there are no configured reviewers', () => {
    render(<GateReviewPanel review={hook(reviewFixture())} decisionComment="" onDecisionCommentChange={vi.fn()} />);
    expect(screen.getByRole('img', { name: 'PRODUCT_OWNER: Pending' })).toBeInTheDocument();
    expect(screen.getByText('Assignee decision')).toBeInTheDocument();
    expect(screen.queryByText('QA')).toBeNull();
  });
  it('shows only the status toolbar without a title or details control', () => {
    const { container } = render(<GateReviewPanel review={hook(activeReviewFixture())} decisionComment="" onDecisionCommentChange={vi.fn()} />);
    expect(container.querySelector('.ant-card-head')).toBeNull();
    expect(screen.queryByText('Role review')).toBeNull();
    expect(screen.queryByRole('button', { name: 'Review details' })).toBeNull();
    expect(screen.getByRole('img', { name: 'QA: Pending' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Approve' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Rework' })).toBeInTheDocument();
  });
  it.each(['IN_PROGRESS', 'APPROVED', 'REWORK_REQUESTED'] as const)('uses current profile names in role tags and status labels for %s', (status) => {
    const state = activeReviewFixture();
    Object.assign(state.cycle!, { initiated_by_display_name: 'Иван Петров' });
    Object.assign(state.slots[0]!, { status, reviewer_user_id: 'qa-id', reviewer_username: 'qa-login', reviewer_display_name: 'Анна Смирнова' });
    const { rerender } = render(<GateReviewPanel review={hook(state)} decisionComment="" onDecisionCommentChange={vi.fn()} />);
    expect(screen.getByText('Иван Петров')).toBeInTheDocument();
    expect(screen.getByText('Анна Смирнова')).toBeInTheDocument();
    expect(screen.getByRole('img', { name: /PRODUCT_OWNER:.*Иван Петров/ })).toBeInTheDocument();
    expect(screen.getByRole('img', { name: /QA:.*Анна Смирнова/ })).toBeInTheDocument();
    expect(screen.queryByText('qa-login')).toBeNull();
    Object.assign(state.cycle!, { initiated_by_display_name: 'Новое имя инициатора' });
    Object.assign(state.slots[0]!, { reviewer_display_name: 'Новое имя ревьюера' });
    rerender(<GateReviewPanel review={hook({ ...state, phase: 'APPROVED' })} decisionComment="" onDecisionCommentChange={vi.fn()} />);
    expect(screen.getByText('Новое имя инициатора')).toBeInTheDocument();
    expect(screen.getByRole('img', { name: /QA:.*Новое имя ревьюера/ })).toBeInTheDocument();
  });
  it.each([undefined, null, '', '   '])('falls back to saved role participant usernames for unusable name %s', (name) => {
    const state = activeReviewFixture();
    Object.assign(state.cycle!, { initiated_by_display_name: name });
    Object.assign(state.slots[0]!, { reviewer_username: 'qa-login', reviewer_display_name: name });
    render(<GateReviewPanel review={hook(state)} decisionComment="" onDecisionCommentChange={vi.fn()} />);
    expect(screen.getByText('owner')).toBeInTheDocument();
    expect(screen.getByRole('img', { name: 'QA: Pending · qa-login' })).toBeInTheDocument();
  });
  it.each([
    ['APPROVED', 'Approved'], ['REWORK_REQUESTED', 'Rework requested'], ['IN_PROGRESS', 'In progress'],
  ] as const)('shows the saved actor for %s alongside the role and status icon', (status, label) => {
    const state = activeReviewFixture();
    state.slots[0] = { ...state.slots[0]!, status, reviewer_user_id: 'uuid-user', reviewer_username: 'alice' };
    render(<GateReviewPanel review={hook(state)} decisionComment="" onDecisionCommentChange={vi.fn()} />);
    expect(screen.getByText('alice')).toBeInTheDocument();
    expect(screen.getByRole('img', { name: `QA: ${label} · alice` })).toBeInTheDocument();
    expect(screen.getByText('owner')).toBeInTheDocument();
    expect(screen.getByRole('img', { name: 'PRODUCT_OWNER: Initial verdict: Approve · owner' })).toBeInTheDocument();
    expect(screen.queryByText('uuid-user')).toBeNull();
  });
  it.each([
    ['en', 'The agreed outcome is awaiting application.', /Waiting for all reviewers/],
    ['ru', 'Согласованное решение ожидает применения.', /Ожидаем всех reviewer/],
  ] as const)('explains pending unanimous application in %s without inviting new votes or requests', async (locale, pendingText, waitingText) => {
    await i18n.changeLanguage(locale);
    const state = activeReviewFixture();
    state.cycle!.status = 'COMPLETED_UNANIMOUS';
    state.cycle!.completed_at = '2026-10-08T10:02:00Z';
    state.slots[0] = { ...state.slots[0]!, status: 'APPROVED', reviewer_user_id: 'owner', reviewer_username: 'qa-owner' };
    state.permissions.can_review_decide = false;
    const review = hook(state);
    render(<GateReviewPanel review={review} decisionComment="" onDecisionCommentChange={vi.fn()} />);
    expect(screen.getByText(pendingText)).toBeInTheDocument();
    expect(screen.queryByText(waitingText)).toBeNull();
    expect(screen.queryByRole('textbox')).toBeNull();
    expect(screen.queryByRole('button', { name: 'Approve' })).toBeNull();
    expect(review.decide).not.toHaveBeenCalled();
    expect(review.refresh).not.toHaveBeenCalled();
  });
  it.each(['APPROVE', 'REWORK'] as const)('collects the %s comment only in its confirmation dialog and keeps a cancelled draft', (verdict) => {
    const review = hook(activeReviewFixture());
    function Panel() {
      const [comment, setComment] = useState('draft');
      return <GateReviewPanel review={review} decisionComment={comment} onDecisionCommentChange={setComment} />;
    }
    render(<Panel />);
    expect(screen.queryByRole('button', { name: 'Refresh review' })).toBeNull();
    expect(screen.queryByRole('textbox')).toBeNull();
    expect(screen.queryByText('Review in progress')).toBeNull();
    expect(screen.getByRole('img', { name: 'QA: Pending' })).toBeInTheDocument();
    const action = verdict === 'APPROVE' ? 'Approve' : 'Rework';
    fireEvent.click(screen.getByRole('button', { name: action }));
    const dialog = within(screen.getByRole('dialog'));
    expect(dialog.getByRole('textbox', { name: 'Decision comment' })).toHaveValue('draft');
    fireEvent.change(dialog.getByRole('textbox'), { target: { value: 'new reason' } });
    fireEvent.click(dialog.getByRole('button', { name: 'Cancel' }));
    expect(review.decide).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole('button', { name: action }));
    expect(within(screen.getByRole('dialog')).getByRole('textbox')).toHaveValue('new reason');
    fireEvent.click(screen.getByRole('button', { name: 'Confirm decision' }));
    expect(review.decide).toHaveBeenCalledWith(verdict, 'new reason');
    expect(screen.getAllByText('QA')).toHaveLength(1);
    expect(screen.queryByText('Human Takeover')).toBeNull();
    expect(screen.queryByText('Session policy')).toBeNull();
  });
  it('assignee sees the initial Rework actor without reviewer commands or the removed detail payload', () => {
    const state = activeReviewFixture({ initial_verdict: 'REWORK', initial_decision_payload: {
      instruction: 'fix validation', keep_changes: false, session_policy: 'new_session', comment: 'initial reason' },
      permissions: { ...activeReviewFixture().permissions, can_review_decide: false, reviewer_role: null } });
    render(<GateReviewPanel review={hook(state)} decisionComment="" onDecisionCommentChange={vi.fn()} />);
    expect(screen.getByRole('img', { name: 'PRODUCT_OWNER: Initial verdict: Rework · owner' })).toBeInTheDocument();
    expect(screen.queryByText('fix validation')).toBeNull();
    expect(screen.queryByText('initial reason')).toBeNull();
    expect(screen.queryByRole('button', { name: 'Approve' })).toBeNull();
  });
  it('returned cycle displays final assignee phase and complete immutable reviewer results', () => {
    const state = activeReviewFixture({ phase: 'AWAITING_FINAL_ASSIGNEE_DECISION' });
    state.cycle!.status = 'RETURNED_TO_ASSIGNEE';
    state.slots[0] = { ...state.slots[0]!, status: 'REWORK_REQUESTED', reviewer_username: 'alice', decision_comment: 'bug' };
    state.permissions.can_review_decide = false;
    render(<GateReviewPanel review={hook(state)} decisionComment="" onDecisionCommentChange={vi.fn()} />);
    expect(screen.getByText('Final assignee decision')).toBeInTheDocument();
    expect(screen.getByText('alice')).toBeInTheDocument();
    expect(screen.getByRole('img', { name: 'QA: Rework requested · alice' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /start review/i })).toBeNull();
  });
  it('closed gate shows its result read-only even with stale permission flags', () => {
    const state = activeReviewFixture({ phase: 'APPROVED', final_decision: { verdict: 'APPROVE', actor_type: 'SYSTEM',
      actor_id: 'gate-review-system', decided_at: '2026-10-08T10:04:00Z', payload: {} } });
    render(<GateReviewPanel review={hook(state)} decisionComment="" onDecisionCommentChange={vi.fn()} />);
    expect(screen.getByText('Closed review history')).toBeInTheDocument();
    expect(screen.getByText('Approved', { exact: true })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Approve' })).toBeNull();
    expect(screen.queryByRole('textbox')).toBeNull();
  });
  it('conflict preserves draft and requires explicit refresh; transport failure offers original retry', () => {
    const review = { ...hook(activeReviewFixture()), conflict: true, canSend: false, error: new Error('stale version') };
    const { rerender } = render(<GateReviewPanel review={review} decisionComment="keep draft" onDecisionCommentChange={vi.fn()} />);
    expect(screen.queryByRole('textbox')).toBeNull();
    expect(screen.getByRole('button', { name: 'Approve' })).toBeDisabled();
    fireEvent.click(screen.getByRole('button', { name: 'Reload current state' }));
    expect(review.refresh).toHaveBeenCalled();
    rerender(<GateReviewPanel review={{ ...review, conflict: false, canRetry: true }} decisionComment="keep draft" onDecisionCommentChange={vi.fn()} />);
    fireEvent.click(screen.getByRole('button', { name: 'Retry original request' }));
    expect(review.retry).toHaveBeenCalled();
  });
  it.each(['ru', 'en'])('renders localized phase/status/control labels in %s', async (locale) => {
    await i18n.changeLanguage(locale);
    const { container } = render(<GateReviewPanel review={hook(activeReviewFixture())} decisionComment="" onDecisionCommentChange={vi.fn()} />);
    expect(container.textContent).not.toMatch(/gate\.review\./);
  });
});
});

describe('GateReworkComments.test', () => {
const root = commentFixture({ id: 'root', body: 'root context', replies: ['one', 'two'].map((id) => ({
  id, gate_id: 'gate-1', root_comment_id: 'root', author_user_id: 'u', author_username: 'QA', author_role: 'QA',
  body: `reply ${id}`, created_at: 'now', client_request_id: id,
})) });
function Picker({ onJump }: { onJump: ReturnType<typeof vi.fn> }) {
  const selection = useReworkComments({ gateId: 'gate-1', actorId: 'owner', comments: [root,
    commentFixture({ id: 'other', body: 'singleton' }), generalCommentFixture()] });
  return <GateReworkComments selection={selection} onJump={onJump} />;
}
describe('GateReworkComments', () => {
  // Ассерты через i18n.t вместо сырых ключей: react-i18next в слитом файле не мокается.
  const includeLabel = (body: string) => i18n.t('gate.review.reworkComments.include', { body });
  beforeEach(async () => { await i18n.changeLanguage('en'); });
  it('groups code comments by linked file and expands replies with independent branch checkboxes', () => {
    const onJump = vi.fn(); const { container } = render(<Picker onJump={onJump} />);
    expect(screen.queryByText('general topic')).toBeNull();
    expect(screen.getByText('root context')).toBeVisible();
    expect(screen.queryByText('reply one')).toBeNull();
    expect(container.querySelectorAll('.gate-rework-comment-group')).toHaveLength(1);
    expect(screen.queryByText('Project ·')).toBeNull();
    expect(screen.queryByText('Original code')).toBeNull();
    fireEvent.click(screen.getByRole('link', { name: 'backend/src/a.ts' }));
    expect(onJump).toHaveBeenCalledWith(selectionContext);
    fireEvent.click(screen.getByRole('button', { name: i18n.t('gate.review.reworkComments.expand', { count: 2 }) }));
    fireEvent.click(screen.getByRole('checkbox', { name: includeLabel('reply one') }));
    expect(screen.getByRole('checkbox', { name: includeLabel('root context') })).toBePartiallyChecked();
    // Снятие всех ответов оставляет корень выбранным.
    fireEvent.click(screen.getByRole('checkbox', { name: includeLabel('reply two') }));
    expect(screen.getByRole('checkbox', { name: includeLabel('root context') })).toBeChecked();
    // Клик по выбранному корню снимает ветку целиком — и только так.
    fireEvent.click(screen.getByRole('checkbox', { name: includeLabel('root context') }));
    expect(screen.getByRole('checkbox', { name: includeLabel('root context') })).not.toBeChecked();
    expect(screen.getByRole('checkbox', { name: includeLabel('reply one') })).not.toBeChecked();
    expect(screen.getByRole('checkbox', { name: includeLabel('reply two') })).not.toBeChecked();
    fireEvent.click(screen.getByRole('checkbox', { name: includeLabel('root context') }));
    expect(screen.getByRole('checkbox', { name: includeLabel('reply one') })).toBeChecked();
    expect(screen.getByRole('checkbox', { name: includeLabel('reply two') })).toBeChecked();
    fireEvent.click(screen.getByRole('button', { name: i18n.t('gate.review.reworkComments.collapseAll') }));
    expect(screen.queryByText('reply one')).toBeNull();
  });
  it('reply indicator collapses and expands the branch without touching its selection', () => {
    render(<Picker onJump={vi.fn()} />);
    const moreLabel = () => screen.getByText(i18n.t('gate.review.reworkComments.expand', { count: 2 }));
    const rootCheckbox = () => screen.getByRole('checkbox', { name: includeLabel('root context') });
    expect(rootCheckbox()).toBeChecked();
    // «Показать ответы» разворачивает ветку и не меняет выбор.
    fireEvent.click(moreLabel());
    expect(screen.getByText('reply one')).toBeVisible();
    expect(rootCheckbox()).toBeChecked();
    // «Скрыть ответы» сворачивает ветку и также оставляет выбор нетронутым.
    fireEvent.click(screen.getByText(i18n.t('gate.review.reworkComments.collapse')));
    expect(screen.queryByText('reply one')).toBeNull();
    expect(rootCheckbox()).toBeChecked();
    expect(moreLabel()).toBeVisible();
  });
});
});

describe('GateReworkPanel.test', () => {
const REQ = (v: Partial<ReworkRequest>): ReworkRequest => v as ReworkRequest;

describe('GateReworkPanel parts', () => {
  it('RequestReworkModal: scope=selection показывает фрагмент, OK задизейблен без инструкции', () => {
    const onOk = vi.fn();
    const draft: RequestDraft = {
      scope: 'selection', selectedText: 'frag', instruction: '', path: '', range: null,
    };
    render(<RequestReworkModal open draft={draft}
      onDraftChange={vi.fn()} onOk={onOk} onCancel={vi.fn()} getContainer={document.body} />);
    expect(screen.getByText('frag')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Add request/i })).toBeDisabled();
  });

  it('ReworkRequestList рендерит запросы и зовёт onRemove', () => {
    const onRemove = vi.fn();
    const requests: ReworkRequest[] = [REQ({ id: 'r1', path: 'a.md', scope: 'file', instruction: 'fix' })];
    render(<ReworkRequestList requests={requests} onRemove={onRemove} />);
    expect(screen.getByText(/a.md/)).toBeInTheDocument();
  });

  it('ReworkRequestList показывает заглушку, когда запросов нет', () => {
    render(<ReworkRequestList requests={[]} onRemove={vi.fn()} />);
    expect(screen.getByText(/No rework requests added yet/i)).toBeInTheDocument();
  });

  it('ReworkPolicyControls: селектор session policy виден при showSessionPolicySelector', () => {
    render(<ReworkPolicyControls keepChanges onKeepChangesToggle={vi.fn()} submitting={null}
      reworkMode="keep" reworkDiscardBlocked={false} reworkDiscardBlockedReason=""
      showSessionPolicySelector reworkSessionPolicy="new_session" onSessionPolicyChange={vi.fn()}
      effectiveSessionPolicy="new_session" isSharedRunSessionMode={false} />);
    expect(screen.getByText(/Start New Session/i)).toBeInTheDocument();
  });

  it('ReworkPolicyControls: скрывает селектор и фиксирует политику для shared_run_session', () => {
    render(<ReworkPolicyControls keepChanges onKeepChangesToggle={vi.fn()} submitting={null}
      reworkMode="keep" reworkDiscardBlocked={false} reworkDiscardBlockedReason=""
      showSessionPolicySelector={false} reworkSessionPolicy="resume_previous_session" onSessionPolicyChange={vi.fn()}
      effectiveSessionPolicy="resume_previous_session" isSharedRunSessionMode />);
    expect(screen.queryByRole('combobox')).not.toBeInTheDocument();
    expect(screen.getByText('Session mode is fixed at run level.')).toBeInTheDocument();
  });

  it('ReworkPolicyControls: discard-режим показывает деструктивное предупреждение', () => {
    render(<ReworkPolicyControls keepChanges={false} onKeepChangesToggle={vi.fn()} submitting={null}
      reworkMode="discard" reworkDiscardBlocked={false} reworkDiscardBlockedReason=""
      showSessionPolicySelector={false} reworkSessionPolicy="new_session" onSessionPolicyChange={vi.fn()}
      effectiveSessionPolicy="new_session" isSharedRunSessionMode={false} />);
    expect(screen.getByText('Discard to checkpoint')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('switch'));
  });
});
});

describe('GateTakeoverPanel.test', () => {
const base = {
  panelConfig: TAKEOVER_PANEL_CONFIG.start,
  payload: { takeover_mode: 'local' } as Record<string, unknown>,
  takeoverReview: { baseHeadSha: '', headSha: '' },
  comment: '', onCommentChange: vi.fn(),
  expectedRemoteHeadSha: '', onExpectedRemoteHeadShaChange: vi.fn(),
  submitting: null, onClose: vi.fn(), onSubmit: vi.fn(),
  takeoverMode: 'local',
  getContainer: document.body as unknown as false | HTMLElement,
};

afterEach(async () => {
  await i18n.changeLanguage('en');
});

describe('GateTakeoverEmptyDiff', () => {
  it('показывает кликабельную подсказку про Code-вкладку и зовёт onOpenCodeTab', () => {
    const onOpenCodeTab = vi.fn();
    render(<GateTakeoverEmptyDiff onOpenCodeTab={onOpenCodeTab} takeoverMode="local" />);
    expect(screen.getByText('Diff is empty for now')).toBeInTheDocument();
    const codeLink = screen.getByRole('button', { name: /Code tab/i });
    fireEvent.click(codeLink);
    expect(onOpenCodeTab).toHaveBeenCalledTimes(1);
  });

  it('без onOpenCodeTab не падает (подсказка про Code остаётся текстом)', () => {
    render(<GateTakeoverEmptyDiff takeoverMode="local" />);
    expect(screen.getByText('Diff is empty for now')).toBeInTheDocument();
    expect(screen.getByText(/Code tab/i)).toBeInTheDocument();
  });
});

describe('GateTakeoverPanel', () => {
  it('keeps browser-editor approval focused on the decision and its effects', async () => {
    render(
      <GateTakeoverPanel
        {...base}
        panelConfig={TAKEOVER_PANEL_CONFIG.continueApprove}
        payload={{ takeover_mode: 'local', takeover_branch: 'run/example', takeover_base_head_sha: 'abc123def456' }}
      />,
    );

    expect(screen.getByText('Project changes will be included in an approval commit. Run artifacts in .hgsdlc will stay in the run workspace. The flow will then continue.')).toBeInTheDocument();
    expect(screen.getByRole('textbox', { name: 'Approval comment (optional)' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Approve and continue' })).toBeInTheDocument();
    expect(screen.queryByText('Current action')).not.toBeInTheDocument();
    expect(screen.queryByText('Flow will continue')).not.toBeInTheDocument();
    expect(screen.queryByText(/Run-scope artifacts .* can be edited only/)).not.toBeInTheDocument();
    expect(screen.queryByRole('textbox', { name: 'Expected remote HEAD SHA' })).not.toBeInTheDocument();
    expect(screen.queryByText('Base HEAD')).not.toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /Technical details/ }));
    expect(screen.getByText('Base HEAD')).toBeInTheDocument();
  });

  it('shows the IDE push branch and keeps the SHA check in technical details', async () => {
    const originalClipboard = Object.getOwnPropertyDescriptor(navigator, 'clipboard');
    const writeText = vi.fn().mockResolvedValue(undefined);
    Object.defineProperty(navigator, 'clipboard', { configurable: true, value: { writeText } });
    try {
      render(
        <GateTakeoverPanel
          {...base}
          panelConfig={TAKEOVER_PANEL_CONFIG.continueApprove}
          takeoverMode="ide"
          payload={{ takeover_mode: 'ide', takeover_branch: 'run/example', takeover_base_head_sha: 'abc123def456' }}
        />,
      );

      expect(screen.getByText('Branch to push')).toBeInTheDocument();
      expect(screen.getByText('run/example')).toBeInTheDocument();
      expect(screen.getByRole('button', { name: 'Fetch changes and approve' })).toBeInTheDocument();
      expect(screen.queryByRole('textbox', { name: 'Expected remote HEAD SHA' })).not.toBeInTheDocument();
      fireEvent.click(screen.getByRole('button', { name: 'Copy' }));
      await waitFor(() => expect(writeText).toHaveBeenCalledWith('run/example'));
      fireEvent.click(screen.getByRole('button', { name: /Technical details/ }));
      expect(screen.getByRole('textbox', { name: 'Expected remote HEAD SHA' })).toBeInTheDocument();
    } finally {
      if (originalClipboard) Object.defineProperty(navigator, 'clipboard', originalClipboard);
      else Reflect.deleteProperty(navigator, 'clipboard');
    }
  });

  it('hides a body-mounted takeover drawer and keeps its owned comment on access restore', () => {
    const onSubmit = vi.fn();
    const props = { ...base, comment: 'Unsaved takeover comment', onSubmit };
    const { rerender } = render(<PermissionVisibilityContext.Provider value><GateTakeoverPanel {...props} /></PermissionVisibilityContext.Provider>);
    const dialog = screen.getByRole('dialog');
    const start = screen.getByRole('button', { name: /Start takeover/i });
    rerender(<PermissionVisibilityContext.Provider value={false}><GateTakeoverPanel {...props} /></PermissionVisibilityContext.Provider>);
    expect(dialog).not.toBeVisible();
    fireEvent.click(start);
    expect(onSubmit).not.toHaveBeenCalled();
    rerender(<PermissionVisibilityContext.Provider value><GateTakeoverPanel {...props} /></PermissionVisibilityContext.Provider>);
    expect(screen.getByRole('textbox', { name: 'Comment' })).toHaveValue('Unsaved takeover comment');
  });
  it('start-режим показывает Start takeover и зовёт onSubmit', async () => {
    const onSubmit = vi.fn().mockResolvedValue(true);
    render(<GateTakeoverPanel {...base} onSubmit={onSubmit} />);
    fireEvent.click(screen.getByRole('button', { name: /Start takeover/i }));
    await Promise.resolve();
    expect(onSubmit).toHaveBeenCalled();
  });

  it('gives the SHA input and comment textarea programmatic accessible names', () => {
    render(
      <GateTakeoverPanel
        {...base}
        panelConfig={TAKEOVER_PANEL_CONFIG.continueApprove}
        takeoverMode="ide"
        payload={{ takeover_mode: 'ide' }}
      />,
    );

    fireEvent.click(screen.getByRole('button', { name: /Technical details/ }));
    expect(
      screen.getByRole('textbox', { name: 'Expected remote HEAD SHA' }),
    ).toBeInTheDocument();
    expect(screen.getByRole('textbox', { name: 'Approval comment (optional)' })).toBeInTheDocument();
  });

  it('approve-and-continue summarizes approval and flow continuation', () => {
    render(
      <GateTakeoverPanel
        {...base}
        panelConfig={TAKEOVER_PANEL_CONFIG.continueApprove}
      />,
    );
    expect(screen.getByText('End takeover and approve')).toBeInTheDocument();
    expect(
      screen.getByText(
        'Project changes will be included in an approval commit. Run artifacts in .hgsdlc will stay in the run workspace. The flow will then continue.',
      ),
    ).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Approve and continue' })).toBeInTheDocument();
  });

  it('return-to-gate показывает open-gate outcome до завершения takeover', () => {
    render(
      <GateTakeoverPanel
        {...base}
        panelConfig={TAKEOVER_PANEL_CONFIG.continueReturn}
      />,
    );
    expect(screen.getByText('End takeover without approval')).toBeInTheDocument();
    expect(
      screen.getByText(
        'Import the latest takeover changes for review. The changes will remain unapproved.',
      ),
    ).toBeInTheDocument();
    expect(screen.getByText('Gate will remain open')).toHaveClass('ant-tag-warning');
    expect(screen.getByText('No approval commit will be created.')).toHaveClass(
      'human-gate-drawer-alert',
      'is-warning',
    );
    expect(screen.getByRole('button', { name: 'Return to review' })).toBeInTheDocument();
  });

  it('long takeover branch is truncated without widening the drawer', () => {
    const branch = 'takeover/feature-with-a-very-long-name-that-must-not-expand-the-drawer';
    render(
      <GateTakeoverPanel
        {...base}
        payload={{ takeover_mode: 'local', takeover_branch: branch }}
      />,
    );

    expect(screen.getByText(branch)).toHaveAttribute('title', branch);
    expect(screen.getByText(branch)).toHaveStyle({
      maxWidth: '100%',
      overflow: 'hidden',
      textOverflow: 'ellipsis',
    });
  });

  it('return-to-gate uses concise Russian gate glossary copy', async () => {
    await i18n.changeLanguage('ru');
    render(
      <GateTakeoverPanel
        {...base}
        panelConfig={TAKEOVER_PANEL_CONFIG.continueReturn}
      />,
    );

    expect(
      screen.getByText('Внесённые изменения останутся без одобрения. Вы сможете проверить их и принять решение.'),
    ).toBeInTheDocument();
    expect(screen.getByText('Гейт останется открытым')).toBeInTheDocument();
    expect(screen.getByText('Коммит одобрения не будет создан.')).toBeInTheDocument();
  });

  it('approve-and-continue uses concise Russian flow glossary copy', async () => {
    await i18n.changeLanguage('ru');
    render(
      <GateTakeoverPanel
        {...base}
        panelConfig={TAKEOVER_PANEL_CONFIG.continueApprove}
      />,
    );

    expect(
      screen.getByText(
        'Изменения проекта попадут в коммит одобрения. Артефакты запуска в .hgsdlc останутся в рабочем пространстве запуска. Затем сценарий продолжится.',
      ),
    ).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Одобрить и продолжить' })).toBeInTheDocument();
  });

  it('start-режим НЕ показывает expected remote HEAD SHA', () => {
    render(<GateTakeoverPanel {...base} />);
    expect(screen.queryByText(/Expected remote HEAD SHA/i)).toBeNull();
  });

  it('показывает текущий takeover mode', () => {
    render(<GateTakeoverPanel {...base} />);
    expect(screen.getAllByText(/Browser Editor/i).some((node) => node.textContent === 'Browser Editor')).toBe(true);
  });

  it('GateTakeoverEmptyDiff рендерит подсказку про Pull Diff', () => {
    render(<GateTakeoverEmptyDiff takeoverMode="ide" />);
    expect(screen.getByText(/Pull Diff/i)).toBeInTheDocument();
  });
});
});

describe('artifact discussions on both human gate kinds', () => {
  const artifact = { workspace_path: '.hgsdlc/nodes/report/attempt-1/report.md', content_sha256: 'a'.repeat(64), producer_attempt_no: 1 };
  const artifactSelection = { contextType: 'RUN_ARTIFACT' as const, artifactContext: artifact, sourceKey: 'gate:gate-1', diffSide: 'HEAD' as const,
    range: selectionContext.range, selectedText: 'old' };
  it.each(['human_approval', 'human_input'] as const)('persists Source roots on %s, retains mixed picker context and sends exact preview', async (kind) => {
    authState.user = { roles: ['ADMIN'] }; await i18n.changeLanguage('en');
    let stored: ReturnType<typeof commentFixture>[] = [];
    const gate = { gate_id: 'gate-1', gate_kind: kind, status: kind === 'human_input' ? 'awaiting_input' : 'awaiting_assignee_decision', resource_version: 3,
      assignee_role: 'PRODUCT_OWNER', payload: { rework_discard_available: true } };
    workbenchMock.Component = ({ contextMenu, inlineThreads, runScopeTab }) => <div><span>{runScopeTab ? 'run artifacts enabled' : 'no artifacts'}</span>
      <button disabled={!contextMenu} onClick={() => contextMenu?.({ x: 1, y: 1, selectedText: 'old', range: selectionContext.range, selectionContext: artifactSelection })}>Select artifact</button>
      {inlineThreads?.map(thread => <div key={thread.id}>{typeof thread.content === 'function' ? thread.content({ outdated: false, originalContext: null }) : thread.content}</div>)}</div>;
    vi.mocked(apiRequest).mockReset();
    vi.mocked(apiRequest).mockImplementation(async (path, options) => {
      if (path === '/runs/run-1') return { run_id: 'run-1', status: 'waiting_gate', current_gate: gate };
      if (path === '/runtime/gates/gate-1/permissions') return { gate_id: 'gate-1', run_id: 'run-1', gate_kind: kind, phase: 'awaiting_input', gate_version: 3,
        permissions: { can_view_code: true, can_submit: true, can_rework: true, can_comment: true } };
      if (path === '/runtime/gates/gate-1/review') return reviewFixture();
      if (path === '/gates/gate-1/changes') return {};
      if (path.endsWith('/review-comments')) {
        if (options?.method === 'POST') {
          const body = JSON.parse(String(options.body));
          const root = commentFixture({ ...body, context_type: 'RUN_ARTIFACT', artifact_context: artifact,
            repository_alias: null, file_path: null, diff_side: null, base_sha: null, head_sha: null });
          stored = [root]; return root;
        }
        return stored;
      }
      if (path.endsWith('/request-rework')) return { status: 'rework_requested' };
      throw new Error(String(path));
    });
    render(<GatePanel runId="run-1" gateId="gate-1" />);
    await waitFor(() => expect(screen.getByRole('button', { name: 'Select artifact' })).toBeEnabled());
    fireEvent.click(screen.getByRole('button', { name: 'Select artifact' }));
    fireEvent.change(await screen.findByTestId('gate-comment-body'), { target: { value: 'artifact saved immediately  ' } });
    fireEvent.click(screen.getByTestId('gate-comment-save'));
    await screen.findByText('artifact saved immediately');
    expect(screen.getByText('run artifacts enabled')).toBeInTheDocument();
    if (kind === 'human_input') expect(vi.mocked(apiRequest).mock.calls.some(([path]) => path === '/runtime/gates/gate-1/review')).toBe(false);
    fireEvent.click(screen.getByRole('button', { name: 'Actions' }));
    fireEvent.click(await screen.findByTestId('gate-rework-open'));
    const preview = await screen.findByTestId('gate-rework-preview');
    expect(preview.textContent).toContain(artifact.workspace_path);
    expect(preview.textContent).toContain(artifact.content_sha256);
    expect(preview.textContent).toContain('old');
    fireEvent.click(screen.getByTestId('gate-rework-confirm'));
    await waitFor(() => expect(vi.mocked(apiRequest).mock.calls.some(([path]) => path.endsWith('/request-rework'))).toBe(true));
    const post = vi.mocked(apiRequest).mock.calls.find(([path]) => path.endsWith('/request-rework'));
    expect(JSON.parse(String(post?.[1]?.body))).toMatchObject({ instruction: preview.textContent, review_comments_included: true, keep_changes: true });
  });
});

it.each(['human_approval', 'human_input'] as const)('shows %s artifact history after workspace deletion', async (kind) => {
  authState.user = { roles: ['ADMIN'] }; await i18n.changeLanguage('en');
  const path = '.hgsdlc/nodes/report/attempt-1/report.md';
  const root = commentFixture({ context_type: 'RUN_ARTIFACT', artifact_context: { workspace_path: path, content_sha256: 'a'.repeat(64) },
    repository_alias: null, file_path: null, diff_side: null, base_sha: null, head_sha: null });
  vi.mocked(apiRequest).mockReset();
  vi.mocked(apiRequest).mockImplementation(async value => {
    if (value === '/runs/run-1') return { run_id: 'run-1', status: 'completed', current_gate: null };
    if (value === '/runs/run-1/gates') return [{ gate_id: 'gate-1', gate_kind: kind, status: kind === 'human_input' ? 'completed' : 'approved', resource_version: 3, payload: {} }];
    if (value.endsWith('/permissions')) return { gate_id: 'gate-1', run_id: 'run-1', gate_kind: kind, phase: 'completed', gate_version: 3,
      permissions: { can_view_code: true, can_submit: false, can_rework: false, can_comment: false } };
    if (value.endsWith('/review')) return reviewFixture({ phase: 'APPROVED' });
    if (value.endsWith('/review-comments')) return [root];
    throw new Error('workspace removed');
  });
  render(<GatePanel runId="run-1" gateId="gate-1" />);
  await screen.findByText('fix this');
  expect(screen.getByText('old')).toBeInTheDocument();
  expect(screen.getByRole('link')).toHaveTextContent(path);
  expect(screen.getByRole('button', { name: 'Discussion history' })).toHaveAttribute('aria-pressed', 'true');
  expect(vi.mocked(apiRequest).mock.calls.some(([value]) => value.endsWith('/changes') || value.includes('/diff'))).toBe(false);
});
