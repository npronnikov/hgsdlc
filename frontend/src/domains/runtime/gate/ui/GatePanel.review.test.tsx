import { beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor, fireEvent, within } from '@testing-library/react';
import { apiRequest } from '@shared/api/request';
import { i18n } from '@shared/index';
import { GatePanel } from './GatePanel';
import { activeReviewFixture, reviewFixture } from '../testing/reviewFixtures';
import type { GateReview } from '../model/reviewTypes';
vi.mock('@shared/api/request', async () => ({ ...await vi.importActual('@shared/api/request'), apiRequest: vi.fn() }));
vi.mock('@shared/auth/AuthContext', () => ({ useAuth: () => ({ user: { roles: ['ADMIN'] }, loading: false }) }));
vi.mock('@domains/runtime/code', async () => ({
  ...await vi.importActual('@domains/runtime/code'),
  CodeChangesWorkbench: () => <div data-testid="workbench">Diff view</div>,
}));
let review: GateReview;
const gate = { gate_id: 'gate-1', gate_kind: 'human_approval', status: 'awaiting_assignee_decision',
  resource_version: 3, assignee_role: 'PRODUCT_OWNER', payload: { rework_discard_available: true } };
beforeEach(async () => {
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
    const preview = screen.getByTestId('gate-action-drawer').querySelector('.gate-rework-instruction-preview pre')!;
    expect(preview).toHaveTextContent('Add validation before saving.');
    fireEvent.click(firstChoice);
    expect(preview).not.toHaveTextContent('Add validation before saving.');
    expect(preview).toHaveTextContent('Clarify the acceptance criteria.');
    fireEvent.click(secondChoice);
    expect(screen.getByTestId('gate-rework-confirm')).toBeDisabled();
    fireEvent.click(firstChoice);
    expect(screen.getByTestId('gate-rework-confirm')).toBeEnabled();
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
    expect(await screen.findByRole('img', { name: 'PRODUCT_OWNER: In progress' })).toBeInTheDocument();
    expect(await screen.findByRole('img', { name: 'QA: Pending' })).toBeInTheDocument();
    expect(screen.getByRole('img', { name: 'SA: Pending' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Approve' })).toBeNull();
    expect(vi.mocked(apiRequest).mock.calls.filter(([, options]) => options?.method === 'POST')).toHaveLength(0);
    expect(review.slots).toEqual([]);
  });
  const copy = {
    ru: {
      startApprove: 'Отправить на ревью', startRework: 'Отправить на ревью',
      directApprove: 'Одобрить', directRework: 'Отправить на доработку',
      approve: 'Одобрить', rework: 'Отправить на доработку',
      hint: 'Ревьюеры проверят ваше решение. При расхождении окончательное решение останется за вами',
    },
    en: {
      startApprove: 'Send for review', startRework: 'Send for review',
      directApprove: 'Approve', directRework: 'Send for rework',
      approve: 'Approve', rework: 'Send for rework',
      hint: 'Reviewers will check your decision. If they disagree, the final decision remains yours.',
    },
  };
  describe.each(['ru', 'en'] as const)('%s decision wording', (language) => {
    it.each(['approve', 'rework'] as const)('explains both initial %s choices with reviewers', async (panel) => {
      await i18n.changeLanguage(language);
      review.permissions.can_start_review = true;
      render(<GatePanel runId="run-1" gateId="gate-1" />);
      await openActions();
      fireEvent.click(await screen.findByTestId(`gate-${panel}-open`));
      const text = copy[language];
      expect(screen.getByRole('button', { name: panel === 'approve' ? text.startApprove : text.startRework })).toBeInTheDocument();
      expect(screen.getByTestId(`gate-${panel}-confirm`)).toHaveTextContent(panel === 'approve' ? text.directApprove : text.directRework);
      expect(screen.getByText(text.hint)).toBeInTheDocument();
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
        expect(screen.getByTestId(`gate-${panel}-confirm`)).toHaveTextContent(panel === 'approve' ? text.approve : text.rework);
        expect(screen.getByTestId(`gate-${panel}-confirm`)).not.toHaveTextContent(/без ревью|without review/);
        expect(screen.queryByText(text.hint)).toBeNull();
        expect(screen.queryByRole('button', { name: panel === 'approve' ? text.startApprove : text.startRework })).toBeNull();
      });
    });
  });
  it.each([
    ['approve', 'review', 'Send for review', '/runtime/gates/gate-1/start-review'],
    ['rework', 'review', 'Send for review', '/runtime/gates/gate-1/start-review'],
    ['approve', 'direct', 'Approve', '/gates/gate-1/approve'],
    ['rework', 'direct', 'Send for rework', '/gates/gate-1/request-rework'],
  ])('%s %s choice sends the corresponding command', async (panel, kind, label, endpoint) => {
    review.permissions.can_start_review = true;
    const reads = vi.mocked(apiRequest).getMockImplementation()!;
    vi.mocked(apiRequest).mockImplementation(async (path, options) => {
      if (options?.method === 'POST') return { status: panel === 'approve' ? 'approved' : 'rework_requested' };
      return reads(path, options);
    });
    render(<GatePanel runId="run-1" gateId="gate-1" />);
    await openActions();
      fireEvent.click(await screen.findByTestId(`gate-${panel}-open`));
    if (panel === 'approve') {
      fireEvent.change(screen.getByTestId('gate-approve-comment'), { target: { value: 'decision note' } });
    } else {
      fireEvent.change(screen.getByTestId('gate-rework-instruction'), { target: { value: 'fix validation' } });
    }
    fireEvent.click(screen.getByRole('button', { name: label }));
    await waitFor(() => expect(vi.mocked(apiRequest).mock.calls.filter(([, options]) => options?.method === 'POST')).toHaveLength(1));
    const [path, options] = vi.mocked(apiRequest).mock.calls.find(([, options]) => options?.method === 'POST')!;
    expect(path).toBe(endpoint);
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
    fireEvent.click(await screen.findByRole('menuitem', { name: action === 'Rework' ? 'Send for rework' : action }));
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
    expect(await screen.findByRole('heading', { name: 'Approval participants' })).toBeInTheDocument();
    expect(screen.getByRole('img', { name: 'QA: Pending' })).toBeInTheDocument();
    expect(onResolved).not.toHaveBeenCalled();
    expect(screen.queryByTestId('workbench')).toBeNull();
    expect(vi.mocked(apiRequest).mock.calls.some(([p]) => p.endsWith('/changes'))).toBe(false);
    fireEvent.click(screen.getByRole('button', { name: 'Show diff' }));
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
    render(<GatePanel runId="run-1" gateId="gate-1" onResolved={onResolved} />);
    await openActions();
    fireEvent.click(await screen.findByRole('menuitem', { name: 'Approve' }));
    fireEvent.change(screen.getByTestId('gate-approve-comment'), { target: { value: 'keep this draft' } });
    fireEvent.click(screen.getByTestId('gate-approve-confirm'));
    await screen.findByText(/Review changed/);
    expect(screen.getByTestId('gate-approve-comment')).toHaveValue('keep this draft');
    expect(screen.getByTestId('gate-approve-confirm')).toBeDisabled();
    expect(onResolved).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole('button', { name: 'Reload current state' }));
    await waitFor(() => expect(screen.getByTestId('gate-approve-confirm')).toBeEnabled());
    fireEvent.click(screen.getByTestId('gate-approve-confirm'));
    await waitFor(() => expect(onResolved).toHaveBeenCalledTimes(1));
    const posts = vi.mocked(apiRequest).mock.calls.filter(([,o]) => o?.method === 'POST');
    expect(posts).toHaveLength(2);
    expect(posts[0]?.[1]?.headers).not.toEqual(posts[1]?.[1]?.headers);
    expect(JSON.parse(String(posts[1]?.[1]?.body))).toMatchObject({ comment: 'keep this draft', expected_gate_version: 9 });
  });
});
