import { createContext, useContext, useEffect, useLayoutEffect, useRef, useState } from 'react';
import { act, fireEvent, render, screen } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import DiffViewer from './DiffViewer';
import type { CodeSelectionContext } from '../model/types';
vi.mock('@shared/index', () => ({ useThemeMode: () => ({ isDark: false }), configureMonacoThemes: () => {}, getMonacoThemeName: () => 'vs' }));
const harness = vi.hoisted(() => {
  const make = (text: string) => ({
    text, host: null as HTMLDivElement | null, zones: new Map<string, { afterLineNumber: number; heightInPx?: number; domNode: HTMLElement }>(),
    modelHandlers: new Set<() => void>(), contentHandlers: new Set<() => void>(), layouts: [] as number[],
    getModel() { return { isDisposed: () => false, validateRange: (range: unknown) => range, getValueInRange: () => this.text }; },
    deltaDecorations: vi.fn((_old: unknown[], _next: unknown[]) => []),
    onDidChangeModel(handler: () => void) { this.modelHandlers.add(handler); return { dispose: () => this.modelHandlers.delete(handler) }; },
    onDidChangeModelContent(handler: () => void) { this.contentHandlers.add(handler); return { dispose: () => this.contentHandlers.delete(handler) }; },
    changeViewZones(callback: (accessor: unknown) => void) {
      callback({ addZone: (zone: { afterLineNumber: number; domNode: HTMLElement }) => { const id = String(Math.random()); this.zones.set(id, zone); this.host?.appendChild(zone.domNode); return id; },
        removeZone: (id: string) => { this.zones.get(id)?.domNode.remove(); this.zones.delete(id); },
        layoutZone: (id: string) => { this.layouts.push(this.zones.get(id)?.heightInPx ?? 0); } });
    },
  });
  return { base: make('old'), head: make('new'), lineChanges: [{ originalStartLineNumber: 1, originalEndLineNumber: 1, modifiedStartLineNumber: 1, modifiedEndLineNumber: 1 }], observers: [] as Array<{ callback: ResizeObserverCallback; disconnect: ReturnType<typeof vi.fn> }> };
});
vi.mock('@monaco-editor/react', () => ({
  default: function MockEditor({ onMount }: { onMount: (editor: unknown) => void }) {
    const host = useRef<HTMLDivElement>(null);
    const mount = useRef(onMount);
    useEffect(() => { harness.head.host = host.current; mount.current(harness.head); }, []);
    return <div ref={host} className="view-zones" aria-hidden="true" data-testid="head" />;
  },
  DiffEditor: function MockDiffEditor({ onMount }: { onMount: (editor: unknown) => void }) {
    const base = useRef<HTMLDivElement>(null); const head = useRef<HTMLDivElement>(null);
    const mount = useRef(onMount);
    useEffect(() => { harness.base.host = base.current; harness.head.host = head.current;
      mount.current({ getOriginalEditor: () => harness.base, getModifiedEditor: () => harness.head, getLineChanges: () => harness.lineChanges }); }, []);
    return <><div ref={base} className="view-zones" aria-hidden="true" data-testid="base" /><div ref={head} className="view-zones" aria-hidden="true" data-testid="head" /></>;
  },
}));
const context: CodeSelectionContext = { repositoryAlias: 'backend', filePath: 'src/a.ts', baseSha: 'a', headSha: 'b', diffSide: 'BASE',
  selectedText: 'old', range: { startLineNumber: 1, startColumn: 1, endLineNumber: 1, endColumn: 4 } };
const ProviderContext = createContext('missing');
function Thread() { return <button>{useContext(ProviderContext)}</button>; }
function StatefulThread() {
  const [expanded, setExpanded] = useState(false);
  return <><button onClick={() => setExpanded(true)}>Expand</button>{expanded && <input aria-label="Reply" defaultValue="" />}</>;
}
const defaults = { patch: 'patch', originalContent: 'old', modifiedContent: 'new', revisionContext: context };
beforeEach(() => {
  harness.base.text = 'old'; harness.head.text = 'new'; harness.observers = [];
  harness.lineChanges = [{ originalStartLineNumber: 1, originalEndLineNumber: 1, modifiedStartLineNumber: 1, modifiedEndLineNumber: 1 }];
  for (const editor of [harness.base, harness.head]) { editor.zones.clear(); editor.layouts = []; editor.deltaDecorations.mockClear(); }
  vi.stubGlobal('ResizeObserver', class {
    disconnect = vi.fn(); observe = vi.fn();
    constructor(callback: ResizeObserverCallback) { harness.observers.push({ callback, disconnect: this.disconnect }); }
  });
});
describe('inline code threads', () => {
  it('keeps thread pointer presses out of Monaco code hit testing', () => {
    render(<DiffViewer {...defaults} inlineThreads={[{ id: 'reply', context, content: <input aria-label="Reply pointer" /> }]} />);
    const mouse = vi.fn(); const pointer = vi.fn();
    screen.getByTestId('base').addEventListener('mousedown', mouse);
    screen.getByTestId('base').addEventListener('pointerdown', pointer);
    fireEvent.mouseDown(screen.getByRole('textbox', { name: 'Reply pointer' }));
    fireEvent.pointerDown(screen.getByRole('textbox', { name: 'Reply pointer' }));
    expect(mouse).not.toHaveBeenCalled();
    expect(pointer).not.toHaveBeenCalled();
  });
  it('keeps the reply context menu separate from the code selection context menu', () => {
    const onContextMenu = vi.fn();
    render(<DiffViewer {...defaults} onContextMenu={onContextMenu} inlineThreads={[
      { id: 'reply', context, content: <input aria-label="Reply menu" /> },
    ]} />);
    fireEvent.contextMenu(screen.getByRole('textbox', { name: 'Reply menu' }));
    expect(onContextMenu).not.toHaveBeenCalled();
    fireEvent.contextMenu(screen.getByTestId('head'));
    expect(onContextMenu).toHaveBeenCalledOnce();
  });
  it('commits current controlled thread content with the parent without restoring a stale reply value', () => {
    const commits: Array<{ body: string; displayed: string | null | undefined }> = [];
    function ControlledThread() {
      const [body, setBody] = useState('');
      useLayoutEffect(() => {
        commits.push({ body, displayed: document.querySelector('[data-reply-preview]')?.textContent });
      }, [body]);
      return <DiffViewer {...defaults} inlineThreads={[{ id: 'controlled', context, content: <>
        <input aria-label="Controlled reply" value={body} onChange={event => setBody(event.target.value)} />
        <span data-reply-preview>{body}</span>
      </> }]} />;
    }
    render(<ControlledThread />);
    fireEvent.change(screen.getByRole('textbox', { name: 'Controlled reply' }), { target: { value: 'Reply with spaces' } });
    expect(commits.at(-1)).toEqual({ body: 'Reply with spaces', displayed: 'Reply with spaces' });
  });
  it('renders provider-connected React content below the selected line on each actual side without markers', () => {
    render(<ProviderContext.Provider value="Reply in context"><DiffViewer {...defaults} inlineThreads={[
      { id: 'base', context, content: <Thread /> },
      { id: 'head', context: { ...context, diffSide: 'HEAD', selectedText: 'new' }, content: <p>Head discussion</p> },
    ]} /></ProviderContext.Provider>);
    expect(screen.getByTestId('base')).toContainElement(screen.getByRole('button', { name: 'Reply in context' }));
    expect(screen.getByTestId('head')).toContainElement(screen.getByText('Head discussion'));
    expect([...harness.base.zones.values()][0]?.afterLineNumber).toBe(1);
    expect(harness.base.deltaDecorations.mock.calls.at(-1)?.[1] ?? []).toHaveLength(0);
  });
  it('preserves expanded threads and reply drafts through polling and new thread data', () => {
    const { rerender } = render(<DiffViewer {...defaults} inlineThreads={[{ id: 'base', context, content: <StatefulThread /> }]} />);
    fireEvent.click(screen.getByRole('button', { name: 'Expand' }));
    fireEvent.change(screen.getByRole('textbox', { name: 'Reply' }), { target: { value: 'Draft reply' } });
    rerender(<DiffViewer {...defaults} viewVersion={1} inlineThreads={[{ id: 'base', context: { ...context }, content: <StatefulThread /> }]} />);
    expect(screen.getByRole('textbox', { name: 'Reply' })).toHaveValue('Draft reply');
  });
  it('keeps BASE discussions visible in inline diff by mapping their validated line to the visible editor', () => {
    render(<DiffViewer {...defaults} diffMode="inline" inlineThreads={[{ id: 'base', context, content: 'Original discussion' }]} />);
    expect(screen.getByTestId('head')).toContainElement(screen.getByText('Original discussion'));
    expect(harness.base.zones.size).toBe(0);
    expect([...harness.head.zones.values()][0]?.afterLineNumber).toBe(1);
  });
  it('identifies exact original snippets instead of implying a new-line anchor for inline replacement hunks', () => {
    harness.lineChanges = [{ originalStartLineNumber: 1, originalEndLineNumber: 2, modifiedStartLineNumber: 1, modifiedEndLineNumber: 3 }];
    const second = { ...context, range: { ...context.range, startLineNumber: 2, endLineNumber: 2 } };
    const threads = [
      { id: 'first', context, content: 'First original discussion' },
      { id: 'second', context: second, content: 'Second original discussion' },
    ];
    const { rerender } = render(<DiffViewer {...defaults} diffMode="inline" inlineThreads={threads} />);
    expect(screen.getByRole('figure', { name: 'BASE · 1–1' })).toHaveTextContent('old');
    expect(screen.getByRole('figure', { name: 'BASE · 2–2' })).toHaveTextContent('old');
    expect([...harness.head.zones.values()].map(zone => zone.afterLineNumber)).toEqual([3, 3]);
    rerender(<DiffViewer {...defaults} inlineThreads={threads} />);
    expect([...harness.base.zones.values()].map(zone => zone.afterLineNumber)).toEqual([1, 2]);
    expect(screen.queryByRole('figure')).not.toBeInTheDocument();
  });
  it('refuses stale revision, other repository, and changed snippet anchors', () => {
    render(<DiffViewer {...defaults} inlineThreads={[
      { id: 'revision', context: { ...context, headSha: 'stale' }, content: 'Stale revision' },
      { id: 'repo', context: { ...context, repositoryAlias: 'frontend' }, content: 'Other repo' },
      { id: 'text', context: { ...context, selectedText: 'wrong' }, content: 'Changed snippet' },
    ]} />);
    expect(harness.base.zones.size).toBe(0); expect(screen.queryByText('Stale revision')).not.toBeInTheDocument();
  });
  it('resizes to expanded content and removes zones and observers when switching to patch', () => {
    const props = { ...defaults, inlineThreads: [{ id: 'base', context, content: <p>Discussion</p> }] };
    const { rerender, unmount } = render(<DiffViewer {...props} />);
    const node = screen.getByText('Discussion').closest('.code-inline-thread-content')!;
    vi.spyOn(node, 'getBoundingClientRect').mockReturnValue({ height: 220 } as DOMRect);
    act(() => harness.observers.at(-1)!.callback([], {} as ResizeObserver));
    expect(harness.base.layouts.at(-1)).toBeGreaterThanOrEqual(220);
    rerender(<DiffViewer {...props} diffMode="patch" />);
    expect(harness.base.zones.size).toBe(0); expect(screen.queryByText('Discussion')).not.toBeInTheDocument();
    expect(harness.observers.every(observer => observer.disconnect.mock.calls.length > 0)).toBe(true);
    unmount(); expect(harness.base.modelHandlers.size).toBe(0);
  });
  it('unmounts portal content when a file switch removes its only available side', () => {
    const disposed = vi.fn();
    function Content() { useEffect(() => disposed, []); return <span>BASE lifecycle</span>; }
    const props = { ...defaults, inlineThreads: [{ id: 'base', context, content: <Content /> }] };
    const { rerender } = render(<DiffViewer {...props} />);
    rerender(<DiffViewer {...props} mode="file" content="new" />);
    expect(disposed).toHaveBeenCalledOnce();
    expect(harness.base.host).toHaveAttribute('aria-hidden', 'true');
  });
  it('revalidates models and clears unmounted file-side content', () => {
    const props = { ...defaults, inlineThreads: [{ id: 'base', context, content: 'Base note' },
      { id: 'head', context: { ...context, diffSide: 'HEAD' as const, selectedText: 'new' }, content: 'Head note' }] };
    const { rerender, unmount } = render(<DiffViewer {...props} />);
    expect(screen.getByText('Base note')).toBeInTheDocument();
    act(() => { harness.base.text = 'changed'; harness.base.contentHandlers.forEach(handler => handler()); });
    expect(screen.queryByText('Base note')).not.toBeInTheDocument();
    rerender(<DiffViewer {...props} mode="file" content="new" />);
    expect(harness.base.zones.size).toBe(0); expect(screen.getByText('Head note')).toBeInTheDocument();
    unmount(); expect(harness.head.zones.size).toBe(0); expect(harness.head.contentHandlers.size).toBe(0);
  });
});
