import { describe, expect, it } from 'vitest';

import { applyFlowDelta } from './applyFlowDelta';
import type { FlowEditDelta } from '@domains/assistant';

const BASE = ['id: f', 'title: T', 'nodes:', '  - id: a', '    type: ai', '  - id: b', '    type: terminal'].join('\n');
// 1:id  2:title  3:nodes  4:- id: a  5:type: ai  6:- id: b  7:type: terminal

function delta(over: Partial<FlowEditDelta>): FlowEditDelta {
  return { startLine: 1, content: '', baseLineCount: 7, ...over };
}

describe('applyFlowDelta', () => {
  it('replaces an inclusive line range with multi-line content', () => {
    const result = applyFlowDelta(BASE, delta({ startLine: 4, endLine: 5, content: '  - id: a\n    type: command' }));
    expect(result).toEqual({
      ok: true,
      text: ['id: f', 'title: T', 'nodes:', '  - id: a', '    type: command', '  - id: b', '    type: terminal'].join('\n'),
    });
  });

  it('inserts before startLine when endLine is omitted', () => {
    const result = applyFlowDelta(BASE, delta({ startLine: 3, content: 'description: added' }));
    expect(result.ok).toBe(true);
    if (result.ok) {
      expect(result.text.split('\n')).toEqual(['id: f', 'title: T', 'description: added', 'nodes:', '  - id: a', '    type: ai', '  - id: b', '    type: terminal']);
    }
  });

  it('inserts at the very top (startLine 1, no endLine)', () => {
    const result = applyFlowDelta(BASE, delta({ startLine: 1, content: '# header' }));
    expect(result.ok).toBe(true);
    if (result.ok) expect(result.text.startsWith('# header\nid: f')).toBe(true);
  });

  it('treats the explicit empty range endLine 0 at startLine 1 as insertion', () => {
    const result = applyFlowDelta(BASE, delta({ startLine: 1, endLine: 0, content: '# header' }));
    expect(result.ok).toBe(true);
    if (result.ok) expect(result.text.startsWith('# header\nid: f')).toBe(true);
  });

  it('appends after the last line (startLine = length + 1)', () => {
    const result = applyFlowDelta(BASE, delta({ startLine: 8, content: '# footer' }));
    expect(result.ok).toBe(true);
    if (result.ok) expect(result.text.endsWith('    type: terminal\n# footer')).toBe(true);
  });

  it('deletes a range when content is empty', () => {
    const result = applyFlowDelta(BASE, delta({ startLine: 6, endLine: 7, content: '' }));
    expect(result.ok).toBe(true);
    if (result.ok) {
      expect(result.text.split('\n')).toEqual(['id: f', 'title: T', 'nodes:', '  - id: a', '    type: ai']);
    }
  });

  it('strips one trailing newline from content', () => {
    const result = applyFlowDelta(BASE, delta({ startLine: 2, endLine: 2, content: 'title: X\n' }));
    expect(result.ok).toBe(true);
    if (result.ok) expect(result.text.split('\n')).toEqual(['id: f', 'title: X', 'nodes:', '  - id: a', '    type: ai', '  - id: b', '    type: terminal']);
  });

  it('treats a terminating newline as not-a-line and normalizes CRLF', () => {
    const trailing = applyFlowDelta('a: 1\nb: 2\n', delta({ startLine: 3, content: 'c: 3', baseLineCount: 2 }));
    expect(trailing).toEqual({ ok: true, text: 'a: 1\nb: 2\nc: 3' });

    const crlf = applyFlowDelta('a: 1\r\nb: 2', delta({ startLine: 2, endLine: 2, content: 'b: two', baseLineCount: 2 }));
    expect(crlf).toEqual({ ok: true, text: 'a: 1\nb: two' });
  });

  it('refuses the apply when the base line count no longer matches', () => {
    const result = applyFlowDelta(BASE, delta({ startLine: 1, baseLineCount: 6 }));
    expect(result).toEqual({ ok: false, reason: 'stale-base' });
  });

  it('refuses out-of-bounds ranges', () => {
    expect(applyFlowDelta(BASE, delta({ startLine: 0 }))).toEqual({ ok: false, reason: 'bad-range' });
    expect(applyFlowDelta(BASE, delta({ startLine: 9 }))).toEqual({ ok: false, reason: 'bad-range' });
    expect(applyFlowDelta(BASE, delta({ startLine: 2, endLine: 8 }))).toEqual({ ok: false, reason: 'bad-range' });
    expect(applyFlowDelta(BASE, delta({ startLine: 4, endLine: 2 }))).toEqual({ ok: false, reason: 'bad-range' });
  });
});
