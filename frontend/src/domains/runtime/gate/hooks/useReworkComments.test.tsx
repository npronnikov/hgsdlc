import { act, renderHook } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { commentFixture, generalCommentFixture } from '../testing/commentFixtures';
import type { GateReviewReply } from '../model/commentTypes';
import { useReworkComments } from './useReworkComments';
import { composeCommentReworkInstruction, reworkBranchState } from '../model/reworkComments';
import { activeReviewFixture } from '../testing/reviewFixtures';

const reply = (id: string): GateReviewReply => ({ id, gate_id: 'gate-1', root_comment_id: 'root',
  author_user_id: 'u', author_username: 'reviewer', author_role: 'QA', body: `reply ${id}`,
  created_at: '2026-10-19T10:00:00Z', client_request_id: id });
const root = commentFixture({ id: 'root', body: 'root context', replies: [reply('one'), reply('two')] });

describe('rework comment selection', () => {
  it('keeps reason choices over polling independently of file choices and resets for another actor or gate', () => {
    const base = activeReviewFixture().slots[0]!;
    const slots = [{ ...base, id: 'reason', status: 'REWORK_REQUESTED' as const, decision_comment: 'Reviewer reason' }];
    const { result, rerender } = renderHook(({ actorId, gateId, reviewerSlots }) => useReworkComments({ comments: [root], actorId, gateId, reviewerSlots }),
      { initialProps: { actorId: 'owner', gateId: 'gate-1', reviewerSlots: slots } });
    expect(result.current.selectedReasonIds).toEqual(new Set(['reason']));
    act(() => result.current.toggleReason('reason', false));
    rerender({ actorId: 'owner', gateId: 'gate-1', reviewerSlots: slots.map(slot => ({ ...slot, reviewer_display_name: 'Current name' })) });
    expect(result.current.selectedReasonIds.size).toBe(0);
    expect(result.current.allSelected).toBe(true);
    act(() => { result.current.toggleAll(false); result.current.toggleReason('reason', true); });
    expect(result.current.selectedIds.size).toBe(0);
    expect(result.current.selectedReasonIds).toEqual(new Set(['reason']));
    act(() => result.current.toggleReason('reason', false));
    rerender({ actorId: 'other', gateId: 'gate-1', reviewerSlots: slots });
    expect(result.current.selectedReasonIds).toEqual(new Set(['reason']));
    act(() => result.current.toggleReason('reason', false));
    rerender({ actorId: 'other', gateId: 'gate-2', reviewerSlots: slots });
    expect(result.current.selectedReasonIds).toEqual(new Set(['reason']));
  });

  it('selects only valid code branches and supports whole branch and partial reply choices', () => {
    const { result } = renderHook(() => useReworkComments({ gateId: 'gate-1', actorId: 'owner',
      comments: [root, generalCommentFixture(), commentFixture({ id: 'invalid', file_path: null })] }));
    expect(result.current.comments.map((c) => c.id)).toEqual(['root']);
    expect([...result.current.selectedIds]).toEqual(['root', 'one', 'two']);
    act(() => result.current.toggle('one', false));
    expect(reworkBranchState(root, result.current.selectedIds)).toEqual({ checked: false, indeterminate: true });
    expect(result.current.selectedIds.has('root')).toBe(true);
    act(() => result.current.toggle('two', false));
    expect(result.current.selectedIds.size).toBe(0);
    act(() => result.current.toggle('root', true));
    expect(reworkBranchState(root, result.current.selectedIds)).toEqual({ checked: true, indeterminate: false });
    act(() => result.current.toggle('root', false));
    expect(result.current.selectedIds.size).toBe(0);
  });

  it('preserves excluded branches over polling and resets for actor or gate changes', () => {
    const singleton = commentFixture({ id: 'single' });
    const { result, rerender } = renderHook(({ comments, actorId, gateId }) => useReworkComments({ comments, actorId, gateId }),
      { initialProps: { comments: [root, singleton], actorId: 'owner', gateId: 'gate-1' } });
    act(() => result.current.toggleAll(false));
    rerender({ comments: [{ ...root, replies: [...root.replies!, reply('new')] }, singleton], actorId: 'owner', gateId: 'gate-1' });
    expect([...result.current.selectedIds]).toEqual([]);
    act(() => result.current.toggle('single', true));
    expect(result.current.selectedIds.has('single')).toBe(true);
    rerender({ comments: [root, singleton], actorId: 'other', gateId: 'gate-1' });
    expect(result.current.allSelected).toBe(true);
    act(() => result.current.toggleAll(false));
    rerender({ comments: [root, singleton], actorId: 'other', gateId: 'gate-2' });
    expect(result.current.allSelected).toBe(true);
  });

  it('keeps an excluded root out of the instruction when its first reply arrives', () => {
    const single: typeof root = { ...root, replies: [] };
    const { result, rerender } = renderHook(({ comments }) => useReworkComments({ comments, gateId: 'gate-1', actorId: 'owner' }),
      { initialProps: { comments: [single] } });
    act(() => result.current.toggle('root', false));
    rerender({ comments: [{ ...root, replies: [reply('first')] }] });
    expect(result.current.selectedIds.size).toBe(0);
    expect(composeCommentReworkInstruction('', result.current.comments, result.current.selectedIds)).toBe('');
    act(() => result.current.toggle('first', true));
    expect([...result.current.selectedIds]).toEqual(['root', 'first']);
    rerender({ comments: [{ ...root, replies: [reply('first'), reply('later')] }] });
    expect(reworkBranchState(result.current.comments[0]!, result.current.selectedIds)).toEqual({ checked: false, indeterminate: true });
    expect(result.current.selectedIds.has('later')).toBe(false);
    act(() => result.current.toggle('root', true));
    rerender({ comments: [{ ...root, replies: [reply('first'), reply('later'), reply('after-select')] }] });
    expect(result.current.allSelected).toBe(true);
  });

  it('composes manual text and selected replies with root context and code attribution', () => {
    const instruction = composeCommentReworkInstruction('  Manual instruction  ', [root, generalCommentFixture()], new Set(['root', 'two']));
    expect(instruction).toContain('Manual instruction');
    expect(instruction).toContain('backend/src/a.ts');
    expect(instruction).toContain('BASE');
    expect(instruction).toContain('L1:1–L1:4');
    expect(instruction).toContain('root context');
    expect(instruction).toContain('reply two');
    expect(instruction).not.toContain('reply one');
    expect(instruction).not.toContain('general topic');
    expect(composeCommentReworkInstruction('  ', [root], new Set())).toBe('');
  });
});
