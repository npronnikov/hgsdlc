import { describe, it, expect } from 'vitest';
import { prependOlderMessages, type ChatMessage, type ConversationSummary } from './messages';

const msg = (id: string): ChatMessage => ({ id, role: 'assistant', text: id });

describe('prependOlderMessages (LC-3 backward pagination)', () => {
  it('places the older page before the cached tail, both ascending', () => {
    const cached = [msg('m3'), msg('m4')];
    const older = [msg('m1'), msg('m2')];
    expect(prependOlderMessages(cached, older).map((m) => m.id)).toEqual(['m1', 'm2', 'm3', 'm4']);
  });

  it('dedupes boundary messages the cursor race re-delivered', () => {
    const cached = [msg('m2'), msg('m3')];
    const older = [msg('m1'), msg('m2')];
    expect(prependOlderMessages(cached, older).map((m) => m.id)).toEqual(['m1', 'm2', 'm3']);
  });

  it('empty older page and empty cache are no-ops', () => {
    const cached = [msg('m1')];
    expect(prependOlderMessages(cached, [])).toEqual(cached);
    expect(prependOlderMessages([], [msg('m0')]).map((m) => m.id)).toEqual(['m0']);
  });
});

describe('ConversationSummary.context_key', () => {
  it('optional + nullable: absent = legacy row, null = general/GATE chat, string = page binding', () => {
    const legacy: ConversationSummary = { id: 'c1', title: null, kind: 'ASSISTANT', updated_at: 't' };
    const gate: ConversationSummary = { id: 'c2', title: null, kind: 'GATE', updated_at: 't', context_key: null };
    const bound: ConversationSummary = { id: 'c3', title: null, kind: 'ASSISTANT', updated_at: 't', context_key: 'run:r-1' };
    expect(legacy.context_key).toBeUndefined();
    expect(gate.context_key).toBeNull();
    expect(bound.context_key).toBe('run:r-1');
  });
});
