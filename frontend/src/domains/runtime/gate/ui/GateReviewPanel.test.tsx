import { render, screen, fireEvent, within } from '@testing-library/react';
import { useState } from 'react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { i18n } from '@shared/index';
import { GateReviewPanel } from './GateReviewPanel';
import { activeReviewFixture, reviewFixture } from '../testing/reviewFixtures';
import type { GateReview } from '../model/reviewTypes';
import type { UseGateReviewResult } from '../hooks/useGateReview';
function hook(state: GateReview): UseGateReviewResult {
  return { state, permissions: state.permissions, error: null, conflict: false, canRetry: false,
    loading: false, submitting: null, canSend: true, refresh: vi.fn(), handleConflict: vi.fn(),
    approve: vi.fn(), rework: vi.fn(), start: vi.fn(), decide: vi.fn(), retry: vi.fn() };
}
beforeEach(async () => { await i18n.changeLanguage('en'); });
describe('GateReviewPanel', () => {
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
    expect(within(people[0]!).getByText('Approved')).toBeInTheDocument();
    expect(screen.queryByText('Другой пользователь')).toBeNull();
  });
  it('participant popup lists names, roles and decisions as separate people rows', () => {
    const state = activeReviewFixture();
    Object.assign(state.cycle!, { initiated_by_display_name: 'Иван Петров' });
    Object.assign(state.slots[0]!, { reviewer_display_name: 'Анна Смирнова', status: 'REWORK_REQUESTED' });
    render(<GateReviewPanel display="participants" review={hook(state)} decisionComment="" onDecisionCommentChange={vi.fn()} />);
    expect(screen.getByRole('heading', { name: 'Approval participants' })).toBeInTheDocument();
    const people = within(screen.getByRole('list', { name: 'Approval participants' })).getAllByRole('listitem');
    expect(people).toHaveLength(2);
    expect(within(people[0]!).getByText('Иван Петров')).toBeInTheDocument();
    expect(within(people[0]!).getByText('PRODUCT_OWNER · assignee')).toBeInTheDocument();
    expect(within(people[0]!).getByText('Approved')).toBeInTheDocument();
    expect(within(people[1]!).getByText('Анна Смирнова')).toBeInTheDocument();
    expect(within(people[1]!).getByText('QA')).toBeInTheDocument();
    expect(within(people[1]!).getByText('Rework requested')).toBeInTheDocument();
  });
  it('shows the initial assignee and every configured reviewer before any slots exist', () => {
    const state = reviewFixture();
    const { rerender } = render(<GateReviewPanel review={hook(state)} reviewerRoles={['QA', 'SA']}
      decisionComment="" onDecisionCommentChange={vi.fn()} />);
    expect(screen.queryByText('Assignee decision')).toBeNull();
    expect(screen.getByRole('img', { name: 'PRODUCT_OWNER: In progress' })).toHaveAttribute('data-status', 'IN_PROGRESS');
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
    expect(screen.getByRole('img', { name: 'PRODUCT_OWNER: In progress' })).toBeInTheDocument();
    expect(screen.queryByText('Assignee decision')).toBeNull();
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
