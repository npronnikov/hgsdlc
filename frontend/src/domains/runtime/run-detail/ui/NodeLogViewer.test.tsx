import { useEffect, useRef, StrictMode } from 'react';
import { act, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { NodeLogViewer } from './NodeLogViewer';

const logs = vi.hoisted(() => ({ stdout: '', stderr: '', running: true, ready: true }));
vi.mock('../hooks/useNodeExecutionLog', () => ({
  useNodeExecutionLog: ({ source = 'stdout' }: { source?: 'stdout' | 'stderr' }) => ({ content: logs[source], running: logs.running }),
}));

function event<T>() {
  const listeners = new Set<(value: T) => void>();
  return {
    listen: (handler: (value: T) => void) => { listeners.add(handler); return { dispose: () => listeners.delete(handler) }; },
    emit: (value: T) => listeners.forEach(handler => handler(value)),
    listeners,
  };
}

// The wrapper applies readonly controlled value in a passive effect. Model resets
// emit size/scroll events and reset selection; spies alone would miss this bug.
function fakeEditor() {
  const scroll = event<{ scrollTopChanged: boolean; scrollHeightChanged: boolean }>();
  const size = event<{ contentHeightChanged: boolean; contentWidthChanged: boolean }>();
  const layout = event<{ height: number; width: number }>();
  const dispose = event<void>();
  let height = 200;
  let width = 400;
  let scrollHeight = 200;
  let top = 0;
  let selection = 0;
  const api = {
    onDidScrollChange: scroll.listen,
    onDidContentSizeChange: size.listen,
    onDidLayoutChange: layout.listen,
    onDidDispose: dispose.listen,
    getScrollTop: () => top,
    getScrollHeight: () => scrollHeight,
    getLayoutInfo: () => ({ height, width, verticalScrollbarWidth: 14 }),
    focus: vi.fn(),
    getOption: () => 20,
    getModel: () => ({}),
    saveViewState: () => ({ top, selection }),
    restoreViewState: (state: { top: number; selection: number }) => { selection = state.selection; api.setScrollTop(state.top); },
    setScrollTop: (next: number, notify = true) => {
      const prev = top;
      top = Math.max(0, Math.min(next, scrollHeight - height));
      if (notify && top !== prev) scroll.emit({ scrollTopChanged: true, scrollHeightChanged: false });
    },
    scrollHorizontally: () => scroll.emit({ scrollTopChanged: false, scrollHeightChanged: false }),
    update: (value: string) => {
      scrollHeight = Math.max(height, value.length * 2);
      size.emit({ contentHeightChanged: true, contentWidthChanged: false });
      top = 0;
      selection = 0;
      scroll.emit({ scrollTopChanged: true, scrollHeightChanged: true });
      // A reset can also emit a scroll-only event after size notification.
      scroll.emit({ scrollTopChanged: true, scrollHeightChanged: false });
    },
    resize: (nextHeight: number, nextWidth = width) => {
      height = nextHeight;
      width = nextWidth;
      // Monaco clamps scrollTop on viewport resize even if scrollHeight is unchanged.
      api.setScrollTop(top);
      layout.emit({ height, width });
    },
    grow: (extra: number) => {
      scrollHeight += extra;
      size.emit({ contentHeightChanged: true, contentWidthChanged: false });
      scroll.emit({ scrollTopChanged: false, scrollHeightChanged: true });
    },
    select: (value: number) => { selection = value; },
    selection: () => selection,
    dispose: () => dispose.emit(),
    listenerCount: () => scroll.listeners.size + size.listeners.size + layout.listeners.size + dispose.listeners.size,
  };
  return api;
}

let editor: ReturnType<typeof fakeEditor>;
vi.mock('@monaco-editor/react', () => ({
  default: function MockEditor({ value, onMount }: { value: string; onMount?: (instance: unknown, monaco: unknown) => void }) {
    const callback = useRef(onMount);
    useEffect(() => {
      if (!logs.ready) return;
      editor = fakeEditor();
      editor.update(value);
      callback.current?.(editor, { editor: { ScrollType: { Immediate: 1 }, EditorOption: { lineHeight: 67 } } });
      return () => editor.dispose();
      // Match the real wrapper: content changes do not remount the editor.
      // eslint-disable-next-line react-hooks/exhaustive-deps
    }, [logs.ready]);
    useEffect(() => { if (logs.ready) editor.update(value); }, [value]);
    return <div data-testid="monaco-value">{value}</div>;
  },
}));

let frames: Map<number, FrameRequestCallback>;
let nextFrame: number;
function flushFrame() {
  act(() => {
    const callbacks = [...frames.values()];
    frames.clear();
    callbacks.forEach(callback => callback(0));
  });
}
const props = { runId: 'run-1', nodeExecutionId: 'attempt-1', monacoTheme: 'vs' };

beforeEach(() => {
  Object.assign(logs, { stdout: 'initial '.repeat(100), stderr: '', running: true, ready: true });
  frames = new Map();
  nextFrame = 0;
  vi.stubGlobal('requestAnimationFrame', (callback: FrameRequestCallback) => { frames.set(++nextFrame, callback); return nextFrame; });
  vi.stubGlobal('cancelAnimationFrame', (id: number) => frames.delete(id));
});
afterEach(() => { vi.unstubAllGlobals(); vi.useRealTimers(); });

describe('NodeLogViewer following', () => {
  it.each(['run', 'node', 'source'] as const)('cancels a pending tooltip when the %s changes', async boundary => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
    logs.stderr = 'stderr '.repeat(100);
    const view = render(<NodeLogViewer {...props} />);
    flushFrame();
    act(() => editor.setScrollTop(80));
    const target = screen.getByRole('button', { name: 'Jump to end of log' });
    fireEvent.mouseEnter(target);
    await act(async () => { await vi.advanceTimersByTimeAsync(1500); });
    if (boundary === 'source') fireEvent.click(screen.getByText('Stderr'));
    else view.rerender(<NodeLogViewer {...props} {...(boundary === 'run' ? { runId: 'run-2' } : { nodeExecutionId: 'attempt-2' })} />);
    flushFrame();
    act(() => editor.setScrollTop(80));
    expect(screen.getByRole('button', { name: 'Jump to end of log' })).not.toBe(target);
    await act(async () => { await vi.advanceTimersByTimeAsync(3000); });
    expect(screen.queryByRole('tooltip')).not.toBeInTheDocument();
  });

  it.each([1, 5, 20, 21])('pauses on the first upward movement of %i pixels', (distance) => {
    render(<NodeLogViewer {...props} />);
    flushFrame();
    const position = editor.getScrollTop() - distance;
    act(() => editor.setScrollTop(position));
    flushFrame();
    expect(editor.getScrollTop()).toBe(position);
    expect(screen.getByRole('button', { name: 'Jump to end of log' })).toBeVisible();
  });

  it('keeps successive small upward movements within the end region', () => {
    render(<NodeLogViewer {...props} />);
    flushFrame();
    const bottom = editor.getScrollTop();
    for (const distance of [1, 3, 5]) {
      act(() => editor.setScrollTop(bottom - distance));
      flushFrame();
      expect(editor.getScrollTop()).toBe(bottom - distance);
      expect(screen.getByRole('button', { name: 'Jump to end of log' })).toBeVisible();
    }
  });

  it('resumes only at the actual end without snapping on downward movement', () => {
    render(<NodeLogViewer {...props} />);
    flushFrame();
    const bottom = editor.getScrollTop();
    act(() => editor.setScrollTop(bottom - 100));
    act(() => editor.setScrollTop(bottom - 50));
    flushFrame();
    expect(editor.getScrollTop()).toBe(bottom - 50);
    expect(screen.getByRole('button', { name: 'Jump to end of log' })).toBeVisible();
    act(() => editor.setScrollTop(bottom - 20));
    flushFrame();
    expect(editor.getScrollTop()).toBe(bottom - 20);
    expect(screen.getByRole('button', { name: 'Jump to end of log' })).toBeVisible();
    act(() => editor.setScrollTop(bottom - 5));
    act(() => editor.scrollHorizontally());
    flushFrame();
    expect(editor.getScrollTop()).toBe(bottom - 5);
    expect(screen.getByRole('button', { name: 'Jump to end of log' })).toBeVisible();
    act(() => editor.setScrollTop(bottom - 4));
    flushFrame();
    expect(editor.getScrollTop()).toBe(bottom - 4);
    expect(screen.getByRole('button', { name: 'Jump to end of log' })).toBeVisible();
    act(() => editor.setScrollTop(bottom));
    flushFrame();
    expect(editor.getScrollTop()).toBe(bottom);
    expect(screen.queryByRole('button', { name: 'Jump to end of log' })).not.toBeInTheDocument();
  });

  it('cancels pending following on a tiny upward step and preserves history through updates', () => {
    const view = render(<NodeLogViewer {...props} />);
    flushFrame();
    const position = editor.getScrollTop() - 1;
    act(() => editor.grow(1));
    expect(frames.size).toBe(1);
    act(() => { editor.setScrollTop(position); editor.select(42); });
    expect(frames.size).toBe(0);
    flushFrame();
    for (let i = 0; i < 2; i++) {
      logs.stdout += 'more '.repeat(100);
      view.rerender(<NodeLogViewer {...props} />);
      flushFrame();
      expect(editor.getScrollTop()).toBe(position);
      expect(editor.selection()).toBe(42);
      expect(screen.getByRole('button', { name: 'Jump to end of log' })).toBeVisible();
    }
  });

  it('recognizes an upward step after restoring history without a scroll notification', () => {
    const view = render(<NodeLogViewer {...props} />);
    flushFrame();
    const position = editor.getScrollTop() - 5;
    act(() => editor.setScrollTop(position));
    vi.spyOn(editor, 'restoreViewState').mockImplementation(state => {
      editor.select(state.selection);
      editor.setScrollTop(state.top, false);
    });
    logs.stdout += 'a';
    view.rerender(<NodeLogViewer {...props} />);
    act(() => editor.setScrollTop(position - 1));
    flushFrame();
    expect(editor.getScrollTop()).toBe(position - 1);
    expect(screen.getByRole('button', { name: 'Jump to end of log' })).toBeVisible();
  });

  it.each(['update', 'resize', 'identity', 'source', 'remount', 'button'] as const)(
    'recognizes the first small upward step after %s', async (boundary) => {
      const view = render(<NodeLogViewer {...props} />);
      flushFrame();
      if (boundary === 'update') {
        logs.stdout += 'more'.repeat(100);
        view.rerender(<NodeLogViewer {...props} />);
      } else if (boundary === 'resize') {
        await act(async () => { editor.resize(150); });
      } else if (boundary === 'identity') {
        view.rerender(<NodeLogViewer {...props} nodeExecutionId="attempt-2" />);
      } else if (boundary === 'source') {
        logs.stderr = 'error '.repeat(200);
        view.rerender(<NodeLogViewer {...props} />);
        fireEvent.click(screen.getByText('Stderr'));
      } else if (boundary === 'remount') {
        logs.ready = false;
        view.rerender(<NodeLogViewer {...props} />);
        logs.ready = true;
        view.rerender(<NodeLogViewer {...props} />);
      } else {
        act(() => editor.setScrollTop(80));
        fireEvent.click(screen.getByRole('button', { name: 'Jump to end of log' }));
      }
      flushFrame();
      expect(screen.queryByRole('button', { name: 'Jump to end of log' })).not.toBeInTheDocument();
      const position = editor.getScrollTop() - 1;
      act(() => editor.setScrollTop(position));
      flushFrame();
      expect(editor.getScrollTop()).toBe(position);
      expect(screen.getByRole('button', { name: 'Jump to end of log' })).toBeVisible();
    },
  );

  it('opens at the bottom and follows large chunks including final output', () => {
    const view = render(<NodeLogViewer {...props} />);
    flushFrame();
    expect(editor.getScrollTop()).toBe(editor.getScrollHeight() - 200);
    for (let i = 0; i < 3; i++) {
      logs.stdout += 'chunk '.repeat(500);
      logs.running = i < 2;
      view.rerender(<NodeLogViewer {...props} />);
      flushFrame();
      expect(editor.getScrollTop()).toBe(editor.getScrollHeight() - 200);
    }
  });

  it('preserves reading position and selection across readonly model resets', () => {
    const view = render(<NodeLogViewer {...props} />);
    flushFrame();
    act(() => { editor.setScrollTop(120); editor.select(42); });
    logs.stdout += 'more '.repeat(500);
    view.rerender(<NodeLogViewer {...props} />);
    flushFrame();
    expect(editor.getScrollTop()).toBe(120);
    expect(editor.selection()).toBe(42);
  });

  it('cancels a pending tail movement when the user scrolls up', () => {
    const view = render(<NodeLogViewer {...props} />);
    flushFrame();
    logs.stdout += 'more'.repeat(300);
    view.rerender(<NodeLogViewer {...props} />);
    act(() => editor.setScrollTop(120));
    flushFrame();
    expect(editor.getScrollTop()).toBe(120);
    expect(screen.getByRole('button', { name: 'Jump to end of log' })).toBeVisible();
  });

  it('resumes with the button and by manually returning to the bottom', () => {
    const view = render(<NodeLogViewer {...props} />);
    flushFrame();
    act(() => editor.setScrollTop(80));
    fireEvent.click(screen.getByRole('button', { name: 'Jump to end of log' }));
    flushFrame();
    expect(editor.getScrollTop()).toBe(editor.getScrollHeight() - 200);
    act(() => { editor.setScrollTop(80); editor.setScrollTop(editor.getScrollHeight()); });
    logs.stdout += 'more'.repeat(100);
    view.rerender(<NodeLogViewer {...props} />);
    flushFrame();
    expect(editor.getScrollTop()).toBe(editor.getScrollHeight() - 200);
    expect(screen.queryByRole('button', { name: 'Jump to end of log' })).not.toBeInTheDocument();
  });

  it('corrects after late wrapping and resize, but leaves paused history alone', () => {
    render(<NodeLogViewer {...props} />);
    flushFrame();
    act(() => { editor.grow(500); editor.resize(100); });
    flushFrame();
    expect(editor.getScrollTop()).toBe(editor.getScrollHeight() - 100);
    act(() => { editor.setScrollTop(80); editor.resize(150); editor.grow(100); });
    flushFrame();
    expect(editor.getScrollTop()).toBe(80);
  });

  it('waits for a hidden editor to become visible', () => {
    render(<NodeLogViewer {...props} />);
    act(() => editor.resize(0, 0));
    flushFrame();
    expect(editor.getScrollTop()).toBe(0);
    act(() => editor.resize(200, 400));
    flushFrame();
    expect(editor.getScrollTop()).toBe(editor.getScrollHeight() - 200);
  });

  it('does not resume paused following when a taller viewport clamps to the bottom', () => {
    const view = render(<NodeLogViewer {...props} />);
    flushFrame();
    act(() => editor.setScrollTop(editor.getScrollHeight() - 300));
    act(() => editor.resize(400));
    flushFrame();
    expect(screen.queryByRole('button', { name: 'Jump to end of log' })).not.toBeInTheDocument();
    const position = editor.getScrollTop();
    logs.stdout += 'new '.repeat(500);
    view.rerender(<NodeLogViewer {...props} />);
    flushFrame();
    expect(editor.getScrollTop()).toBe(position);
    expect(screen.getByRole('button', { name: 'Jump to end of log' })).toBeVisible();
  });

  it('opens a completed log at its end then scrolls freely without snapping or following resize', () => {
    logs.running = false;
    const view = render(<NodeLogViewer {...props} />);
    flushFrame();
    const bottom = editor.getScrollTop();
    expect(bottom).toBe(editor.getScrollHeight() - 200);
    act(() => editor.setScrollTop(bottom - 40));
    act(() => editor.setScrollTop(bottom - 20));
    flushFrame();
    expect(editor.getScrollTop()).toBe(bottom - 20);
    expect(screen.getByRole('button', { name: 'Jump to end of log' })).toBeVisible();
    act(() => editor.setScrollTop(bottom));
    flushFrame();
    expect(screen.queryByRole('button', { name: 'Jump to end of log' })).not.toBeInTheDocument();
    act(() => editor.resize(150));
    flushFrame();
    expect(editor.getScrollTop()).toBe(bottom);
    const jump = screen.getByRole('button', { name: 'Jump to end of log' });
    expect(jump).toHaveTextContent('');
    fireEvent.click(jump);
    flushFrame();
    expect(editor.focus).toHaveBeenCalledOnce();
    expect(editor.getScrollTop()).toBe(editor.getScrollHeight() - 150);
    expect(screen.queryByRole('button', { name: 'Jump to end of log' })).not.toBeInTheDocument();
    expect(view.container.querySelector('.node-detail-log-controls')).toBeNull();
  });

  it('ports source controls to the tab header and cleans them up on unmount', () => {
    logs.stderr = 'error '.repeat(100);
    const host = document.createElement('div');
    document.body.appendChild(host);
    const view = render(<NodeLogViewer {...props} controlsContainer={host} />);
    flushFrame();
    expect(host.textContent).toContain('Stderr');
    expect(view.container.querySelector('.node-detail-log-controls')).toBeNull();
    act(() => editor.setScrollTop(100));
    const jump = screen.getByRole('button', { name: 'Jump to end of log' });
    expect(view.container.querySelector('.node-detail-log-editor')).toContainElement(jump);
    view.unmount();
    expect(host).toBeEmptyDOMElement();
    host.remove();
  });

  it('recognizes the first manual scroll after a resize that did not move the viewport', async () => {
    render(<NodeLogViewer {...props} />);
    flushFrame();
    act(() => editor.setScrollTop(120));
    await act(async () => { editor.resize(100); });
    act(() => editor.setScrollTop(editor.getScrollHeight()));
    flushFrame();
    expect(screen.queryByRole('button', { name: 'Jump to end of log' })).not.toBeInTheDocument();
    act(() => editor.grow(300));
    flushFrame();
    expect(editor.getScrollTop()).toBe(editor.getScrollHeight() - 100);
  });

  it('opens loaded content when Monaco mounts late', () => {
    logs.ready = false;
    const view = render(<NodeLogViewer {...props} />);
    logs.ready = true;
    view.rerender(<NodeLogViewer {...props} />);
    flushFrame();
    expect(editor.getScrollTop()).toBe(editor.getScrollHeight() - 200);
  });

  it('resets following for a different attempt or run', () => {
    const view = render(<NodeLogViewer {...props} />);
    flushFrame();
    act(() => editor.setScrollTop(80));
    view.rerender(<NodeLogViewer {...props} nodeExecutionId="attempt-2" />);
    flushFrame();
    expect(editor.getScrollTop()).toBe(editor.getScrollHeight() - 200);
    act(() => editor.setScrollTop(80));
    view.rerender(<NodeLogViewer {...props} runId="run-2" />);
    flushFrame();
    expect(editor.getScrollTop()).toBe(editor.getScrollHeight() - 200);
  });

  it('opens each source at the end and ignores updates to the inactive source', () => {
    logs.stderr = 'stderr '.repeat(100);
    const view = render(<NodeLogViewer {...props} />);
    flushFrame();
    act(() => editor.setScrollTop(80));
    logs.stderr += 'inactive '.repeat(100);
    view.rerender(<NodeLogViewer {...props} />);
    flushFrame();
    expect(editor.getScrollTop()).toBe(80);
    fireEvent.click(screen.getByText('Stderr'));
    flushFrame();
    expect(editor.getScrollTop()).toBe(editor.getScrollHeight() - 200);
    expect(screen.getByTestId('monaco-value')).toHaveTextContent('stderr');
  });

  it('cleans up subscriptions and scheduled movement in StrictMode', () => {
    const view = render(<StrictMode><NodeLogViewer {...props} /></StrictMode>);
    flushFrame();
    expect(editor.getScrollTop()).toBe(editor.getScrollHeight() - 200);
    act(() => editor.grow(200));
    view.unmount();
    expect(frames.size).toBe(0);
    expect(editor.listenerCount()).toBe(0);
  });
});
