import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import type { ReactNode } from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const testState = vi.hoisted(() => ({
  layout: vi.fn(),
  finalize: vi.fn(),
  reactFlowProps: [] as Array<Record<string, unknown>>,
  fitView: vi.fn(),
  setCenter: vi.fn(),
  updateNodeInternals: vi.fn(),
  viewportInitialized: true,
  nodesMeasured: true,
}));

vi.mock('@domains/runtime/lib', async () => {
  const actual = await vi.importActual<typeof import('@domains/runtime/lib')>('@domains/runtime/lib');
  return {
    ...actual,
    runFlowGraphElkLayout: testState.layout,
    finalizeFlowGraphLayout: (...args: Parameters<typeof actual.finalizeFlowGraphLayout>) => {
      testState.finalize(...args);
      return actual.finalizeFlowGraphLayout(...args);
    },
  };
});

vi.mock('reactflow', async () => {
  const actual = await vi.importActual<typeof import('reactflow')>('reactflow');
  return {
    ...actual,
    Background: () => <div />,
    Controls: () => <div />,
    ReactFlowProvider: ({ children }: { children: ReactNode }) => <>{children}</>,
    ReactFlow: (props: Record<string, unknown>) => {
      testState.reactFlowProps.push(props);
      return <div data-testid="live-graph-canvas" />;
    },
    useReactFlow: () => ({
      fitView: testState.fitView,
      setCenter: testState.setCenter,
      viewportInitialized: testState.viewportInitialized,
    }),
    useStore: (selector: (state: unknown) => unknown) => selector({
      width: 1000,
      height: 600,
      nodeInternals: new Map(((testState.reactFlowProps.at(-1)?.nodes ?? []) as Array<{ id: string }>).map(
        (node) => [node.id, { ...node, width: testState.nodesMeasured ? 220 : 0, height: 90 }],
      )),
    }),
    useUpdateNodeInternals: () => testState.updateNodeInternals,
  };
});

vi.mock('./FlowDirectionToggle', () => ({
  FlowDirectionToggle: ({ direction, onChange }: { direction: string; onChange: (direction: 'LR' | 'TB') => void }) => (
    <button type="button" onClick={() => onChange(direction === 'LR' ? 'TB' : 'LR')}>toggle</button>
  ),
}));

import { LiveGraph } from './LiveGraph';

type Deferred<T> = {
  promise: Promise<T>;
  resolve: (value: T) => void;
  reject: (reason?: unknown) => void;
};

function deferred<T>(): Deferred<T> {
  let resolve!: (value: T) => void;
  let reject!: (reason?: unknown) => void;
  const promise = new Promise<T>((resolvePromise, rejectPromise) => {
    resolve = resolvePromise;
    reject = rejectPromise;
  });
  return { promise, resolve, reject };
}

function snapshot(ids: string[] = ['start', 'done']): Record<string, unknown> {
  return {
    start_node_id: ids[0],
    nodes: ids.map((id, index) => ({
      id,
      title: id,
      type: index === ids.length - 1 ? 'terminal' : 'ai',
      ...(index < ids.length - 1 ? { on_success: { transition: ids[index + 1] } } : {}),
    })),
  };
}

function snapshotWithFeedback(): Record<string, unknown> {
  const value = snapshot() as { nodes: Array<Record<string, unknown>> };
  value.nodes[1] = {
    ...value.nodes[1],
    on_rework: { transition: 'start', max_loop_count: 2 },
  };
  return value;
}

function layoutResult(ids: string[], offset: number, direction: 'LR' | 'TB' = 'LR') {
  return {
    nodes: ids.map((id, index) => ({
      id,
      type: 'flowNode',
      position: { x: offset + index * 420, y: offset },
      data: {
        id,
        title: id,
        nodeKind: index === ids.length - 1 ? 'terminal' : 'ai',
        edgeDirection: direction,
        ...(index < ids.length - 1 ? { onSuccess: ids[index + 1] } : {}),
      },
    })),
    edges: [],
  };
}

function workflowEdgeId(
  source: string,
  target: string,
  label: string,
  visualRouteType: 'main' | 'outcome' | 'rework' | 'custom' = 'main',
  occurrence = 0,
): string {
  return JSON.stringify([source, target, label, visualRouteType, occurrence]);
}

function layoutResultWithForwardGeometry(ids: string[], offset: number) {
  return {
    ...layoutResult(ids, offset),
    edges: [{
      id: workflowEdgeId(ids[0]!, ids[1]!, 'on_success'),
      source: ids[0],
      target: ids[1],
      data: {
        layoutKind: 'forward' as const,
        geometry: { points: [{ x: 30, y: 30 }, { x: 40, y: 40 }] },
      },
    }],
  };
}

function latestProps(): Record<string, unknown> {
  return testState.reactFlowProps[testState.reactFlowProps.length - 1] ?? {};
}

describe('LiveGraph ELK layout controller', () => {
  beforeEach(() => {
    testState.layout.mockReset();
    testState.finalize.mockReset();
    testState.reactFlowProps = [];
    testState.fitView.mockReset().mockReturnValue(true);
    testState.viewportInitialized = true;
    testState.nodesMeasured = true;
    testState.setCenter.mockReset();
    testState.updateNodeInternals.mockReset();
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.restoreAllMocks();
    document.body.innerHTML = '';
  });

  it('focuses a requested node and repeats the same target for a new click', async () => {
    testState.layout.mockResolvedValue(layoutResult(['start', 'done'], 10));
    const { rerender } = render(<LiveGraph flowSnapshot={snapshot()} isActive />);
    await waitFor(() => expect((latestProps().edges as unknown[])).toHaveLength(1));
    const props = { flowSnapshot: snapshot(), isActive: true };
    rerender(<LiveGraph {...props} focusRequest={{ nodeId: 'start', requestId: 1 }} />);
    expect(testState.fitView).toHaveBeenLastCalledWith({
      nodes: [expect.objectContaining({ id: 'start' })], duration: 400, padding: 1.25, maxZoom: 1.2,
    });
    rerender(<LiveGraph {...props} focusRequest={{ nodeId: 'start', requestId: 2 }} />);
    expect(testState.fitView).toHaveBeenCalledTimes(2);
  });

  it('waits for layout and viewport measurements and keeps only the latest request', async () => {
    const pending = deferred<ReturnType<typeof layoutResult>>();
    testState.layout.mockReturnValue(pending.promise);
    testState.viewportInitialized = false;
    testState.nodesMeasured = false;
    const { rerender } = render(<LiveGraph flowSnapshot={snapshot()} focusRequest={{ nodeId: 'start', requestId: 1 }} />);
    rerender(<LiveGraph flowSnapshot={snapshot()} focusRequest={{ nodeId: 'done', requestId: 2 }} />);
    expect(testState.fitView).not.toHaveBeenCalled();
    await act(async () => pending.resolve(layoutResult(['start', 'done'], 500)));
    expect(testState.fitView).not.toHaveBeenCalled();
    testState.viewportInitialized = true;
    rerender(<LiveGraph flowSnapshot={snapshot()} focusRequest={{ nodeId: 'done', requestId: 2 }} />);
    expect(testState.fitView).not.toHaveBeenCalled();
    testState.nodesMeasured = true;
    rerender(<LiveGraph flowSnapshot={snapshot()} focusRequest={{ nodeId: 'done', requestId: 2 }} />);
    expect(testState.fitView).toHaveBeenCalledTimes(1);
    expect(testState.fitView).toHaveBeenCalledWith(expect.objectContaining({
      nodes: [expect.objectContaining({ id: 'done', position: { x: 920, y: 500 } })],
    }));
  });

  it('cancels automatic timers and ignores polling after manual navigation', async () => {
    vi.useFakeTimers();
    testState.layout.mockResolvedValue(layoutResult(['start', 'done'], 10));
    const { rerender } = render(<LiveGraph flowSnapshot={snapshot()} activeNodeId="done" isActive={false} />);
    await act(async () => {});
    const focusRequest = { nodeId: 'start', requestId: 1 };
    rerender(<LiveGraph flowSnapshot={snapshot()} activeNodeId="done" isActive={false} focusRequest={focusRequest} />);
    await act(async () => vi.advanceTimersByTime(500));
    rerender(<LiveGraph flowSnapshot={snapshot()} activeNodeId="done" isActive={false} focusRequest={focusRequest}
      nodeExecutions={[{ node_id: 'done', started_at: '2026-09-18', status: 'succeeded' }]} />);
    await act(async () => vi.advanceTimersByTime(500));
    expect(testState.fitView).toHaveBeenCalledTimes(1);
    expect(testState.setCenter).not.toHaveBeenCalled();
  });

  it('refocuses after direction layout and resumes following a subsequent active node change', async () => {
    vi.useFakeTimers();
    testState.layout.mockResolvedValueOnce(layoutResult(['start', 'done'], 10, 'TB'))
      .mockResolvedValueOnce(layoutResult(['start', 'done'], 800, 'LR'));
    const focusRequest = { nodeId: 'start', requestId: 1 };
    const { rerender } = render(<LiveGraph flowSnapshot={snapshot()} isActive activeNodeId="done" focusRequest={focusRequest} />);
    await act(async () => {});
    // Simulate the store update after ReactFlow receives layouted nodes.
    rerender(<LiveGraph flowSnapshot={snapshot()} isActive activeNodeId="done" focusRequest={focusRequest} />);
    fireEvent.click(screen.getByRole('button', { name: 'toggle' }));
    await act(async () => {});
    rerender(<LiveGraph flowSnapshot={snapshot()} isActive activeNodeId="done" focusRequest={focusRequest} />);
    expect(testState.fitView).toHaveBeenLastCalledWith(expect.objectContaining({
      nodes: [expect.objectContaining({ id: 'start', position: { x: 800, y: 800 } })],
    }));
    rerender(<LiveGraph flowSnapshot={snapshot()} isActive activeNodeId="start" focusRequest={focusRequest} />);
    await act(async () => vi.advanceTimersByTime(500));
    expect(testState.setCenter).toHaveBeenCalledTimes(1);
  });

  it('does not consume an unsuccessful focus and retries when readiness changes', async () => {
    testState.layout.mockResolvedValue(layoutResult(['start', 'done'], 10));
    const { rerender } = render(<LiveGraph flowSnapshot={snapshot()} isActive />);
    await waitFor(() => expect((latestProps().edges as unknown[])).toHaveLength(1));
    testState.fitView.mockReturnValueOnce(false);
    const focusRequest = { nodeId: 'start', requestId: 1 };
    rerender(<LiveGraph flowSnapshot={snapshot()} isActive focusRequest={focusRequest} />);
    testState.nodesMeasured = false;
    rerender(<LiveGraph flowSnapshot={snapshot()} isActive focusRequest={focusRequest} />);
    testState.nodesMeasured = true;
    rerender(<LiveGraph flowSnapshot={snapshot()} isActive focusRequest={focusRequest} />);
    expect(testState.fitView).toHaveBeenCalledTimes(2);
  });

  it('ignores missing targets and accepts the next valid request', async () => {
    vi.useFakeTimers();
    testState.layout.mockResolvedValue(layoutResult(['start', 'done'], 10));
    const { rerender, unmount } = render(<LiveGraph flowSnapshot={snapshot()} activeNodeId="done"
      focusRequest={{ nodeId: 'missing', requestId: 1 }} />);
    await act(async () => {});
    await act(async () => vi.advanceTimersByTime(500));
    expect(testState.fitView).not.toHaveBeenCalled();
    expect(testState.setCenter).not.toHaveBeenCalled();
    rerender(<LiveGraph flowSnapshot={snapshot()} activeNodeId="done" focusRequest={{ nodeId: 'start', requestId: 2 }} />);
    expect(testState.fitView).toHaveBeenCalledTimes(1);
    unmount();
    await act(async () => vi.advanceTimersByTime(500));
    expect(testState.fitView).toHaveBeenCalledTimes(1);
    expect(testState.setCenter).not.toHaveBeenCalled();
  });

  it('preserves automatic centering and fit without a manual request', async () => {
    vi.useFakeTimers();
    testState.layout.mockResolvedValue(layoutResult(['start', 'done'], 10));
    render(<LiveGraph flowSnapshot={snapshot()} activeNodeId="done" isActive={false} />);
    await act(async () => {});
    await act(async () => vi.advanceTimersByTime(500));
    expect(testState.setCenter).toHaveBeenCalledWith(540, 55, { zoom: 1.2, duration: 400 });
    expect(testState.fitView).toHaveBeenCalledWith({ duration: 400, padding: 0.15 });
  });

  it('relayouts for structural snapshot and direction changes, not status-only polling', async () => {
    const first = deferred<ReturnType<typeof layoutResult>>();
    const second = deferred<ReturnType<typeof layoutResult>>();
    testState.layout.mockReturnValueOnce(first.promise).mockReturnValueOnce(second.promise);
    const { rerender } = render(<LiveGraph flowSnapshot={snapshot()} nodeExecutions={[]} initialDirection="LR" />);

    await waitFor(() => expect(testState.layout).toHaveBeenCalledTimes(1));
    rerender(<LiveGraph flowSnapshot={snapshot()} nodeExecutions={[{
      node_id: 'start', started_at: '2026-08-26T12:00:00Z', status: 'running', error_code: null,
    }]} initialDirection="LR" />);
    expect(testState.layout).toHaveBeenCalledTimes(1);

    await act(async () => first.resolve(layoutResult(['start', 'done'], 10)));
    await waitFor(() => expect((latestProps().nodes as Array<{ data: { runStatus?: string } }>)[0]?.data.runStatus).toBe('running'));

    rerender(<LiveGraph flowSnapshot={snapshot()} nodeExecutions={[]} initialDirection="TB" />);
    await waitFor(() => expect(testState.layout).toHaveBeenCalledTimes(2));
    await act(async () => second.resolve(layoutResult(['start', 'done'], 20)));
  });

  it('reuses routed geometry for a cloned identical snapshot and status-only polling', async () => {
    testState.layout.mockResolvedValueOnce(layoutResult(['start', 'done'], 10));
    const initialSnapshot = snapshot();
    const { rerender } = render(
      <LiveGraph flowSnapshot={initialSnapshot} nodeExecutions={[]} initialDirection="TB" />,
    );

    await waitFor(() => expect((latestProps().edges as Array<unknown>)).toHaveLength(1));
    const routingCalls = testState.finalize.mock.calls.length;
    expect(routingCalls).toBe(1);
    const pollingSnapshot = structuredClone(initialSnapshot) as {
      nodes: Array<Record<string, unknown>>;
    };
    pollingSnapshot.nodes[0]!.title = 'renamed without topology change';

    rerender(<LiveGraph
      flowSnapshot={pollingSnapshot}
      nodeExecutions={[{
        node_id: 'start', started_at: '2026-08-26T12:00:00Z', status: 'running', error_code: null,
      }]}
      initialDirection="TB"
    />);

    await waitFor(() => expect(
      (latestProps().nodes as Array<{ data: { runStatus?: string } }>)[0]?.data.runStatus,
    ).toBe('running'));
    expect((latestProps().nodes as Array<{ data: { title?: string } }>)[0]?.data.title)
      .toBe('renamed without topology change');
    expect(testState.layout).toHaveBeenCalledTimes(1);
    expect(testState.finalize).toHaveBeenCalledTimes(routingCalls);
  });

  it('invalidates React Flow handle internals when direction changes', async () => {
    testState.layout
      .mockResolvedValueOnce(layoutResult(['start', 'done'], 10, 'TB'))
      .mockResolvedValueOnce(layoutResult(['start', 'done'], 20, 'LR'));
    render(<LiveGraph flowSnapshot={snapshot()} initialDirection="TB" />);

    await waitFor(() => expect((latestProps().nodes as Array<unknown>)).toHaveLength(2));
    testState.updateNodeInternals.mockClear();
    fireEvent.click(screen.getByRole('button', { name: 'toggle' }));

    await waitFor(() => expect(
      (latestProps().nodes as Array<{ data?: { edgeDirection?: string } }>).every(
        (node) => node.data?.edgeDirection === 'LR',
      ),
    ).toBe(true));
    await waitFor(() => expect(testState.updateNodeInternals).toHaveBeenCalledWith(['start', 'done']));
  });

  it('keeps positions but switches handles to the requested direction after layout rejection', async () => {
    const directionFailure = new Error('LR worker failure');
    const errorSpy = vi.spyOn(console, 'error').mockImplementation(() => undefined);
    testState.layout
      .mockResolvedValueOnce(layoutResult(['start', 'done'], 30, 'TB'))
      .mockRejectedValueOnce(directionFailure);
    render(<LiveGraph flowSnapshot={snapshot()} initialDirection="TB" />);

    await waitFor(() => expect(
      (latestProps().nodes as Array<{ data?: { edgeDirection?: string } }>).every(
        (node) => node.data?.edgeDirection === 'TB',
      ),
    ).toBe(true));
    const positions = (latestProps().nodes as Array<{ position: unknown }>).map((node) => node.position);
    testState.updateNodeInternals.mockClear();

    fireEvent.click(screen.getByRole('button', { name: 'toggle' }));

    await waitFor(() => expect(errorSpy).toHaveBeenCalledWith(
      'Failed to arrange flow nodes with ELK', directionFailure,
    ));
    expect((latestProps().nodes as Array<{ position: unknown }>).map((node) => node.position))
      .toEqual(positions);
    expect((latestProps().nodes as Array<{ data?: { edgeDirection?: string } }>).every(
      (node) => node.data?.edgeDirection === 'LR',
    )).toBe(true);
    expect(testState.updateNodeInternals).toHaveBeenCalledWith(['start', 'done']);
  });

  it('reroutes a feedback-only snapshot update without another ELK request', async () => {
    const initial = deferred<ReturnType<typeof layoutResultWithForwardGeometry>>();
    const unexpected = deferred<ReturnType<typeof layoutResult>>();
    testState.layout.mockReturnValueOnce(initial.promise).mockReturnValueOnce(unexpected.promise);
    const { rerender } = render(<LiveGraph flowSnapshot={snapshot()} initialDirection="TB" />);

    await act(async () => initial.resolve(layoutResultWithForwardGeometry(['start', 'done'], 30)));
    await waitFor(() => expect((latestProps().nodes as Array<{ id: string }>).map((node) => node.id)).toEqual([
      'start', 'done',
    ]));
    const positions = (latestProps().nodes as Array<{ position: unknown }>).map((node) => node.position);
    const forwardGeometry = (latestProps().edges as Array<{
      data?: { semantic?: string; geometry?: unknown };
    }>).find((edge) => edge.data?.semantic === 'success')?.data?.geometry;
    const routingCalls = testState.finalize.mock.calls.length;

    rerender(<LiveGraph flowSnapshot={snapshotWithFeedback()} initialDirection="TB" />);

    await waitFor(() => expect((latestProps().edges as Array<{ data?: { routingKind?: string } }>).some(
      (edge) => edge.data?.routingKind === 'feedback-local',
    )).toBe(true));
    expect((latestProps().edges as Array<{ data?: { semantic?: string; geometry?: unknown } }>).find(
      (edge) => edge.data?.semantic === 'success',
    )?.data?.geometry).toEqual(forwardGeometry);
    expect(testState.layout).toHaveBeenCalledTimes(1);
    expect(testState.finalize).toHaveBeenCalledTimes(routingCalls + 1);
    expect((latestProps().nodes as Array<{ position: unknown }>).map((node) => node.position)).toEqual(positions);
  });

  it('finalizes a pending ELK result once against the latest feedback topology', async () => {
    const pending = deferred<ReturnType<typeof layoutResult>>();
    testState.layout.mockReturnValueOnce(pending.promise);
    const { rerender } = render(<LiveGraph flowSnapshot={snapshot()} initialDirection="TB" />);

    await waitFor(() => expect(testState.layout).toHaveBeenCalledTimes(1));
    rerender(<LiveGraph flowSnapshot={snapshotWithFeedback()} initialDirection="TB" />);
    expect(testState.layout).toHaveBeenCalledTimes(1);
    expect(testState.finalize).not.toHaveBeenCalled();

    act(() => pending.resolve(layoutResult(['start', 'done'], 30, 'TB')));

    await waitFor(() => expect((latestProps().edges as Array<{ data?: { routingKind?: string } }>).some(
      (edge) => edge.data?.routingKind === 'feedback-local',
    )).toBe(true));
    expect(testState.finalize).toHaveBeenCalledTimes(1);
    expect(testState.finalize.mock.calls[0]?.[0]).toMatchObject({
      nodes: expect.arrayContaining([
        expect.objectContaining({
          id: 'done',
          data: expect.objectContaining({
            onRework: expect.objectContaining({ transition: 'start' }),
          }),
        }),
      ]),
    });
  });

  it('uses top-bottom as the default workflow direction', async () => {
    const pending = deferred<ReturnType<typeof layoutResult>>();
    testState.layout.mockReturnValueOnce(pending.promise);

    render(<LiveGraph flowSnapshot={snapshot()} />);

    await waitFor(() => expect(testState.layout).toHaveBeenCalledTimes(1));
    expect(testState.layout.mock.calls[0]?.[1]).toBe('TB');
  });

  it('highlights only outgoing edges of the selected run node and clears with selection', async () => {
    const pending = deferred<ReturnType<typeof layoutResult>>();
    testState.layout.mockReturnValueOnce(pending.promise);
    const flowSnapshot = snapshot(['start', 'selected', 'done']);
    const { rerender } = render(
      <LiveGraph flowSnapshot={flowSnapshot} selectedNodeId="selected" initialDirection="TB" />,
    );

    await act(async () => pending.resolve(layoutResult(['start', 'selected', 'done'], 10)));
    await waitFor(() => expect((latestProps().edges as Array<{ id: string }>)).toHaveLength(2));

    const highlighted = (latestProps().edges as Array<{ id: string; className?: string }>)
      .filter((edge) => edge.className?.includes('is-existing-connection-highlighted'))
      .map((edge) => edge.id);
    expect(highlighted).toEqual([workflowEdgeId('selected', 'done', 'on_success')]);

    rerender(<LiveGraph flowSnapshot={flowSnapshot} selectedNodeId={null} initialDirection="TB" />);
    expect((latestProps().edges as Array<{ className?: string }>).every(
      (edge) => !edge.className?.includes('is-existing-connection-highlighted'),
    )).toBe(true);
  });

  it('ignores a stale layout completion after the snapshot structure changes', async () => {
    const stale = deferred<ReturnType<typeof layoutResult>>();
    const current = deferred<ReturnType<typeof layoutResult>>();
    testState.layout.mockReturnValueOnce(stale.promise).mockReturnValueOnce(current.promise);
    const { rerender } = render(<LiveGraph flowSnapshot={snapshot(['old-start', 'old-done'])} initialDirection="LR" />);

    await waitFor(() => expect(testState.layout).toHaveBeenCalledTimes(1));
    rerender(<LiveGraph flowSnapshot={snapshot(['new-start', 'new-done'])} initialDirection="LR" />);
    await waitFor(() => expect(testState.layout).toHaveBeenCalledTimes(2));

    expect(testState.finalize).not.toHaveBeenCalled();
    await act(async () => stale.resolve(layoutResult(['old-start', 'old-done'], 900)));
    expect(testState.finalize).not.toHaveBeenCalled();
    expect((latestProps().nodes as Array<{ id: string }>).map((node) => node.id)).toEqual([
      'new-start', 'new-done',
    ]);
    await act(async () => current.resolve(layoutResult(['new-start', 'new-done'], 40)));
    await waitFor(() => expect(testState.finalize).toHaveBeenCalledTimes(1));
    await waitFor(() => expect((latestProps().nodes as Array<{ id: string }>).map((node) => node.id)).toEqual([
      'new-start', 'new-done',
    ]));
  });

  it('ignores a stale layout rejection without logging or rendering its seed fallback', async () => {
    const stale = deferred<ReturnType<typeof layoutResult>>();
    const current = deferred<ReturnType<typeof layoutResult>>();
    const errorSpy = vi.spyOn(console, 'error').mockImplementation(() => undefined);
    testState.layout.mockReturnValueOnce(stale.promise).mockReturnValueOnce(current.promise);
    const { rerender } = render(<LiveGraph flowSnapshot={snapshot(['old-start', 'old-done'])} initialDirection="LR" />);

    await waitFor(() => expect(testState.layout).toHaveBeenCalledTimes(1));
    rerender(<LiveGraph flowSnapshot={snapshot(['new-start', 'new-done'])} initialDirection="LR" />);
    await waitFor(() => expect(testState.layout).toHaveBeenCalledTimes(2));
    await act(async () => stale.reject(new Error('stale ELK failure')));

    expect((latestProps().nodes as Array<{ id: string }>).map((node) => node.id)).toEqual([
      'new-start', 'new-done',
    ]);
    expect(errorSpy).not.toHaveBeenCalled();
    await act(async () => current.resolve(layoutResult(['new-start', 'new-done'], 40)));
    await waitFor(() => expect((latestProps().nodes as Array<{ id: string }>).map((node) => node.id)).toEqual([
      'new-start', 'new-done',
    ]));
  });

  it('renders deterministic seed nodes after a first ELK failure without retrying another engine', async () => {
    const layoutFailure = new Error('ELK unavailable');
    const errorSpy = vi.spyOn(console, 'error').mockImplementation(() => undefined);
    testState.layout.mockRejectedValueOnce(layoutFailure);
    render(<LiveGraph flowSnapshot={snapshot()} initialDirection="LR" />);

    await waitFor(() => expect((latestProps().nodes as Array<{ id: string; position: unknown }>)).toEqual([
      expect.objectContaining({ id: 'start', position: { x: 0, y: 0 } }),
      expect.objectContaining({ id: 'done', position: { x: 360, y: 0 } }),
    ]));
    expect(testState.layout).toHaveBeenCalledTimes(1);
    expect(errorSpy).toHaveBeenCalledWith('Failed to arrange flow nodes with ELK', layoutFailure);
  });

  it('renders the seed fallback when an empty snapshot is followed by a rejected non-empty layout', async () => {
    const layoutFailure = new Error('ELK unavailable after empty snapshot');
    const errorSpy = vi.spyOn(console, 'error').mockImplementation(() => undefined);
    testState.layout.mockRejectedValueOnce(layoutFailure);
    const { rerender } = render(<LiveGraph flowSnapshot={undefined} initialDirection="LR" />);

    expect(testState.layout).not.toHaveBeenCalled();
    expect(latestProps().nodes).toEqual([]);

    rerender(<LiveGraph flowSnapshot={snapshot()} initialDirection="LR" />);
    await waitFor(() => expect((latestProps().nodes as Array<{ id: string; position: unknown }>)).toEqual([
      expect.objectContaining({ id: 'start', position: { x: 0, y: 0 } }),
      expect.objectContaining({ id: 'done', position: { x: 360, y: 0 } }),
    ]));

    expect(testState.layout).toHaveBeenCalledTimes(1);
    expect((latestProps().edges as Array<{ id: string }>)).toEqual([
      expect.objectContaining({ id: workflowEdgeId('start', 'done', 'on_success') }),
    ]);
    expect(errorSpy).toHaveBeenCalledTimes(1);
    expect(errorSpy).toHaveBeenCalledWith('Failed to arrange flow nodes with ELK', layoutFailure);
  });

  it('renders the current seed topology when a later structural request fails and logs once', async () => {
    const first = deferred<ReturnType<typeof layoutResult>>();
    const laterFailure = deferred<ReturnType<typeof layoutResult>>();
    const error = new Error('later ELK failure');
    const errorSpy = vi.spyOn(console, 'error').mockImplementation(() => undefined);
    testState.layout.mockReturnValueOnce(first.promise).mockReturnValueOnce(laterFailure.promise);
    const { rerender } = render(<LiveGraph flowSnapshot={snapshot(['start', 'done'])} initialDirection="LR" />);

    await act(async () => first.resolve(layoutResult(['start', 'done'], 50)));
    await waitFor(() => expect((latestProps().nodes as Array<{ id: string }>).map((node) => node.id)).toEqual([
      'start', 'done',
    ]));
    rerender(<LiveGraph flowSnapshot={snapshot(['replacement-start', 'replacement-done'])} initialDirection="LR" />);
    await waitFor(() => expect(testState.layout).toHaveBeenCalledTimes(2));
    await act(async () => laterFailure.reject(error));

    expect((latestProps().nodes as Array<{ id: string; position: unknown }>).map((node) => ({
      id: node.id,
      position: node.position,
    }))).toEqual([
      { id: 'replacement-start', position: { x: 0, y: 0 } },
      { id: 'replacement-done', position: { x: 360, y: 0 } },
    ]);
    expect(errorSpy).toHaveBeenCalledTimes(1);
    expect(errorSpy).toHaveBeenCalledWith('Failed to arrange flow nodes with ELK', error);
  });
});
