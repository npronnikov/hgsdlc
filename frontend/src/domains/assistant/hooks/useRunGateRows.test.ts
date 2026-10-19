import { describe, it, expect } from 'vitest';
import type { RunGateSummary } from '../api';
import { buildGateRows, isGateOpenForChat } from './useRunGateRows';

const gate = (over: Partial<RunGateSummary>): RunGateSummary => ({
  gate_id: 'g-1',
  node_id: 'review-change',
  gate_kind: 'human_approval',
  status: 'awaiting_assignee_decision',
  chat_conversation_id: null,
  chat_title: null,
  ...over,
});

describe('buildGateRows (pure)', () => {
  it('lists gates with a live conversation plus the current gate as a virtual row', () => {
    const rows = buildGateRows(
      [
        gate({ gate_id: 'g-closed-no-chat', status: 'approved' }),
        gate({ gate_id: 'g-closed-chat', status: 'approved', chat_conversation_id: 'c-1', chat_title: 'Review snapshot changes.' }),
        gate({ gate_id: 'g-live', status: 'awaiting_assignee_decision' }),
      ],
      'g-live',
    );
    expect(rows.map((r) => r.gateId)).toEqual(['g-closed-chat', 'g-live']);
    expect(rows[0]).toMatchObject({ label: 'Review snapshot changes.', conversationId: 'c-1', status: 'approved' });
    expect(rows[1]).toMatchObject({ label: 'review-change', conversationId: null });
  });

  it('virtual row falls back to node_id when there is no chat_title', () => {
    const rows = buildGateRows([gate({ gate_id: 'g-live', chat_title: null })], 'g-live');
    expect(rows[0]?.label).toBe('review-change');
  });

  it('current gate missing from the list still gets an optimistically open row', () => {
    const rows = buildGateRows([], 'g-unknown');
    expect(rows).toEqual([{ gateId: 'g-unknown', label: 'g-unknown', status: 'awaiting_input', conversationId: null }]);
    expect(isGateOpenForChat(rows[0]?.status)).toBe(true);
  });

  it('no current gate -> only conversation-backed rows', () => {
    const rows = buildGateRows([gate({}), gate({ gate_id: 'g-2', chat_conversation_id: 'c-2' })], null);
    expect(rows.map((r) => r.gateId)).toEqual(['g-2']);
  });
});

describe('isGateOpenForChat (pure)', () => {
  it('accepts input, all approval phases and takeover statuses in wire casing', () => {
    expect(isGateOpenForChat('awaiting_input')).toBe(true);
    expect(isGateOpenForChat('AWAITING_ASSIGNEE_DECISION')).toBe(true);
    expect(isGateOpenForChat('review_in_progress')).toBe(true);
    expect(isGateOpenForChat('awaiting_final_assignee_decision')).toBe(true);
    expect(isGateOpenForChat('awaiting_decision')).toBe(false);
    expect(isGateOpenForChat('takeover_in_progress')).toBe(true);
    expect(isGateOpenForChat('failed_validation')).toBe(true);
  });

  it('rejects closed/terminal gates and unknown statuses', () => {
    expect(isGateOpenForChat('approved')).toBe(false);
    expect(isGateOpenForChat('rework_requested')).toBe(false);
    expect(isGateOpenForChat('cancelled')).toBe(false);
    expect(isGateOpenForChat('submitted')).toBe(false);
    expect(isGateOpenForChat('')).toBe(false);
    expect(isGateOpenForChat(null)).toBe(false);
  });
});
