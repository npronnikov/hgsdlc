import { act, renderHook, waitFor } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { apiRequest } from '@shared/api/request';
import { useGate } from './useGate';
import { activeReviewFixture, reviewFixture } from '../testing/reviewFixtures';
import { commentFixture, generalCommentFixture } from '../testing/commentFixtures';
import type { GateReviewComment } from '../model/commentTypes';

vi.mock('@shared/api/request', () => ({ apiRequest: vi.fn() }));
vi.mock('@shared/auth/AuthContext', () => ({ useAuth: () => ({ user: { id: 'owner', roles: ['PLATFORM_OPERATOR'] }, token: 'token', loading: false }) }));
vi.mock('@domains/runtime/code', () => ({ createGateCodeDataSource: () => ({}),
  matchesAnyEditablePath: () => false, matchesEditablePath: () => false, encodeBase64: (s: string) => btoa(s) }));
let comments: GateReviewComment[];
let review = reviewFixture();
beforeEach(() => {
  comments = [commentFixture({ id: 'root', body: 'root fix', replies: [{ id: 'reply', root_comment_id: 'root', gate_id: 'gate-1',
    author_user_id: 'qa', author_username: 'qa', author_role: 'QA', body: 'reply detail', created_at: 'now', client_request_id: 'reply' }, { id: 'omit-reply', root_comment_id: 'root', gate_id: 'gate-1',
    author_user_id: 'qa', author_username: 'qa', author_role: 'QA', body: 'omit this reply', created_at: 'now', client_request_id: 'omit-reply' }] }),
  commentFixture({ id: 'excluded', body: 'do not send' }), generalCommentFixture()];
  review = reviewFixture();
  review.permissions.can_start_review = true;
  vi.mocked(apiRequest).mockReset();
  vi.mocked(apiRequest).mockImplementation(async (path, opts) => {
    if (path === '/runtime/gates/gate-1/review-comments') return comments;
    if (path === '/runtime/gates/gate-1/review') return review;
    if (opts?.method === 'POST') return review;
    if (path === '/runs/run-1') return { run_id: 'run-1', status: 'waiting_gate', ai_session_mode: 'shared_run_session',
      current_gate: { gate_id: 'gate-1', run_id: 'run-1', gate_kind: 'human_approval', status: 'awaiting_assignee_decision', resource_version: 3, payload: {} } };
    if (path === '/gates/gate-1/changes') return { git_changes: [], git_summary: { files_changed: 0, added_lines: 0, removed_lines: 0 } };
    throw new Error(`Unexpected ${path}`);
  });
});
async function setup() {
  const hook = renderHook(() => useGate({ runId: 'run-1', gateId: 'gate-1' }));
  await waitFor(() => expect(hook.result.current.comments.comments).toHaveLength(3));
  return hook;
}
describe('useGate selected comment rework payloads', () => {
  it('submits only selected reviewer reasons and allows a selected reason without other instructions', async () => {
    review = activeReviewFixture({ phase: 'AWAITING_FINAL_ASSIGNEE_DECISION', permissions: { ...reviewFixture().permissions } });
    review.cycle!.status = 'RETURNED_TO_ASSIGNEE';
    const slot = review.slots[0]!;
    review.slots = [
      { ...slot, id: 'reason-keep', status: 'REWORK_REQUESTED', reviewer_display_name: 'Иван Петров', decision_comment: 'Fix reviewer validation' },
      { ...slot, id: 'reason-omit', reviewer_role: 'SA', status: 'REWORK_REQUESTED', decision_comment: 'Excluded reviewer reason' },
      { ...slot, id: 'approved', status: 'APPROVED', decision_comment: 'Approval remark' },
    ];
    const { result } = await setup();
    expect(result.current.reworkInstructionPreview).toContain('Fix reviewer validation');
    act(() => {
      result.current.reworkComments.toggleAll(false);
      result.current.reworkComments.toggleReason('reason-omit', false);
    });
    expect(result.current.reworkInstructionPreview).toBe('• Иван Петров (QA): Fix reviewer validation');
    expect(result.current.canSubmitRework).toBe(true);
    act(() => result.current.reworkComments.toggleReason('reason-keep', false));
    expect(result.current.canSubmitRework).toBe(false);
    act(() => result.current.reworkComments.toggleReason('reason-keep', true));
    await act(async () => { await result.current.requestRework(); });
    const post = vi.mocked(apiRequest).mock.calls.find(([, options]) => options?.method === 'POST');
    expect(JSON.parse(String(post?.[1]?.body))).toMatchObject({
      instruction: '• Иван Петров (QA): Fix reviewer validation', review_comments_included: true,
    });
  });

  it.each(['direct', 'start'] as const)('submits manual text and selected code branch through %s rework', async (kind) => {
    const { result } = await setup();
    act(() => { result.current.setReworkComment('old hidden decision comment'); result.current.setReworkInstruction('manual note'); result.current.reworkComments.toggle('excluded', false); result.current.reworkComments.toggle('omit-reply', false); });
    expect(result.current.reworkInstruction).toBe('manual note');
    const expected = result.current.reworkInstructionPreview;
    expect(expected).toContain('root fix'); expect(expected).toContain('reply detail');
    expect(expected).not.toContain('omit this reply'); expect(expected).toContain('backend/src/a.ts'); expect(expected).not.toContain('do not send'); expect(expected).not.toContain('general topic');
    await act(async () => { await (kind === 'direct' ? result.current.requestRework() : result.current.startReviewRework()); });
    const post = vi.mocked(apiRequest).mock.calls.find(([, options]) => options?.method === 'POST');
    const body = JSON.parse(String(post?.[1]?.body));
    expect(body.comment ?? '').toBe('');
    expect(kind === 'direct' ? body.instruction : body.rework.instruction).toBe(expected);
    expect(kind === 'direct' ? body.review_comments_included : body.rework.review_comments_included).toBe(true);
  });
  it('does not accept general or malformed code comments as an instruction', async () => {
    comments = [generalCommentFixture(), commentFixture({ id: 'invalid', file_path: null }), generalCommentFixture({ id: 'general-2' })];
    const { result } = await setup();
    expect(result.current.reworkInstructionPreview).toBe('');
    expect(result.current.canSubmitRework).toBe(false);
    await act(async () => { await result.current.startReviewRework(); await result.current.requestRework(); });
    expect(vi.mocked(apiRequest).mock.calls.filter(([, options]) => options?.method === 'POST')).toHaveLength(0);
  });
  it('allows comments alone, blocks an empty selection and retains choices after closing/reopening and refresh', async () => {
    const { result } = await setup();
    expect(result.current.canSubmitRework).toBe(true);
    act(() => { result.current.reworkComments.toggleAll(false); result.current.setActiveActionPanel('rework'); });
    expect(result.current.canSubmitRework).toBe(false);
    act(() => result.current.setActiveActionPanel(null));
    await act(async () => { await result.current.comments.reload(); });
    act(() => result.current.setActiveActionPanel('rework'));
    expect(result.current.reworkComments.selectedIds.size).toBe(0);
    await act(async () => { await result.current.startReviewRework(); await result.current.requestRework(); });
    expect(vi.mocked(apiRequest).mock.calls.filter(([, options]) => options?.method === 'POST')).toHaveLength(0);
    act(() => result.current.reworkComments.toggle('excluded', true));
    expect(result.current.canSubmitRework).toBe(true);
    await act(async () => { await result.current.requestRework(); });
    const post = vi.mocked(apiRequest).mock.calls.find(([, options]) => options?.method === 'POST');
    expect(JSON.parse(String(post?.[1]?.body)).instruction).toContain('do not send');
  });
});
