import { act, renderHook, waitFor } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { apiRequest } from '@shared/api/request';
import { useGateReview } from './useGateReview';
import { activeReviewFixture, reviewFixture } from '../testing/reviewFixtures';
import type { GateReview } from '../model/reviewTypes';
vi.mock('@shared/api/request', () => ({ apiRequest: vi.fn() }));
let current: GateReview;
beforeEach(() => {
  current = reviewFixture();
  vi.mocked(apiRequest).mockReset();
  vi.mocked(apiRequest).mockImplementation(async (_path, opts) => opts?.method === 'POST' ? current : current);
});
async function setup(onResolved = vi.fn()) {
  const hook = renderHook(() => useGateReview({ gateId: 'gate-1', enabled: true, onResolved }));
  await waitFor(() => expect(hook.result.current.state).toBeTruthy());
  return { ...hook, onResolved };
}
describe('useGateReview', () => {
  it('loads selected non-current closed history without run/diff and without resolving', async () => {
    current = reviewFixture({ phase: 'APPROVED' });
    const { result, onResolved } = await setup();
    expect(result.current.state?.phase).toBe('APPROVED');
    expect(vi.mocked(apiRequest).mock.calls.every(([p]) => p === '/runtime/gates/gate-1/review')).toBe(true);
    expect(onResolved).not.toHaveBeenCalled();
  });
  it('starts review with initial verdict without resolving or interpreting acknowledgment as current GET', async () => {
    current.permissions.can_start_review = true;
    const { result, onResolved } = await setup();
    vi.mocked(apiRequest).mockImplementation(async (_path, opts) => {
      if (opts?.method === 'POST') { current = activeReviewFixture(); return reviewFixture(); }
      return current;
    });
    await act(async () => { await result.current.start('APPROVE', 'initial'); });
    expect(result.current.state?.phase).toBe('REVIEW_IN_PROGRESS');
    expect(onResolved).not.toHaveBeenCalled();
  });
  it('sends reviewer cycle version and role without assignee policies', async () => {
    current = activeReviewFixture();
    const { result, onResolved } = await setup();
    await act(async () => { await result.current.decide('REWORK', 'bug'); });
    const post = vi.mocked(apiRequest).mock.calls.find(([, o]) => o?.method === 'POST');
    expect(JSON.parse(String(post?.[1]?.body))).toMatchObject({ expected_cycle_version: '7', reviewer_role: 'QA', verdict: 'REWORK', comment: 'bug' });
    expect(onResolved).not.toHaveBeenCalled();
  });
  it('409 rereads state and comments, requires explicit refresh, never resubmits automatically', async () => {
    const refreshComments = vi.fn().mockResolvedValue(undefined);
    const { result } = renderHook(() => useGateReview({ gateId: 'gate-1', enabled: true, onRefreshComments: refreshComments }));
    await waitFor(() => expect(result.current.state).toBeTruthy());
    vi.mocked(apiRequest).mockImplementation(async (_path, opts) => {
      if (opts?.method === 'POST') { current = reviewFixture({ gate_version: 9 }); throw Object.assign(new Error('stale version'), { status: 409 }); }
      return current;
    });
    await act(async () => { await result.current.approve('draft'); });
    expect(result.current.state?.gate_version).toBe(9);
    expect(result.current.conflict).toBe(true);
    expect(refreshComments).toHaveBeenCalled();
    await act(async () => { await result.current.approve('draft'); });
    expect(vi.mocked(apiRequest).mock.calls.filter(([, o]) => o?.method === 'POST')).toHaveLength(1);
    await act(async () => { await result.current.refresh(); });
    expect(result.current.conflict).toBe(false);
  });
  it('explicit transport retry replays frozen body/UUID even after current version changes', async () => {
    const { result } = await setup();
    let fail = true;
    vi.mocked(apiRequest).mockImplementation(async (_path, opts) => {
      if (opts?.method === 'POST' && fail) throw new TypeError('network');
      return opts?.method === 'POST' ? { status: 'approved' } : current;
    });
    await act(async () => { await result.current.approve('original'); });
    expect(result.current.canRetry).toBe(true);
    current = reviewFixture({ gate_version: 42, phase: 'APPROVED' });
    await act(async () => { await result.current.refresh(); });
    fail = false;
    await act(async () => { await result.current.retry(); });
    const posts = vi.mocked(apiRequest).mock.calls.filter(([, o]) => o?.method === 'POST');
    expect(posts).toHaveLength(2);
    expect(posts[0]?.[1]).toEqual(posts[1]?.[1]);
    expect(JSON.parse(String(posts[1]?.[1]?.body))).toMatchObject({ expected_gate_version: 3, comment: 'original' });
  });
  it('last unanimous receipt only resolves after current GET confirms actual closure', async () => {
    current = activeReviewFixture();
    const { result, onResolved } = await setup();
    const ack = activeReviewFixture();
    ack.cycle!.status = 'COMPLETED_UNANIMOUS';
    vi.mocked(apiRequest).mockImplementation(async (_path, opts) => opts?.method === 'POST' ? ack : current);
    await act(async () => { await result.current.decide('APPROVE', 'yes'); });
    expect(onResolved).not.toHaveBeenCalled();
    current = activeReviewFixture({ phase: 'APPROVED' });
    await act(async () => { await result.current.refresh(); });
    expect(onResolved).not.toHaveBeenCalled();
  });
  it('own last unanimous command resolving current gate invokes callback once', async () => {
    current = activeReviewFixture();
    const { result, onResolved } = await setup();
    const ack = activeReviewFixture();
    ack.cycle!.status = 'COMPLETED_UNANIMOUS';
    vi.mocked(apiRequest).mockImplementation(async (_path, opts) => {
      if (opts?.method === 'POST') { current = activeReviewFixture({ phase: 'APPROVED' }); return ack; }
      return current;
    });
    await act(async () => { await result.current.decide('APPROVE', 'yes'); });
    expect(onResolved).toHaveBeenCalledTimes(1);
    await act(async () => { await result.current.refresh(); });
    expect(onResolved).toHaveBeenCalledTimes(1);
  });
  it('direct command without an actual final receipt never resolves', async () => {
    const { result, onResolved } = await setup();
    await act(async () => { await result.current.approve('ok'); });
    expect(onResolved).not.toHaveBeenCalled();
  });
  it('periodic refresh updates remote state without resolving', async () => {
    const { result, onResolved } = await setup();
    current = reviewFixture({ phase: 'APPROVED' });
    await waitFor(() => expect(result.current.state?.phase).toBe('APPROVED'), { timeout: 3500 });
    expect(onResolved).not.toHaveBeenCalled();
  });
  it('does not send unauthorized commands using old role-derived rights', async () => {
    current.permissions = { ...current.permissions, can_approve: false, can_rework: false, can_start_review: false };
    const { result } = await setup();
    await act(async () => { await result.current.approve('no'); await result.current.start('APPROVE', 'no'); });
    expect(vi.mocked(apiRequest).mock.calls.some(([, o]) => o?.method === 'POST')).toBe(false);
  });
});

it('does not let an old failed request overwrite a reselected gate command', async () => {
  let rejectOld: (error: Error) => void = () => {};
  let resolveNew: (value: unknown) => void = () => {};
  const oldRequest = new Promise<never>((_resolve, reject) => { rejectOld = reject; });
  const newRequest = new Promise((resolve) => { resolveNew = resolve; });
  let posts = 0;
  vi.mocked(apiRequest).mockImplementation(async (path, opts) => {
    if (opts?.method === 'POST') return ++posts === 1 ? oldRequest : newRequest;
    return reviewFixture({ gate_id: path.includes('other') ? 'other' : 'gate-1' });
  });
  const { result, rerender } = renderHook(({ id }) => useGateReview({ gateId: id, enabled: true }), { initialProps: { id: 'gate-1' } });
  await waitFor(() => expect(result.current.state?.gate_id).toBe('gate-1'));
  let original: Promise<boolean>;
  act(() => { original = result.current.approve('old'); });
  rerender({ id: 'other' });
  await waitFor(() => expect(result.current.state?.gate_id).toBe('other'));
  rerender({ id: 'gate-1' });
  await waitFor(() => expect(result.current.state?.gate_id).toBe('gate-1'));
  let next: Promise<boolean>;
  act(() => { next = result.current.approve('new'); });
  expect(result.current.submitting).toBe('approve');
  await act(async () => { rejectOld(new TypeError('network')); await original!; });
  expect(result.current.submitting).toBe('approve');
  expect(result.current.canRetry).toBe(false);
  await act(async () => { resolveNew({ status: 'approved' }); await next!; });
});

it.each(['start', 'decision', 'rework'] as const)('replays the original %s command with unchanged versions/policies/UUID', async (kind) => {
  current = kind === 'decision' ? activeReviewFixture() : reviewFixture();
  current.permissions.can_start_review = true;
  const { result } = await setup();
  let attempts = 0;
  vi.mocked(apiRequest).mockImplementation(async (_path, options) => {
    if (options?.method === 'POST' && attempts++ === 0) throw new TypeError('network');
    return current;
  });
  await act(async () => {
    if (kind === 'start') await result.current.start('REWORK', 'original', { instruction: 'fix', keep_changes: false, session_policy: 'new_session' });
    if (kind === 'decision') await result.current.decide('REWORK', 'original');
    if (kind === 'rework') await result.current.rework({ comment: 'original', instruction: 'fix', keepChanges: false, sessionPolicy: 'new_session' });
  });
  current = { ...current, gate_version: 100, cycle: current.cycle ? { ...current.cycle, version: 100 } : null };
  await act(async () => { await result.current.refresh(); await result.current.retry(); });
  const posts = vi.mocked(apiRequest).mock.calls.filter(([,o]) => o?.method === 'POST');
  expect(posts).toHaveLength(2);
  expect(posts[0]?.[1]).toEqual(posts[1]?.[1]);
});

it('keeps conflict guard and releases submitting when persisted comment refresh fails', async () => {
  const comments = vi.fn().mockRejectedValue(new Error('comments unavailable'));
  const { result } = renderHook(() => useGateReview({ gateId: 'gate-1', enabled: true, onRefreshComments: comments }));
  await waitFor(() => expect(result.current.state).toBeTruthy());
  vi.mocked(apiRequest).mockImplementation(async (_path, opts) => {
    if (opts?.method === 'POST') throw Object.assign(new Error('stale version'), { status: 409 });
    return current;
  });
  await act(async () => { expect(await result.current.approve('keep')).toBe(false); });
  expect(result.current.submitting).toBeNull();
  expect(result.current.conflict).toBe(true);
  expect(result.current.canSend).toBe(false);
  expect(result.current.error?.message).toBe('comments unavailable');
  await act(async () => { expect(await result.current.refresh()).toEqual(current); });
  expect(result.current.conflict).toBe(true);
  await act(async () => { expect(await result.current.refresh({ requireComments: true })).toBeNull(); });
  expect(result.current.conflict).toBe(true);
  comments.mockResolvedValue(undefined);
  await act(async () => { await result.current.refresh(); });
  expect(result.current.conflict).toBe(false);
});

it('does not navigate after its command completes following unmount', async () => {
  const onResolved = vi.fn();
  let complete: (value: unknown) => void = () => {};
  const pending = new Promise((resolve) => { complete = resolve; });
  const { result, unmount } = await setup(onResolved);
  vi.mocked(apiRequest).mockImplementation(async (_path, options) => options?.method === 'POST'
    ? pending : reviewFixture({ phase: 'APPROVED' }));
  let sent: Promise<boolean>;
  act(() => { sent = result.current.approve('own'); });
  unmount();
  await act(async () => { complete({ status: 'approved' }); await sent!; });
  expect(onResolved).not.toHaveBeenCalled();
});

it('does not invoke persisted-comment refresh for a superseded conflict read across A-B-A', async () => {
  const refreshComments = vi.fn().mockResolvedValue(undefined);
  const hook = renderHook(({ gateId }) => useGateReview({ gateId, enabled: true, onRefreshComments: refreshComments }), { initialProps: { gateId: 'gate-1' } });
  await waitFor(() => expect(hook.result.current.state).toBeTruthy());
  let finish!: (value: GateReview) => void;
  vi.mocked(apiRequest).mockImplementationOnce(() => new Promise((resolve) => { finish = resolve; }));
  let handling!: Promise<void>;
  act(() => { handling = hook.result.current.handleConflict(new Error('comment409')); });
  hook.rerender({ gateId: 'gate-2' }); hook.rerender({ gateId: 'gate-1' });
  await act(async () => { finish(current); await handling; });
  expect(refreshComments).not.toHaveBeenCalled();
});

it('keeps conflict when a superseded comments refresh explicitly reports no current result', async () => {
  const comments = vi.fn().mockResolvedValue(false);
  const hook = renderHook(() => useGateReview({ gateId: 'gate-1', enabled: true, onRefreshComments: comments }));
  await waitFor(() => expect(hook.result.current.state).toBeTruthy());
  await act(async () => { await hook.result.current.handleConflict(new Error('stale slot')); });
  await act(async () => { expect(await hook.result.current.refresh({ requireComments: true })).toBeNull(); });
  expect(hook.result.current.conflict).toBe(true);
  expect(hook.result.current.canSend).toBe(false);
});

it.each(['unmount', 'selection'] as const)('ignores explicit refresh callback completion after %s across A-B-A', async (mode) => {
  let finish!: () => void;
  const comments = vi.fn().mockResolvedValue(undefined);
  const hook = renderHook(({ gateId }) => useGateReview({ gateId, enabled: true, onRefreshComments: comments }), { initialProps: { gateId: 'gate-1' } });
  await waitFor(() => expect(hook.result.current.state).toBeTruthy());
  comments.mockImplementationOnce(() => new Promise<void>((resolve) => { finish = resolve; }));
  let operation!: ReturnType<typeof hook.result.current.refresh>;
  act(() => { operation = hook.result.current.refresh(); });
  await waitFor(() => expect(comments).toHaveBeenCalledTimes(1));
  if (mode === 'unmount') hook.unmount(); else {
    hook.rerender({ gateId: 'gate-2' }); hook.rerender({ gateId: 'gate-1' });
    await act(async () => { await hook.result.current.handleConflict(new Error('new lifetime conflict')); });
  }
  await act(async () => { finish(); expect(await operation).toBeNull(); });
  if (mode === 'selection') expect(hook.result.current.conflict).toBe(true);
});

it('late approval response cannot grant permissions to a different actor', async () => {
  let finish!: (value: GateReview) => void;
  const old = new Promise<GateReview>((resolve) => { finish = resolve; });
  let reads = 0;
  vi.mocked(apiRequest).mockImplementation(async () => ++reads === 1 ? old
    : activeReviewFixture());
  const { result, rerender } = renderHook(({ actorId }) => useGateReview({ gateId: 'gate-1',
    enabled: true, actorId }), { initialProps: { actorId: 'actor-a' } });
  await waitFor(() => expect(reads).toBe(1));
  rerender({ actorId: 'actor-b' });
  await waitFor(() => expect(result.current.state?.phase).toBe('REVIEW_IN_PROGRESS'));
  await act(async () => { finish(reviewFixture()); await old; });
  expect(result.current.permissions?.can_approve).toBe(false);
  expect(result.current.permissions?.can_review_decide).toBe(true);
});
