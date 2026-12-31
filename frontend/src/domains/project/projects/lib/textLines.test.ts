import { describe, expect, it, vi } from 'vitest';
import { countLines, createLineCounter, splitBreakSegments, type TextStyle } from './textLines';

const STYLE: TextStyle = { font: '13px monospace', letterSpacing: 0, lineHeight: 19.5 };
/** Моноширинный измеритель: 10px на символ. */
const monospace = vi.fn((text: string) => text.length * 10);

describe('countLines', () => {
  it('is zero for missing or blank text and one for a single word', () => {
    expect(countLines(null, STYLE, 100, monospace)).toBe(0);
    expect(countLines('   ', STYLE, 100, monospace)).toBe(0);
    expect(countLines('word', STYLE, 100, monospace)).toBe(1);
  });

  it('wraps a word when it no longer fits the current line and collapses extra spaces', () => {
    expect(countLines('aaaa bbbb cccc', STYLE, 90, monospace)).toBe(2);
    expect(countLines('aaaa bbbb cccc', STYLE, 100, monospace)).toBe(2);
    expect(countLines('aaaa bbbb cccc', STYLE, 140, monospace)).toBe(1);
    expect(countLines('aaaa   bbbb', STYLE, 90, monospace)).toBe(1);
  });

  it('keeps a word that cannot fit on a line of its own instead of dropping it', () => {
    expect(countLines('aaaaaaaaaaaaaaaaaaaa bbbb', STYLE, 50, monospace)).toBe(2);
  });

  it('allows a break after a hyphen or a slash followed by a letter, but not before a digit', () => {
    expect(splitBreakSegments('abcd-efgh ijkl')).toEqual(['abcd-', 'efgh ', 'ijkl']);
    expect(splitBreakSegments('and/or')).toEqual(['and/', 'or']);
    expect(splitBreakSegments('abcd-2 x-1 -')).toEqual(['abcd-2 ', 'x-1 ', '-']);
    expect(countLines('abcd-efgh ijkl', STYLE, 80, monospace)).toBe(3);
    expect(countLines('abcd-2 efgh', STYLE, 80, monospace)).toBe(2);
  });
});

describe('createLineCounter', () => {
  it('caches the count per text, style and width and clears on request', () => {
    monospace.mockClear();
    const counter = createLineCounter(monospace);

    // Первый отрезок строки не измеряется: помещаться нужно только следующим
    expect(counter.lines('aaaa bbbb', STYLE, 70)).toBe(2);
    expect(monospace).toHaveBeenCalledTimes(1);
    expect(counter.lines('aaaa bbbb', STYLE, 70)).toBe(2);
    expect(monospace).toHaveBeenCalledTimes(1);
    // Другая ширина и другой шрифт — другие ключи
    expect(counter.lines('aaaa bbbb', STYLE, 80)).toBe(2);
    expect(counter.lines('aaaa bbbb', { ...STYLE, font: '14px monospace' }, 80)).toBe(2);
    expect(monospace).toHaveBeenCalledTimes(3);

    counter.clear();
    expect(counter.lines('aaaa bbbb', STYLE, 70)).toBe(2);
    expect(monospace).toHaveBeenCalledTimes(4);
  });

  it('falls back to an approximate width when there is no canvas', () => {
    const counter = createLineCounter(null);

    expect(counter.lines('', STYLE, 100)).toBe(0);
    expect(counter.lines('short', STYLE, 1000)).toBe(1);
    expect(counter.lines('word '.repeat(200), { ...STYLE, font: '13px serif' }, 100)).toBeGreaterThan(1);
  });
});
