import { act, renderHook, waitFor } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { apiRequest } from '@shared/api/request';
import { useGateReviewComments } from './useGateReviewComments';
import { activeReviewFixture, reviewFixture } from '../testing/reviewFixtures';
import { commentFixture, selectionContext } from '../testing/commentFixtures';
import type { GateReview } from '../model/reviewTypes';
vi.mock('@shared/api/request', () => ({ apiRequest: vi.fn() }));
let review: GateReview;
let saved: ReturnType<typeof commentFixture>[];
beforeEach(() => {
  review = activeReviewFixture(); saved = []; vi.mocked(apiRequest).mockReset();
  vi.mocked(apiRequest).mockImplementation(async (_path, opts) => opts?.method === 'POST' ? commentFixture() : saved);
});
async function setup() {
  const onSaved = vi.fn().mockResolvedValue(undefined);
  const onConflict = vi.fn().mockResolvedValue(undefined);
  const hook = renderHook(() => useGateReviewComments({ gateId: 'gate-1', enabled: true, review, canSend: true, onSaved, onConflict }));
  await waitFor(() => expect(hook.result.current.loading).toBe(false));
  act(() => { hook.result.current.open(selectionContext); hook.result.current.setBody('draft body'); });
  return { ...hook, onSaved, onConflict };
}
describe('immediate persisted review comments', () => {
  it('loads closed selected history without workspace or resolving callbacks', async () => {
    saved = [commentFixture()]; review = reviewFixture({ phase: 'APPROVED' });
    const { result } = await setup();
    expect(result.current.comments).toEqual(saved);
    expect(result.current.canCreate).toBe(false);
    expect(vi.mocked(apiRequest).mock.calls.every(([path]) => path.endsWith('/review-comments'))).toBe(true);
  });
  it('awaits server id, sends reviewer slot version, refreshes owner state and survives reload', async () => {
    let finish!: (value: ReturnType<typeof commentFixture>) => void;
    const { result, onSaved, unmount } = await setup();
    vi.mocked(apiRequest).mockImplementation(async (_path, opts) => opts?.method === 'POST'
      ? new Promise((resolve) => { finish = resolve; }) : saved);
    let operation!: Promise<boolean>;
    act(() => { operation = result.current.save(); });
    expect(result.current.comments).toEqual([]);
    const post = vi.mocked(apiRequest).mock.calls.find(([,opts]) => opts?.method === 'POST')!;
    const body = JSON.parse(String(post[1]?.body));
    expect(body).toMatchObject({ body: 'draft body',
      repository_alias: 'backend', file_path: 'src/a.ts', diff_side: 'BASE', selected_text: 'old' });
    expect(body).not.toHaveProperty('reviewer_role'); expect(body).not.toHaveProperty('expected_slot_version');
    expect(body.client_request_id).toMatch(/^[a-f0-9-]{36}$/);
    expect(post[1]?.headers).toEqual({ 'Idempotency-Key': body.client_request_id });
    saved = [commentFixture()];
    await act(async () => { finish(saved[0]!); await operation; });
    expect(result.current.comments).toHaveLength(1); expect(result.current.comments[0]?.id).toBe('server-1');
    expect(onSaved).toHaveBeenCalledTimes(1); expect(result.current.draft).toBeNull();
    unmount(); const reload = await setup(); expect(reload.result.current.comments).toEqual(saved);
  });
  it('omits reviewer role/version for assignee, even during review', async () => {
    review.permissions = reviewFixture().permissions;
    const { result } = await setup();
    await act(async () => { await result.current.save(); });
    const body = JSON.parse(String(vi.mocked(apiRequest).mock.calls.find(([,o]) => o?.method === 'POST')?.[1]?.body));
    expect(body).not.toHaveProperty('reviewer_role'); expect(body).not.toHaveProperty('expected_slot_version');
    expect(body).not.toHaveProperty('author_user_id'); expect(body).not.toHaveProperty('author_role');
  });
  it('freezes range and snippet across file switches and external context changes', async () => {
    const { result } = await setup();
    const next = { ...selectionContext, repositoryAlias: 'frontend', filePath: 'new.ts', selectedText: 'new' };
    act(() => result.current.open(next));
    expect(result.current.draft?.context).toEqual(selectionContext);
    await act(async () => { await result.current.save(); });
    expect(JSON.parse(String(vi.mocked(apiRequest).mock.calls.find(([,o]) => o?.method === 'POST')?.[1]?.body)))
      .toMatchObject({ repository_alias: 'backend', file_path: 'src/a.ts', selected_text: 'old' });
  });
  it('preserves drafts on409 and requires visible refresh before a fresh save', async () => {
    const { result, onConflict } = await setup();
    vi.mocked(apiRequest).mockImplementation(async (_path, opts) => {
      if (opts?.method === 'POST') throw Object.assign(new Error('stale slot'), { status: 409 }); return saved;
    });
    await act(async () => { await result.current.save(); });
    expect(result.current.draft?.body).toBe('draft body'); expect(result.current.comments).toEqual([]);
    expect(onConflict).toHaveBeenCalledTimes(1); expect(result.current.conflict).toBe(true);
    await act(async () => { await result.current.save(); });
    expect(vi.mocked(apiRequest).mock.calls.filter(([,o]) => o?.method === 'POST')).toHaveLength(1);
    await act(async () => { await result.current.refresh(); }); expect(result.current.conflict).toBe(false);
  });
  it('retries identical original UUID/body after lost response, final slot and gate closure without duplicates', async () => {
    const { result, rerender } = await setup(); let fail = true;
    vi.mocked(apiRequest).mockImplementation(async (_path, opts) => {
      if (opts?.method === 'POST') { if (fail) throw new TypeError('network'); return commentFixture(); }
      return saved;
    });
    await act(async () => { await result.current.save(); });
    expect(result.current.canRetry).toBe(true); expect(result.current.draft?.body).toBe('draft body');
    act(() => { result.current.setBody('edited after failure'); });
    review = activeReviewFixture({ phase: 'APPROVED' }); review.permissions.can_comment = false;
    saved = [commentFixture()]; rerender();
    await act(async () => { await result.current.refresh(); });
    fail = false; await act(async () => { await result.current.retry(); });
    const posts = vi.mocked(apiRequest).mock.calls.filter(([,o]) => o?.method === 'POST');
    expect(posts).toHaveLength(2); expect(posts[0]?.[1]).toEqual(posts[1]?.[1]);
    expect(result.current.comments).toHaveLength(1); expect(result.current.draft?.body).toBe('edited after failure');
    expect(result.current.canCreate).toBe(false);
  });
  it('allows discussion after own verdict using server permission', async () => {
    review.slots[0]!.status = 'APPROVED'; const { result } = await setup();
    expect(result.current.canCreate).toBe(true);
  });
  it.each(['unmount', 'selection'] as const)('ignores an original mutation response after %s and A-B-A lifetimes', async (mode) => {
    let finish!: (value: ReturnType<typeof commentFixture>) => void; const onSaved = vi.fn();
    const hook = renderHook(({ gateId }) => useGateReviewComments({ gateId, enabled: true, review, canSend: true, onSaved }), { initialProps: { gateId: 'gate-1' } });
    await waitFor(() => expect(hook.result.current.loading).toBe(false));
    act(() => { hook.result.current.open(selectionContext); hook.result.current.setBody('old draft'); });
    vi.mocked(apiRequest).mockImplementation(async (_path, opts) => opts?.method === 'POST' ? new Promise((resolve) => { finish = resolve; }) : []);
    let operation!: Promise<boolean>; act(() => { operation = hook.result.current.save(); });
    if (mode === 'unmount') hook.unmount(); else { hook.rerender({ gateId: 'gate-2' }); hook.rerender({ gateId: 'gate-1' }); }
    await act(async () => { finish(commentFixture()); await operation; });
    expect(onSaved).not.toHaveBeenCalled();
    if (mode === 'selection') { expect(hook.result.current.comments).toEqual([]); expect(hook.result.current.draft).toBeNull(); }
  });
  it.each(['AWAITING_ASSIGNEE_DECISION', 'AWAITING_FINAL_ASSIGNEE_DECISION'] as const)('uses server discussion rights in every open phase (%s)', async (phase) => {
    review.phase = phase;
    const { result } = await setup(); expect(result.current.canCreate).toBe(true);
  });
  it('does not silently send a reviewer request as assignee when its slot version is missing', async () => {
    review.permissions.reviewer_slot_version = null;
    const { result } = await setup(); expect(result.current.canCreate).toBe(true);
  });
  it.each([400, 403])('preserves a rejected draft for status%s without uncertain retry or successful entry', async (status) => {
    const { result } = await setup();
    vi.mocked(apiRequest).mockImplementation(async (_path, options) => {
      if (options?.method === 'POST') throw Object.assign(new Error('denied'), { status }); return [];
    });
    await act(async () => { await result.current.save(); });
    expect(result.current.canRetry).toBe(false); expect(result.current.comments).toEqual([]);
    expect(result.current.draft?.body).toBe('draft body'); expect(result.current.error?.message).toBe('denied');
  });
  it('preserves conflict guard when the visible comment refresh fails', async () => {
    const { result } = await setup();
    vi.mocked(apiRequest).mockImplementation(async (_path, options) => {
      throw Object.assign(new Error(options?.method === 'POST' ? 'stale' : 'read failed'), { status: options?.method === 'POST' ? 409 : 503 });
    });
    await act(async () => { await result.current.save(); });
    await act(async () => { await expect(result.current.refresh()).rejects.toThrow('read failed'); });
    expect(result.current.conflict).toBe(true); expect(result.current.canCreate).toBe(false);
    expect(result.current.draft?.body).toBe('draft body');
  });
  it('keeps server order and deduplicates same id, including identical timestamps', async () => {
    saved = [commentFixture({ id: 'b' }), commentFixture({ id: 'a' }), commentFixture({ id: 'b' })];
    const { result } = await setup(); expect(result.current.comments.map((comment) => comment.id)).toEqual(['a', 'b']);
  });
  it('orders Instants chronologically with missing fractions, nanosecond precision and equivalent-time id ties', async () => {
    saved = [
      commentFixture({ id: 'a-late', created_at: '2026-10-08T10:00:00.100000002Z' }),
      commentFixture({ id: 'z-early', created_at: '2026-10-08T10:00:00Z' }),
      commentFixture({ id: 'b-tie', created_at: '2026-10-08T10:00:00.1Z' }),
      commentFixture({ id: 'z-nano', created_at: '2026-10-08T10:00:00.100000001Z' }),
      commentFixture({ id: 'a-tie', created_at: '2026-10-08T10:00:00.100Z' }),
    ];
    const { result } = await setup();
    expect(result.current.comments.map((comment) => comment.id)).toEqual(['z-early', 'a-tie', 'b-tie', 'z-nano', 'a-late']);
    const receipt = commentFixture({ id: 'receipt', created_at: '2026-10-08T10:00:00.100000003Z' });
    vi.mocked(apiRequest).mockImplementation(async (_path, options) => options?.method === 'POST' ? receipt : saved);
    await act(async () => { await result.current.save(); await result.current.refresh(); });
    expect(result.current.comments.map((comment) => comment.id)).toEqual(['z-early', 'a-tie', 'b-tie', 'z-nano', 'a-late', 'receipt']);
  });
  it.each(['unmount', 'selection'] as const)('ignores modal refresh completion after %s across selection lifetimes', async (mode) => {
    let finish!: (value: boolean) => void;
    const onRefresh = vi.fn(() => new Promise<boolean>((resolve) => { finish = resolve; }));
    const hook = renderHook(({ gateId }) => useGateReviewComments({ gateId, enabled: true, review, canSend: true, onRefresh }), { initialProps: { gateId: 'gate-1' } });
    await waitFor(() => expect(hook.result.current.loading).toBe(false));
    act(() => { hook.result.current.open(selectionContext); hook.result.current.setBody('old draft'); });
    let operation!: Promise<boolean>;
    act(() => { operation = hook.result.current.refreshReview(); });
    expect(hook.result.current.refreshing).toBe(true);
    act(() => { hook.result.current.close(); });
    expect(hook.result.current.draft?.body).toBe('old draft');
    await expect(hook.result.current.refreshReview()).resolves.toBe(false);
    expect(onRefresh).toHaveBeenCalledTimes(1);
    expect(hook.result.current.canCreate).toBe(false);
    if (mode === 'unmount') hook.unmount(); else {
      hook.rerender({ gateId: 'gate-2' }); hook.rerender({ gateId: 'gate-1' });
      await waitFor(() => expect(hook.result.current.loading).toBe(false));
      act(() => { hook.result.current.open(selectionContext); hook.result.current.setBody('new draft'); });
    }
    await act(async () => { finish(false); expect(await operation).toBe(false); });
    if (mode === 'selection') {
      expect(hook.result.current.refreshFailed).toBe(false);
      expect(hook.result.current.refreshing).toBe(false);
      expect(hook.result.current.draft?.body).toBe('new draft');
    }
  });
  it('ignores stale selected GET responses across A-B-A and protects its newer history', async () => {
    const reads: Array<(comments: ReturnType<typeof commentFixture>[]) => void> = [];
    vi.mocked(apiRequest).mockImplementation(() => new Promise((resolve) => { reads.push(resolve); }));
    // Closed phase disables the polling scheduler, so exactly one GET belongs to each selection lifetime.
    review = reviewFixture({ phase: 'APPROVED' });
    const hook = renderHook(({ gateId }) => useGateReviewComments({ gateId, enabled: true, review, canSend: false }), { initialProps: { gateId: 'gate-1' } });
    hook.rerender({ gateId: 'gate-2' }); hook.rerender({ gateId: 'gate-1' });
    await act(async () => { reads[2]!([commentFixture({ id: 'new' })]); });
    await act(async () => { reads[0]!([commentFixture({ id: 'stale' })]); reads[1]!([commentFixture({ id: 'other' })]); });
    expect(hook.result.current.comments.map((comment) => comment.id)).toEqual(['new']);
  });

  it('does not continue list refresh after unmount while the saved-comment callback is pending', async () => {
    let finish!: () => void;
    const onSaved = vi.fn(() => new Promise<void>((resolve) => { finish = resolve; }));
    const hook = renderHook(() => useGateReviewComments({ gateId: 'gate-1', enabled: true, review, canSend: true, onSaved }));
    await waitFor(() => expect(hook.result.current.loading).toBe(false));
    act(() => { hook.result.current.open(selectionContext); hook.result.current.setBody('draft'); });
    let operation!: Promise<boolean>; act(() => { operation = hook.result.current.save(); });
    await waitFor(() => expect(onSaved).toHaveBeenCalledTimes(1));
    const reads = vi.mocked(apiRequest).mock.calls.filter(([,opts]) => opts?.method !== 'POST').length;
    hook.unmount();
    await act(async () => { finish(); expect(await operation).toBe(false); });
    expect(vi.mocked(apiRequest).mock.calls.filter(([,opts]) => opts?.method !== 'POST')).toHaveLength(reads);
  });

});

it('refreshes locally acknowledged root/reply names and retains missing acknowledgments and drafts', async () => {
  const root = commentFixture({ author_display_name: 'Before' });
  const reply = { id: 'mine', gate_id: 'gate-1', root_comment_id: 'server-1', author_user_id: 'author-id',
    author_username: 'original-login', author_display_name: 'Before', author_role: 'QA', body: 'answer',
    created_at: '2026-10-08T10:01:00Z', client_request_id: 'reply-key' };
  let postRoot = root; let postReply = reply;
  vi.mocked(apiRequest).mockImplementation(async (path, opts) => opts?.method === 'POST'
    ? (path.endsWith('/replies') ? postReply : postRoot) : saved);
  const { result } = await setup();
  await act(async () => { await result.current.save(); });
  act(() => result.current.setReplyBody('server-1', 'answer'));
  await act(async () => { await result.current.saveReply('server-1'); });
  postReply = { ...reply, id: 'local-reply', body: 'not in fetch', created_at: '2026-10-08T10:02:00Z' };
  act(() => result.current.setReplyBody('server-1', 'not in fetch'));
  await act(async () => { await result.current.saveReply('server-1'); });
  postRoot = commentFixture({ id: 'local-root', author_display_name: 'Before', created_at: '2026-10-08T10:03:00Z' });
  act(() => result.current.setGeneralBody('another message'));
  await act(async () => { await result.current.saveGeneral(); });
  act(() => {
    result.current.open(selectionContext); result.current.setBody('inline draft');
    result.current.setGeneralBody('general draft'); result.current.setReplyBody('server-1', 'reply draft');
  });
  saved = [{ ...root, author_display_name: 'После переименования', replies: [{ ...reply, author_display_name: 'После переименования' }] }];
  await act(async () => { await result.current.reload(); });
  expect(result.current.comments.map((message) => message.id)).toEqual(['server-1', 'local-root']);
  expect(result.current.comments[0]?.author_display_name).toBe('После переименования');
  expect(result.current.comments[0]?.replies?.map((message) => message.id)).toEqual(['mine', 'local-reply']);
  expect(result.current.comments[0]?.replies?.[0]?.author_display_name).toBe('После переименования');
  // A later lagging list must not resurrect stale metadata from the accepted cache.
  saved = [];
  await act(async () => { await result.current.reload(); });
  expect(result.current.comments[0]?.author_display_name).toBe('После переименования');
  expect(result.current.comments[0]?.replies?.[0]?.author_display_name).toBe('После переименования');
  expect(result.current.draft?.body).toBe('inline draft');
  expect(result.current.generalBody).toBe('general draft');
  expect(result.current.replyDrafts['server-1']).toBe('reply draft');
});

it.each(['root', 'reply'] as const)('retains GET attribution when a delayed %s acknowledgment carries an older name', async (kind) => {
  const root = commentFixture({ author_display_name: 'Before' });
  const oldReply = { id: 'existing', gate_id: 'gate-1', root_comment_id: 'server-1', author_user_id: 'author-id',
    author_username: 'original-login', author_display_name: 'Before', author_role: 'QA', body: 'existing',
    created_at: '2026-10-08T10:01:00Z', client_request_id: 'existing-key' };
  const receipt = { ...oldReply, id: 'pending', body: 'pending', created_at: '2026-10-08T10:02:00Z', client_request_id: 'pending-key' };
  saved = kind === 'reply' ? [{ ...root, replies: [oldReply] }] : [];
  const { result } = await setup();
  let finish!: (value: unknown) => void;
  vi.mocked(apiRequest).mockImplementation(async (_path, opts) => opts?.method === 'POST'
    ? new Promise((resolve) => { finish = resolve; }) : saved);
  if (kind === 'reply') act(() => result.current.setReplyBody('server-1', 'pending'));
  let operation!: Promise<boolean>;
  act(() => { operation = kind === 'reply' ? result.current.saveReply('server-1') : result.current.save(); });
  saved = [{ ...root, author_display_name: 'After', replies: kind === 'reply'
    ? [{ ...oldReply, author_display_name: 'After' }, { ...receipt, author_display_name: 'After' }] : [] }];
  await act(async () => { await result.current.reload(); });
  saved = []; // The follow-up list can lag behind previously observed accepted messages.
  await act(async () => { finish(kind === 'reply' ? receipt : root); await operation; });
  expect(result.current.comments[0]?.author_display_name).toBe('After');
  if (kind === 'reply') {
    expect(result.current.comments[0]?.replies?.map((reply) => reply.author_display_name)).toEqual(['After', 'After']);
  }
  await act(async () => { await result.current.reload(); });
  expect(result.current.comments[0]?.author_display_name).toBe('After');
  if (kind === 'reply') expect(result.current.comments[0]?.replies?.map((reply) => reply.author_display_name)).toEqual(['After', 'After']);
});

it('retains an uncertain reply separately from an edited draft until exact replay succeeds', async () => {
  saved = [commentFixture()]; const { result } = await setup();
  act(() => result.current.setReplyBody('server-1', 'answer'));
  vi.mocked(apiRequest).mockImplementation(async (_path, opts) => {
    if (opts?.method === 'POST') throw new TypeError('network'); return saved;
  });
  await act(async () => { await result.current.saveReply('server-1'); });
  act(() => {
    result.current.setReplyBody('other', 'another thread');
    result.current.setReplyBody('server-1', 'changed answer');
  });
  await act(async () => { expect(await result.current.saveReply('server-1')).toBe(false); });
  const posts = () => vi.mocked(apiRequest).mock.calls.filter(([,o]) => o?.method === 'POST');
  expect(posts()).toHaveLength(1);
  vi.mocked(apiRequest).mockImplementation(async (_path, opts) => opts?.method === 'POST'
    ? { id: 'reply-1', gate_id: 'gate-1', root_comment_id: 'server-1', author_user_id: 'u',
      author_username: 'qa', author_role: 'QA', body: 'answer', created_at: '2026-10-08T10:01:00Z', client_request_id: 'r' }
    : saved);
  await act(async () => { expect(await result.current.retryReply('server-1')).toBe(true); });
  expect(posts()[1]?.[1]).toEqual(posts()[0]?.[1]);
  expect(result.current.replyDrafts['server-1']).toBe('changed answer');
  expect(result.current.replyDrafts.other).toBe('another thread');
  expect(result.current.comments[0]?.replies?.[0]?.body).toBe('answer');
  await act(async () => { await result.current.saveReply('server-1'); });
  expect(JSON.parse(String(posts()[2]?.[1]?.body)).body).toBe('changed answer');
  expect(posts()[2]?.[1]?.headers).not.toEqual(posts()[0]?.[1]?.headers);
});

it('merges a saved reply with later replies from collaborators', async () => {
  saved = [commentFixture()]; const { result } = await setup();
  const reply = { id: 'mine', root_comment_id: 'server-1', body: 'answer', created_at: 'now' };
  vi.mocked(apiRequest).mockImplementation(async (_path, opts) => opts?.method === 'POST' ? reply : saved);
  act(() => result.current.setReplyBody('server-1', 'answer'));
  await act(async () => { await result.current.saveReply('server-1'); });
  saved = [{ ...commentFixture(), replies: [reply, { ...reply, id: 'theirs', body: 'later' }] }] as typeof saved;
  await act(async () => { await result.current.reload(); });
  expect(result.current.comments[0]?.replies?.map((message) => message.body)).toEqual(['answer', 'later']);
});

it('retains a conflicted reply until deliberate refresh and then uses a new request id', async () => {
  saved = [commentFixture()]; const { result, onConflict } = await setup();
  act(() => result.current.setReplyBody('server-1', 'answer'));
  vi.mocked(apiRequest).mockImplementation(async (_path, opts) => {
    if (opts?.method === 'POST') throw Object.assign(new Error('closed'), { status: 409 }); return saved;
  });
  await act(async () => { await result.current.saveReply('server-1'); });
  expect(result.current.replyDrafts['server-1']).toBe('answer'); expect(onConflict).toHaveBeenCalled();
  await act(async () => { await result.current.saveReply('server-1'); });
  expect(vi.mocked(apiRequest).mock.calls.filter(([,o]) => o?.method === 'POST')).toHaveLength(1);
  await act(async () => { await result.current.refresh(); await result.current.saveReply('server-1'); });
  await act(async () => { await result.current.saveReply('server-1'); });
  const posts = vi.mocked(apiRequest).mock.calls.filter(([,o]) => o?.method === 'POST');
  expect(posts).toHaveLength(2); expect(posts[0]?.[1]?.headers).not.toEqual(posts[1]?.[1]?.headers);
});
it('forbids new replies when discussion permission is absent', async () => {
  review.permissions.can_comment = false; const { result } = await setup();
  act(() => result.current.setReplyBody('server-1', 'answer'));
  await act(async () => { expect(await result.current.saveReply('server-1')).toBe(false); });
  expect(result.current.replyDrafts['server-1']).toBe('answer');
  expect(vi.mocked(apiRequest).mock.calls.some(([,o]) => o?.method === 'POST')).toBe(false);
});

it('keeps an exact uncertain replay separate from an edited closed-gate draft', async () => {
  saved = [commentFixture()]; const { result, rerender } = await setup();
  act(() => result.current.setReplyBody('server-1', 'original'));
  vi.mocked(apiRequest).mockImplementation(async (_path, opts) => { if (opts?.method === 'POST') throw new TypeError('network'); return saved; });
  await act(async () => { await result.current.saveReply('server-1'); });
  act(() => result.current.setReplyBody('server-1', 'edited'));
  review = activeReviewFixture({ phase: 'APPROVED' }); review.permissions.can_comment = false; rerender();
  expect(result.current.replyCanRetry['server-1']).toBe(true);
  await act(async () => { await result.current.retryReply('server-1'); });
  const posts = vi.mocked(apiRequest).mock.calls.filter(([,o]) => o?.method === 'POST');
  expect(posts[0]?.[1]).toEqual(posts[1]?.[1]);
  expect(result.current.replyDrafts['server-1']).toBe('edited');
});
it('sorts merged replies by nanosecond timestamp and id', async () => {
  const reply = { gate_id: 'gate-1', root_comment_id: 'server-1', author_user_id: 'u', author_username: 'u', author_role: 'QA', body: 'answer', client_request_id: 'r' };
  saved = [{ ...commentFixture(), replies: [{ ...reply, id: 'b', created_at: '2026-10-08T10:00:00.000000002Z' }, { ...reply, id: 'a', created_at: '2026-10-08T10:00:00.000000001Z' }] }];
  const { result } = await setup();
  expect(result.current.comments[0]?.replies?.map((message) => message.id)).toEqual(['a', 'b']);
});


describe('general discussion roots', () => {
  it('sends only body and request id without stealing the inline draft', async () => {
    const { result } = await setup();
    act(() => result.current.setGeneralBody('general question'));
    await act(async () => { await result.current.saveGeneral(); });
    const command = JSON.parse(String(vi.mocked(apiRequest).mock.calls.find(([, options]) => options?.method === 'POST')?.[1]?.body));
    expect(Object.keys(command).sort()).toEqual(['body', 'client_request_id']);
    expect(command.body).toBe('general question');
    expect(result.current.generalBody).toBe('');
    expect(result.current.generalSavedVersion).toBe(1);
    expect(result.current.draft?.body).toBe('draft body');
  });
  it('keeps general and code uncertain requests isolated and replays exact originals after closure', async () => {
    const { result, rerender } = await setup();
    vi.mocked(apiRequest).mockImplementation(async (_path, options) => {
      if (options?.method === 'POST') throw new TypeError('lost response');
      return [];
    });
    act(() => result.current.setGeneralBody('original general'));
    await act(async () => { await result.current.saveGeneral(); });
    expect(result.current.generalCanRetry).toBe(true);
    expect(result.current.error).toBeNull();
    await act(async () => { await result.current.save(); });
    expect(result.current.canRetry).toBe(true);
    act(() => { result.current.setGeneralBody('new general draft'); result.current.setBody('new inline draft'); });
    review = activeReviewFixture({ phase: 'APPROVED' }); rerender();
    expect(result.current.canCreateGeneral).toBe(false);
    vi.mocked(apiRequest).mockImplementation(async (_path, options) => options?.method === 'POST' ? commentFixture() : []);
    await act(async () => { await result.current.retryGeneral(); await result.current.retry(); });
    const posts = vi.mocked(apiRequest).mock.calls.filter(([, options]) => options?.method === 'POST');
    expect(posts[2]?.[1]).toEqual(posts[0]?.[1]);
    expect(posts[3]?.[1]).toEqual(posts[1]?.[1]);
    expect(result.current.generalBody).toBe('new general draft');
    expect(result.current.draft?.body).toBe('new inline draft');
  });
  it('retains a rejected general draft with visible error and blocks fresh commands after conflict', async () => {
    const { result } = await setup();
    act(() => result.current.setGeneralBody('retained'));
    vi.mocked(apiRequest).mockImplementation(async (_path, options) => {
      if (options?.method === 'POST') throw Object.assign(new Error('gate changed'), { status: 409 });
      return [];
    });
    await act(async () => { await result.current.saveGeneral(); });
    expect(result.current.generalBody).toBe('retained');
    expect(result.current.generalError?.message).toBe('gate changed');
    expect(result.current.generalCanRetry).toBe(false);
    expect(result.current.canCreateGeneral).toBe(false);
    await act(async () => { await result.current.refresh(); });
    expect(result.current.canCreateGeneral).toBe(true);
  });
});

it.each(['root', 'reply'] as const)('does not replay an uncertain %s under another actor session', async (kind) => {
  saved = [commentFixture()];
  const { result, rerender } = renderHook(({ actorId }) => useGateReviewComments({ gateId: 'gate-1',
    enabled: true, review, canSend: true, actorId }), { initialProps: { actorId: 'session-a' } });
  await waitFor(() => expect(result.current.loading).toBe(false));
  act(() => {
    if (kind === 'root') { result.current.open(selectionContext); result.current.setBody('old actor'); }
    else result.current.setReplyBody('server-1', 'old actor');
  });
  vi.mocked(apiRequest).mockImplementation(async (_path, options) => {
    if (options?.method === 'POST') throw new TypeError('uncertain response');
    return saved;
  });
  await act(async () => { if (kind === 'root') await result.current.save(); else await result.current.saveReply('server-1'); });
  rerender({ actorId: 'session-b' });
  await act(async () => { if (kind === 'root') await result.current.retry(); else await result.current.retryReply('server-1'); });
  expect(vi.mocked(apiRequest).mock.calls.filter(([, options]) => options?.method === 'POST')).toHaveLength(1);
  expect(result.current.canRetry).toBe(false);
  expect(result.current.replyCanRetry['server-1']).not.toBe(true);
});

it.each(['root', 'reply'] as const)('does not merge an old actor %s acknowledgment after session change', async (kind) => {
  saved = [commentFixture()];
  let finish!: (value: unknown) => void;
  const { result, rerender } = renderHook(({ actorId }) => useGateReviewComments({ gateId: 'gate-1',
    enabled: true, review, canSend: true, actorId }), { initialProps: { actorId: 'session-a' } });
  await waitFor(() => expect(result.current.loading).toBe(false));
  act(() => {
    if (kind === 'root') { result.current.open(selectionContext); result.current.setBody('old actor'); }
    else result.current.setReplyBody('server-1', 'old actor');
  });
  vi.mocked(apiRequest).mockImplementation(async (_path, options) => options?.method === 'POST'
    ? new Promise((resolve) => { finish = resolve; }) : saved);
  let operation!: Promise<boolean>;
  act(() => { operation = kind === 'root' ? result.current.save() : result.current.saveReply('server-1'); });
  rerender({ actorId: 'session-b' });
  await act(async () => { finish(kind === 'root' ? commentFixture({ id: 'late-old-actor' })
    : { id: 'late-old-actor', root_comment_id: 'server-1', body: 'old actor', created_at: 'now' }); await operation; });
  expect(result.current.comments.some((root) => root.id === 'late-old-actor'
    || root.replies?.some((reply) => reply.id === 'late-old-actor'))).toBe(false);
});
