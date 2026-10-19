import { describe, expect, it } from 'vitest';
import { matchesSelection, textInRange } from './selectionContext';
import { selectionContext } from '../../gate/testing/commentFixtures';
describe('saved range and snippet matching', () => {
  it('extracts a multiline selection with the same columns and EOL as its source', () => {
    const range = { startLineNumber: 1, startColumn: 2, endLineNumber: 2, endColumn: 3 };
    expect(textInRange('first\nsecond', range)).toBe('irst\nse');
    expect(textInRange('first\r\nsecond', range)).toBe('irst\r\nse');
  });
  it.each([
    { startLineNumber: 0 }, { startColumn: -1 }, { endLineNumber: 2 }, { endColumn: 5 },
    { endColumn: 1 }, { startLineNumber: 2, endLineNumber: 1 },
  ])('rejects invalid or changed bounds rather than clamping onto current content (%j)', (range) => {
    expect(textInRange('old', { ...selectionContext.range, ...range })).toBeNull();
  });
  it('rejects a different snippet at the same working-tree HEAD commit and range', () => {
    const selection = { ...selectionContext, diffSide: 'HEAD' as const };
    const context = { ...selectionContext, originalContent: 'old', modifiedContent: 'new', visibleSides: ['HEAD' as const] };
    expect(matchesSelection(selection, context)).toBe(false);
    expect(matchesSelection(selection, { ...context, modifiedContent: 'old' })).toBe(true);
  });
});
