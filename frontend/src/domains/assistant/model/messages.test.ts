import { describe, it, expect } from 'vitest';
import { prependOlderMessages, type ChatMessage } from './messages';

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
