import { act, fireEvent, render, screen } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { useEffect, useRef } from 'react';
import DiffViewer from './DiffViewer';
import { selectionContext } from '../../gate/testing/commentFixtures';
vi.mock('@shared/theme/ThemeContext', () => ({ useThemeMode: () => ({ isDark: false }) }));
const editors = vi.hoisted(() => {
  const make = (text: string) => ({
    text, context: undefined as undefined | ((event: { event: { posx: number; posy: number; preventDefault: () => void } }) => void),
    getSelection: () => ({ startLineNumber: 1, startColumn: 1, endLineNumber: 1, endColumn: 4, isEmpty: () => false }),
    getModel() { return { getValueInRange: () => this.text, isDisposed: () => false }; },
    onContextMenu(handler: never) { this.context = handler; return { dispose: () => { this.context = undefined; } }; },
    deltaDecorations: vi.fn((_old: string[], _next: unknown[]) => []), setSelection: vi.fn(), revealRangeInCenter: vi.fn(), focus: vi.fn(),
  });
  return { base: make('old'), head: make('new') };
});
vi.mock('@monaco-editor/react', () => ({
  __esModule: true,
  default: function MockEditor({ onMount }: { onMount: (editor: unknown) => void }) {
    const mount = useRef(onMount);
    useEffect(() => { mount.current(editors.head); }, []);
    return <div data-testid="source-editor" />;
  },
  DiffEditor: function MockDiffEditor({ onMount }: { onMount: (editor: unknown) => void }) {
    const mount = useRef(onMount);
    useEffect(() => { mount.current({ getOriginalEditor: () => editors.base, getModifiedEditor: () => editors.head }); }, []);
    return <div data-testid="diff-review" />;
  },
}));
beforeEach(() => {
  editors.base.text = 'old'; editors.head.text = 'new';
  editors.base.deltaDecorations.mockClear(); editors.head.deltaDecorations.mockClear();
  editors.base.setSelection.mockClear(); editors.head.setSelection.mockClear();
});
function contextClick(side: 'base' | 'head') {
  act(() => { editors[side].context?.({ event: { posx: 8, posy: 9, preventDefault: vi.fn() } }); });
}
const metadata = { repositoryAlias: 'backend', filePath: 'src/a.ts', baseSha: 'a'.repeat(40), headSha: 'b'.repeat(40) };
describe('Monaco exact review context', () => {
  it('captures BASE and HEAD from the actual originating Monaco model and selection', () => {
    const onContextMenu = vi.fn();
    render(<DiffViewer patch="p" originalContent="old" modifiedContent="new" revisionContext={metadata} onContextMenu={onContextMenu} />);
    contextClick('base'); contextClick('head');
    expect(onContextMenu.mock.calls[0]?.[0].selectionContext).toEqual(selectionContext);
    expect(onContextMenu.mock.calls[1]?.[0].selectionContext).toEqual({ ...selectionContext, diffSide: 'HEAD', selectedText: 'new' });
  });
  it('updates metadata after same-path repository/revision switches and disposes both side listeners', () => {
    const onContextMenu = vi.fn();
    const { rerender, unmount } = render(<DiffViewer patch="p" revisionContext={metadata} onContextMenu={onContextMenu} />);
    rerender(<DiffViewer patch="p" revisionContext={{ ...metadata, repositoryAlias: 'frontend', headSha: 'c'.repeat(40) }} onContextMenu={onContextMenu} />);
    contextClick('base');
    expect(onContextMenu.mock.calls[0]?.[0].selectionContext).toMatchObject({ repositoryAlias: 'frontend', headSha: 'c'.repeat(40) });
    unmount(); expect(editors.base.context).toBeUndefined(); expect(editors.head.context).toBeUndefined();
  });
  it('marks both sides only where saved complete context matches, including the actual model snippet', () => {
    const { rerender } = render(<DiffViewer patch="p" revisionContext={metadata} decorations={[
      { context: selectionContext, message: 'base note' },
      { context: { ...selectionContext, diffSide: 'HEAD', selectedText: 'new' }, message: 'head note' },
      { context: { ...selectionContext, repositoryAlias: 'frontend' }, message: 'other repo' },
    ]} />);
    expect(editors.base.deltaDecorations.mock.calls.at(-1)?.[1]).toHaveLength(1);
    expect(editors.head.deltaDecorations.mock.calls.at(-1)?.[1]).toHaveLength(1);
    editors.head.text = 'changed';
    rerender(<DiffViewer patch="p2" modifiedContent="changed" revisionContext={metadata} decorations={[{ context: { ...selectionContext, diffSide: 'HEAD', selectedText: 'new' } }]} />);
    expect(editors.head.deltaDecorations.mock.calls.at(-1)?.[1]).toHaveLength(0);
  });
  it('revalidates exact model context before jumping and refuses stale same-SHA text', () => {
    const head = { ...selectionContext, diffSide: 'HEAD' as const, selectedText: 'new' };
    const { rerender } = render(<DiffViewer patch="p" revisionContext={metadata} jumpTo={head} />);
    expect(editors.head.setSelection).toHaveBeenCalledWith(head.range);
    editors.head.setSelection.mockClear(); editors.head.text = 'changed';
    rerender(<DiffViewer patch="p" revisionContext={metadata} jumpTo={{ ...head }} />);
    expect(editors.head.setSelection).not.toHaveBeenCalled();
  });
  it('Source has HEAD context and never advertises a BASE jump', () => {
    const onContextMenu = vi.fn();
    render(<DiffViewer mode="file" content="new" revisionContext={metadata} onContextMenu={onContextMenu} jumpTo={selectionContext} />);
    contextClick('head'); expect(onContextMenu.mock.calls[0]?.[0].selectionContext.diffSide).toBe('HEAD');
    expect(editors.head.setSelection).not.toHaveBeenCalled();
    fireEvent.contextMenu(screen.getByTestId('source-editor'));
    expect(onContextMenu).toHaveBeenCalledTimes(1);
  });
});
