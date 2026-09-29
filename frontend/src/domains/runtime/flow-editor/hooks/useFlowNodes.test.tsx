import { act, renderHook, waitFor } from '@testing-library/react';
import {
  memo,
  startTransition,
  Suspense,
  useLayoutEffect,
  useState,
  type Dispatch,
  type SetStateAction,
} from 'react';
import { flushSync } from 'react-dom';
import { createRoot } from 'react-dom/client';
import { beforeEach, describe, expect, it, vi } from 'vitest';

import type { EdgeDirection, FlowGraphNode, FlowMetadata } from '../../lib/types';

const testState = vi.hoisted(() => ({
  layout: vi.fn(),
  layoutError: vi.fn(),
}));

vi.mock('../../lib', async () => {
  const actual = await vi.importActual<typeof import('../../lib')>('../../lib');
  return { ...actual, runFlowGraphElkLayout: testState.layout };
});

vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  return { ...actual, message: { ...actual.message, error: testState.layoutError } };
});

import { useFlowNodes } from './useFlowNodes';
import { routeIntersectsNodes } from '../../lib';

const flowMeta = { flowId: 'layout-test-flow', startNodeId: 'start' } as FlowMetadata;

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

function buildNodes(direction: EdgeDirection = 'TB'): FlowGraphNode[] {
  return [
    {
      id: 'start', type: 'flowNode', position: { x: 0, y: 0 },
      data: { id: 'start', title: 'Start', nodeKind: 'ai', edgeDirection: direction, onSuccess: 'done' },
    },
    {
      id: 'done', type: 'flowNode', position: { x: 0, y: 164 },
      data: { id: 'done', title: 'Done', nodeKind: 'terminal', edgeDirection: direction, runStatus: 'running' },
    },
  ];
}

function buildMetadataRoutingNodes(): FlowGraphNode[] {
  return [
    {
      id: 'A', type: 'flowNode', position: { x: 0, y: 0 },
      data: {
        id: 'A', nodeKind: 'ai', edgeDirection: 'TB', onSuccess: 'B',
        customHandlers: [{ name: 'on_proceed', transition: 'C', maxLoopCount: null, sessionPolicy: '' }],
      },
    },
    {
      id: 'B', type: 'flowNode', position: { x: 0, y: 164 },
      data: {
        id: 'B', nodeKind: 'ai', edgeDirection: 'TB',
        customHandlers: [{ name: 'on_inline', transition: 'C', maxLoopCount: null, sessionPolicy: '' }],
        transitionMetadata: { on_inline: { layoutKind: 'secondary' } },
      },
    },
    {
      id: 'C', type: 'flowNode', position: { x: 450, y: 164 },
      data: { id: 'C', nodeKind: 'terminal', edgeDirection: 'TB' },
    },
  ];
}

function layoutResult(nodes: FlowGraphNode[], direction: EdgeDirection, offset: number) {
  return {
    nodes: nodes.map((node, index) => ({
      ...node,
      position: { x: offset + index * 450, y: offset + index * 120 },
      data: { ...node.data, edgeDirection: direction },
    })),
    edges: [],
  };
}

function layoutResultWithForwardGeometry(nodes: FlowGraphNode[], direction: EdgeDirection, offset: number) {
  return {
    ...layoutResult(nodes, direction, offset),
    edges: [{
      id: '["start","done","on_success","main",0]',
      source: 'start',
      target: 'done',
      data: {
        layoutKind: 'forward' as const,
        geometry: { points: [{ x: 170, y: 124 }, { x: 170, y: 140 }] },
      },
    }],
  };
}

function useLayoutHarness(initialReadOnly = true) {
  const [graphDirection, setGraphDirection] = useState<EdgeDirection>('TB');
  const [isReadOnly, setIsReadOnly] = useState(initialReadOnly);
  const flowNodes = useFlowNodes({
    isReadOnly,
    isCreateMode: false,
    flowMeta,
    setFlowMeta: vi.fn(),
    graphDirection,
    setGraphDirection,
  });
  return { ...flowNodes, graphDirection, setGraphDirection, isReadOnly, setIsReadOnly };
}

type LayoutHarnessResult = ReturnType<typeof useLayoutHarness>;

const ConcurrentHookHarness = memo(function ConcurrentHookHarness({
  isReadOnly,
  onCommit,
}: {
  isReadOnly: boolean;
  onCommit: (result: LayoutHarnessResult) => void;
}): JSX.Element | null {
  const flowNodes = useFlowNodes({
    isReadOnly,
    isCreateMode: false,
    flowMeta,
    setFlowMeta: vi.fn(),
    graphDirection: 'TB',
    setGraphDirection: vi.fn(),
  });
  const result = {
    ...flowNodes,
    graphDirection: 'TB' as const,
    setGraphDirection: vi.fn(),
    isReadOnly,
    setIsReadOnly: vi.fn(),
  };
  useLayoutEffect(() => onCommit(result));
  return null;
});

interface ConcurrentHookControls {
  setReadOnly?: Dispatch<SetStateAction<boolean>>;
  bump?: () => void;
}

function ConcurrentHookOwner({
  controls,
  blocker,
  onSuspend,
  onCommit,
}: {
  controls: ConcurrentHookControls;
  blocker: Promise<void>;
  onSuspend: () => void;
  onCommit: (result: LayoutHarnessResult) => void;
}): JSX.Element {
  const [isReadOnly, setReadOnly] = useState(true);
  const [revision, setRevision] = useState(0);
  useLayoutEffect(() => {
    controls.setReadOnly = setReadOnly;
    controls.bump = () => setRevision((value) => value + 1);
  }, [controls]);
  return (
    <>
      <ConcurrentHookHarness isReadOnly={isReadOnly} onCommit={onCommit} />
      <span>{revision}</span>
      {!isReadOnly ? <AbandonedHookRender blocker={blocker} onSuspend={onSuspend} /> : null}
    </>
  );
}

function AbandonedHookRender({ blocker, onSuspend }: {
  blocker: Promise<void>;
  onSuspend: () => void;
}): never {
  onSuspend();
  throw blocker;
}

async function waitWithoutAct(predicate: () => boolean): Promise<void> {
  const deadline = Date.now() + 1_000;
  while (!predicate()) {
    if (Date.now() >= deadline) throw new Error('Condition was not reached');
    await new Promise((resolve) => setTimeout(resolve, 5));
  }
}

describe('useFlowNodes ELK controller', () => {
  beforeEach(() => {
    testState.layout.mockReset();
    testState.layoutError.mockReset();
  });

  it('starts layout for initial nodes and only retriggers it for structural or direction changes', async () => {
    const initial = deferred<ReturnType<typeof layoutResult>>();
    const transitionChanged = deferred<ReturnType<typeof layoutResult>>();
    const nodeChanged = deferred<ReturnType<typeof layoutResult>>();
    const renamed = deferred<ReturnType<typeof layoutResult>>();
    const directionChanged = deferred<ReturnType<typeof layoutResult>>();
    testState.layout
      .mockReturnValueOnce(initial.promise)
      .mockReturnValueOnce(transitionChanged.promise)
      .mockReturnValueOnce(nodeChanged.promise)
      .mockReturnValueOnce(renamed.promise)
      .mockReturnValueOnce(directionChanged.promise);
    const { result } = renderHook(() => useLayoutHarness());

    act(() => result.current.setNodes(() => buildNodes()));
    await waitFor(() => expect(testState.layout).toHaveBeenCalledTimes(1));
    expect(result.current.layoutPending).toBe(true);
    expect(result.current.hasLayoutForCurrentNodes).toBe(false);

    await act(async () => initial.resolve(layoutResult(buildNodes(), 'TB', 10)));
    await waitFor(() => expect(result.current.layoutRevision).toBe(1));

    act(() => result.current.setNodes((nodes) => nodes.map((node) => (
      node.id === 'start' ? {
        ...node,
        data: {
          ...node.data,
          title: 'Renamed',
          description: 'Description only',
          instruction: 'Instruction only',
          runStatus: 'complete',
        },
      } : node
    ))));
    act(() => result.current.setNodes((nodes) => nodes.map((node) => (
      { ...node, position: { x: node.position.x + 1, y: node.position.y + 1 } }
    ))));
    act(() => result.current.setSelectedNodeId('start'));
    expect(testState.layout).toHaveBeenCalledTimes(1);

    act(() => result.current.removeConnection({ source: 'start', label: 'on_success' }));
    await waitFor(() => expect(testState.layout).toHaveBeenCalledTimes(2));
    await act(async () => transitionChanged.resolve(layoutResult(result.current.nodes, 'TB', 20)));
    await waitFor(() => expect(result.current.layoutRevision).toBe(2));

    act(() => result.current.setNodes((nodes) => [...nodes, {
      id: 'added', type: 'flowNode', position: { x: 0, y: 328 },
      data: { id: 'added', title: 'Added', nodeKind: 'terminal', edgeDirection: 'TB' },
    }]));
    await waitFor(() => expect(testState.layout).toHaveBeenCalledTimes(3));
    await act(async () => nodeChanged.resolve(layoutResult(result.current.nodes, 'TB', 25)));
    await waitFor(() => expect(result.current.layoutRevision).toBe(3));

    act(() => result.current.setSelectedNodeId('done'));
    act(() => result.current.renameSelectedNodeId('finished'));
    await waitFor(() => expect(testState.layout).toHaveBeenCalledTimes(4));
    await act(async () => renamed.resolve(layoutResult(result.current.nodes, 'TB', 28)));
    await waitFor(() => expect(result.current.layoutRevision).toBe(4));

    act(() => result.current.setGraphDirection('LR'));
    await waitFor(() => expect(testState.layout).toHaveBeenCalledTimes(5));
    await act(async () => directionChanged.resolve(layoutResult(result.current.nodes, 'LR', 30)));
    await waitFor(() => expect(result.current.nodes.every((node) => node.data.edgeDirection === 'LR')).toBe(true));
    expect(testState.layout.mock.calls.map(([, direction]) => direction)).toEqual(['TB', 'TB', 'TB', 'TB', 'LR']);
  });

  it('defers structural layout while editing and rebuilds it after save', async () => {
    const initial = deferred<ReturnType<typeof layoutResult>>();
    const afterSave = deferred<ReturnType<typeof layoutResult>>();
    testState.layout.mockReturnValueOnce(initial.promise).mockReturnValueOnce(afterSave.promise);
    const { result } = renderHook(() => useLayoutHarness());

    act(() => result.current.setNodes(() => buildNodes()));
    await act(async () => initial.resolve(layoutResult(buildNodes(), 'TB', 10)));
    await waitFor(() => expect(result.current.layoutRevision).toBe(1));
    const completedPositions = result.current.nodes.map((node) => ({ ...node.position }));

    act(() => result.current.setIsReadOnly(false));
    act(() => result.current.setNodes((nodes) => [...nodes, {
      id: 'added', type: 'flowNode', position: { x: 900, y: 700 },
      data: { id: 'added', title: 'Added', nodeKind: 'terminal', edgeDirection: 'TB' },
    }]));

    await act(async () => undefined);
    expect(testState.layout).toHaveBeenCalledTimes(1);
    expect(result.current.layoutPending).toBe(false);
    expect(result.current.hasLayoutForCurrentNodes).toBe(true);
    expect(result.current.nodes.slice(0, 2).map((node) => node.position)).toEqual(completedPositions);
    expect(result.current.nodes.find((node) => node.id === 'added')?.position).toEqual({ x: 900, y: 700 });

    act(() => result.current.setIsReadOnly(true));
    await waitFor(() => expect(testState.layout).toHaveBeenCalledTimes(2));
    expect(testState.layout.mock.calls[1]?.[0].map((node: FlowGraphNode) => node.id))
      .toEqual(['start', 'done', 'added']);
    await act(async () => afterSave.resolve(layoutResult(result.current.nodes, 'TB', 80)));
    await waitFor(() => expect(result.current.layoutRevision).toBe(2));
    expect(result.current.nodes[0]?.position).toEqual({ x: 80, y: 80 });
  });

  it('stages direction while editing and applies its layout only after save', async () => {
    const initial = deferred<ReturnType<typeof layoutResult>>();
    const directionChanged = deferred<ReturnType<typeof layoutResult>>();
    testState.layout.mockReturnValueOnce(initial.promise).mockReturnValueOnce(directionChanged.promise);
    const { result } = renderHook(() => useLayoutHarness());

    act(() => result.current.setNodes(() => buildNodes()));
    await act(async () => initial.resolve(layoutResult(buildNodes(), 'TB', 10)));
    await waitFor(() => expect(result.current.layoutRevision).toBe(1));
    act(() => result.current.setIsReadOnly(false));

    act(() => result.current.setGraphDirection('LR'));
    await act(async () => undefined);
    expect(testState.layout).toHaveBeenCalledTimes(1);
    expect(result.current.layoutRevision).toBe(1);
    expect(result.current.nodes.map((node) => node.position)).toEqual([
      { x: 10, y: 10 },
      { x: 460, y: 130 },
    ]);

    act(() => result.current.setIsReadOnly(true));
    await waitFor(() => expect(testState.layout).toHaveBeenCalledTimes(2));
    await act(async () => directionChanged.resolve(layoutResult(result.current.nodes, 'LR', 60)));
    await waitFor(() => expect(result.current.layoutRevision).toBe(2));
    expect(result.current.nodes.every((node) => node.data.edgeDirection === 'LR')).toBe(true);
  });

  it('does not apply an in-flight layout after editing starts', async () => {
    const initial = deferred<ReturnType<typeof layoutResult>>();
    testState.layout.mockReturnValueOnce(initial.promise);
    const { result } = renderHook(() => useLayoutHarness());

    act(() => result.current.setNodes(() => buildNodes()));
    await waitFor(() => expect(testState.layout).toHaveBeenCalledTimes(1));
    act(() => result.current.setIsReadOnly(false));
    act(() => result.current.setNodes((nodes) => nodes.map((node) => ({
      ...node,
      position: { x: node.position.x + 25, y: node.position.y + 25 },
    }))));
    const editedPositions = result.current.nodes.map((node) => ({ ...node.position }));

    await act(async () => initial.resolve(layoutResult(buildNodes(), 'TB', 900)));
    expect(result.current.nodes.map((node) => node.position)).toEqual(editedPositions);
    expect(result.current.layoutRevision).toBe(0);
    expect(result.current.layoutPending).toBe(false);
  });

  it('invalidates an in-flight layout during the render that enters edit mode', async () => {
    const initial = deferred<ReturnType<typeof layoutResult>>();
    testState.layout.mockReturnValueOnce(initial.promise);
    const { result } = renderHook(() => useLayoutHarness());

    act(() => result.current.setNodes(() => buildNodes()));
    await waitFor(() => expect(testState.layout).toHaveBeenCalledTimes(1));

    await act(async () => {
      flushSync(() => result.current.setIsReadOnly(false));
      initial.resolve(layoutResult(buildNodes(), 'TB', 900));
      await Promise.resolve();
    });

    expect(result.current.nodes.map((node) => node.position)).toEqual(
      buildNodes().map((node) => node.position),
    );
    expect(result.current.layoutRevision).toBe(0);
  });

  it('keeps a committed layout request owned when an edit render is abandoned', async () => {
    const pending = deferred<ReturnType<typeof layoutResult>>();
    const blocker = deferred<void>();
    const controls: ConcurrentHookControls = {};
    const onSuspend = vi.fn();
    testState.layout.mockReturnValueOnce(pending.promise);
    let committed: LayoutHarnessResult | undefined;
    const onCommit = (result: LayoutHarnessResult): void => { committed = result; };
    const container = document.createElement('div');
    document.body.append(container);
    const root = createRoot(container);
    act(() => root.render(
      <Suspense fallback={<div>loading</div>}>
        <ConcurrentHookOwner
          controls={controls}
          blocker={blocker.promise}
          onSuspend={onSuspend}
          onCommit={onCommit}
        />
      </Suspense>,
    ));
    await waitFor(() => expect(committed).toBeDefined());
    act(() => committed!.setNodes(() => buildNodes()));
    await waitFor(() => expect(testState.layout).toHaveBeenCalledTimes(1));

    startTransition(() => controls.setReadOnly?.(false));
    await waitWithoutAct(() => onSuspend.mock.calls.length > 0);
    flushSync(() => controls.bump?.());
    pending.resolve(layoutResult(buildNodes(), 'TB', 75));

    await waitWithoutAct(() => committed?.layoutRevision === 1);
    expect(committed?.nodes[0]?.position).toEqual({ x: 75, y: 75 });
    blocker.resolve(undefined);
    flushSync(() => root.unmount());
  });

  it('reroutes feedback without another ELK request or moving completed nodes', async () => {
    const initial = deferred<ReturnType<typeof layoutResultWithForwardGeometry>>();
    testState.layout.mockReturnValueOnce(initial.promise);
    const { result } = renderHook(() => useLayoutHarness());

    act(() => result.current.setNodes(() => buildNodes()));
    await act(async () => initial.resolve(layoutResultWithForwardGeometry(buildNodes(), 'TB', 70)));
    await waitFor(() => expect(result.current.layoutRevision).toBe(1));
    const completedPositions = result.current.nodes.map((node) => ({ ...node.position }));
    const forwardPoints = result.current.edges.find((edge) => edge.data?.semantic === 'success')
      ?.data?.geometry?.points;

    act(() => result.current.setNodes((nodes) => nodes.map((node) => (
      node.id === 'done'
        ? {
          ...node,
          data: {
            ...node.data,
            onRework: { transition: 'start', maxLoopCount: 2, keepChanges: true, sessionPolicy: '' },
          },
        }
        : node
    ))));

    await waitFor(() => expect(result.current.edges.some((edge) => edge.data?.routingKind === 'feedback-local')).toBe(true));
    expect(result.current.edges.find((edge) => edge.data?.semantic === 'success')?.data?.geometry?.points)
      .toEqual(forwardPoints);
    expect(testState.layout).toHaveBeenCalledTimes(1);
    expect(result.current.layoutRevision).toBe(1);
    expect(result.current.nodes.map((node) => node.position)).toEqual(completedPositions);
  });

  it('reroutes when only transition classification metadata changes without another ELK request', async () => {
    const initial = deferred<ReturnType<typeof layoutResult>>();
    testState.layout.mockReturnValueOnce(initial.promise);
    const { result } = renderHook(() => useLayoutHarness());
    const nodes = buildMetadataRoutingNodes();

    act(() => result.current.setNodes(() => nodes));
    await act(async () => initial.resolve(layoutResult(nodes, 'TB', 40)));
    await waitFor(() => expect(result.current.layoutRevision).toBe(1));
    const initialEdges = result.current.edges;
    expect(initialEdges.find((edge) => edge.data?.semantic === 'inline')?.data?.routingKind).toBe('lateral');

    act(() => result.current.setNodes((current) => current.map((node) => node.id === 'B'
      ? {
          ...node,
          data: {
            ...node.data,
            transitionMetadata: { on_inline: { layoutKind: 'feedback' } },
          },
        }
      : node)));

    await waitFor(() => {
      expect(result.current.edges).not.toBe(initialEdges);
      expect(result.current.edges.find((edge) => edge.data?.semantic === 'inline')?.data?.routingKind)
        .toBe('feedback-local');
    });
    expect(testState.layout).toHaveBeenCalledTimes(1);
    expect(result.current.layoutRevision).toBe(1);
  });

  it('suppresses stale ELK resolutions after a newer direction request', async () => {
    const older = deferred<ReturnType<typeof layoutResult>>();
    const newer = deferred<ReturnType<typeof layoutResult>>();
    testState.layout.mockReturnValueOnce(older.promise).mockReturnValueOnce(newer.promise);
    const { result } = renderHook(() => useLayoutHarness());

    act(() => result.current.setNodes(() => buildNodes()));
    await waitFor(() => expect(testState.layout).toHaveBeenCalledTimes(1));
    act(() => result.current.setGraphDirection('LR'));
    await waitFor(() => expect(testState.layout).toHaveBeenCalledTimes(2));

    await act(async () => older.resolve(layoutResult(buildNodes(), 'TB', 900)));
    expect(result.current.nodes.map((node) => node.position)).not.toContainEqual({ x: 900, y: 900 });
    await act(async () => newer.resolve(layoutResult(buildNodes('LR'), 'LR', 40)));
    await waitFor(() => expect(result.current.nodes[0]?.position).toEqual({ x: 40, y: 40 }));
    expect(testState.layoutError).not.toHaveBeenCalled();
  });

  it('ignores a stale ELK rejection without reporting an error or replacing the newer request state', async () => {
    const stale = deferred<ReturnType<typeof layoutResult>>();
    const current = deferred<ReturnType<typeof layoutResult>>();
    testState.layout.mockReturnValueOnce(stale.promise).mockReturnValueOnce(current.promise);
    const { result } = renderHook(() => useLayoutHarness());

    act(() => result.current.setNodes(() => buildNodes()));
    await waitFor(() => expect(testState.layout).toHaveBeenCalledTimes(1));
    act(() => result.current.setGraphDirection('LR'));
    await waitFor(() => expect(testState.layout).toHaveBeenCalledTimes(2));
    await act(async () => stale.reject(new Error('stale ELK failure')));

    expect(result.current.layoutPending).toBe(true);
    expect(result.current.hasLayoutForCurrentNodes).toBe(false);
    expect(testState.layoutError).not.toHaveBeenCalled();
    await act(async () => current.resolve(layoutResult(buildNodes('LR'), 'LR', 40)));
    await waitFor(() => expect(result.current.layoutPending).toBe(false));
  });

  it('does not clear newer forward geometry when an older ELK request rejects late', async () => {
    const stale = deferred<ReturnType<typeof layoutResultWithForwardGeometry>>();
    const current = deferred<ReturnType<typeof layoutResultWithForwardGeometry>>();
    testState.layout.mockReturnValueOnce(stale.promise).mockReturnValueOnce(current.promise);
    const { result } = renderHook(() => useLayoutHarness());

    act(() => result.current.setNodes(() => buildNodes()));
    await waitFor(() => expect(testState.layout).toHaveBeenCalledTimes(1));
    act(() => result.current.setGraphDirection('LR'));
    await waitFor(() => expect(testState.layout).toHaveBeenCalledTimes(2));
    await act(async () => current.resolve(layoutResultWithForwardGeometry(buildNodes('LR'), 'LR', 40)));
    await waitFor(() => expect(result.current.layoutPending).toBe(false));
    const currentPoints = result.current.edges.find((edge) => edge.data?.semantic === 'success')
      ?.data?.geometry?.points;
    expect(currentPoints).toBeDefined();

    await act(async () => stale.reject(new Error('stale ELK failure')));

    expect(result.current.edges.find((edge) => edge.data?.semantic === 'success')?.data?.geometry?.points)
      .toEqual(currentPoints);
    expect(testState.layoutError).not.toHaveBeenCalled();
  });

  it('settles a rejected request without clearing current seed positions and reports one error', async () => {
    const failed = deferred<ReturnType<typeof layoutResult>>();
    testState.layout.mockReturnValueOnce(failed.promise);
    const { result } = renderHook(() => useLayoutHarness());
    const seeds = buildNodes();

    act(() => result.current.setNodes(() => seeds));
    await waitFor(() => expect(result.current.layoutPending).toBe(true));
    await act(async () => failed.reject(new Error('ELK unavailable')));

    await waitFor(() => expect(result.current.layoutPending).toBe(false));
    expect(result.current.hasLayoutForCurrentNodes).toBe(true);
    expect(result.current.nodes.map((node) => node.position)).toEqual(seeds.map((node) => node.position));
    expect(testState.layoutError).toHaveBeenCalledTimes(1);
  });

  it('retains a completed layout when a later structural ELK request fails', async () => {
    const first = deferred<ReturnType<typeof layoutResult>>();
    const laterFailure = deferred<ReturnType<typeof layoutResult>>();
    testState.layout.mockReturnValueOnce(first.promise).mockReturnValueOnce(laterFailure.promise);
    const { result } = renderHook(() => useLayoutHarness());

    act(() => result.current.setNodes(() => buildNodes()));
    await act(async () => first.resolve(layoutResult(buildNodes(), 'TB', 55)));
    await waitFor(() => expect(result.current.nodes[0]?.position).toEqual({ x: 55, y: 55 }));
    const completedPositions = result.current.nodes.map((node) => ({ ...node.position }));
    act(() => result.current.setGraphDirection('LR'));
    await waitFor(() => expect(testState.layout).toHaveBeenCalledTimes(2));
    await act(async () => laterFailure.reject(new Error('later ELK failure')));

    await waitFor(() => expect(result.current.layoutPending).toBe(false));
    expect(result.current.nodes.map((node) => node.position)).toEqual(completedPositions);
    expect(testState.layoutError).toHaveBeenCalledTimes(1);
  });

  it('invalidates cached forward geometry when the current ELK request fails for changed topology', async () => {
    const initial = deferred<ReturnType<typeof layoutResultWithForwardGeometry>>();
    const failed = deferred<ReturnType<typeof layoutResult>>();
    testState.layout.mockReturnValueOnce(initial.promise).mockReturnValueOnce(failed.promise);
    const { result } = renderHook(() => useLayoutHarness());
    const oldPoints = [{ x: 150, y: 104 }, { x: 150, y: 400 }];
    const initiallyLayouted = buildNodes().map((node) => ({
      ...node,
      position: node.id === 'start' ? { x: 0, y: 0 } : { x: 0, y: 400 },
      data: { ...node.data, edgeDirection: 'TB' as const },
    }));

    act(() => result.current.setNodes(() => buildNodes()));
    await act(async () => initial.resolve({
      nodes: initiallyLayouted,
      edges: [{
        id: '["start","done","on_success","main",0]',
        source: 'start',
        target: 'done',
        data: {
          layoutKind: 'forward' as const,
          geometry: { points: oldPoints },
        },
      }],
    }));
    await waitFor(() => {
      expect(result.current.edges.find((edge) => edge.data?.semantic === 'success')?.data?.geometry?.points)
        .toEqual(oldPoints);
    });

    act(() => result.current.setIsReadOnly(false));
    act(() => result.current.setNodes((nodes) => [...nodes, {
      id: 'blocker',
      type: 'flowNode',
      position: { x: 0, y: 160 },
      data: { id: 'blocker', title: 'Blocker', nodeKind: 'terminal', edgeDirection: 'TB' },
    }]));
    act(() => result.current.setIsReadOnly(true));
    await waitFor(() => expect(testState.layout).toHaveBeenCalledTimes(2));
    await act(async () => failed.reject(new Error('current ELK failure')));

    await waitFor(() => expect(result.current.layoutPending).toBe(false));
    const rebuiltPoints = result.current.edges.find((edge) => edge.data?.semantic === 'success')
      ?.data?.geometry?.points;
    expect(routeIntersectsNodes(oldPoints, result.current.nodes, new Set(['start', 'done']))).toBe(true);
    expect(rebuiltPoints).toBeDefined();
    expect(rebuiltPoints).not.toEqual(oldPoints);
    expect(routeIntersectsNodes(
      rebuiltPoints!,
      result.current.nodes,
      new Set(['start', 'done']),
    )).toBe(false);
    expect(testState.layoutError).toHaveBeenCalledTimes(1);
  });

  it('keeps collision resolution as a drag-only position update without another layout request', async () => {
    const pending = deferred<ReturnType<typeof layoutResult>>();
    testState.layout.mockReturnValueOnce(pending.promise);
    const { result } = renderHook(() => useLayoutHarness());
    const overlapping = buildNodes().map((node, index) => ({
      ...node,
      position: { x: index * 150, y: 0 },
    }));

    act(() => result.current.setNodes(() => overlapping));
    await waitFor(() => expect(testState.layout).toHaveBeenCalledTimes(1));
    act(() => result.current.setIsReadOnly(false));
    act(() => result.current.onNodeDragStop());

    await waitFor(() => {
      const [first, second] = result.current.nodes;
      const horizontalGap = Math.max(
        second!.position.x - (first!.position.x + 300),
        first!.position.x - (second!.position.x + 300),
      );
      const verticalGap = Math.max(
        second!.position.y - (first!.position.y + 104),
        first!.position.y - (second!.position.y + 104),
      );
      expect(Math.max(horizontalGap, verticalGap)).toBeGreaterThanOrEqual(14.5);
    });
    expect(testState.layout).toHaveBeenCalledTimes(1);
  });

  it('keeps routed edge geometry stable during drag ticks and recalculates on drag stop', async () => {
    const initial = deferred<ReturnType<typeof layoutResultWithForwardGeometry>>();
    testState.layout.mockReturnValueOnce(initial.promise);
    const { result } = renderHook(() => useLayoutHarness());

    act(() => result.current.setNodes(() => buildNodes()));
    await act(async () => initial.resolve(layoutResultWithForwardGeometry(buildNodes(), 'TB', 20)));
    await waitFor(() => expect(result.current.layoutRevision).toBe(1));
    act(() => result.current.setIsReadOnly(false));
    const completedEdges = result.current.edges;

    act(() => result.current.onNodesChange([{
      id: 'start',
      type: 'position',
      position: { x: 90, y: 20 },
      dragging: true,
    }]));
    expect(result.current.edges).toBe(completedEdges);

    act(() => result.current.onNodeDragStop());
    await waitFor(() => expect(result.current.edges).not.toBe(completedEdges));
    expect(result.current.edges.find((edge) => edge.id === '["start","done","on_success","main",0]')?.data?.geometry?.points[0])
      .toEqual({ x: 240, y: 124 });
    expect(testState.layout).toHaveBeenCalledTimes(1);
  });
});

describe('useFlowNodes getRouteOptions', () => {
  function commandRoutingNodes(customHandlers: FlowGraphNode['data']['customHandlers']): FlowGraphNode[] {
    return [
      {
        id: 'cmd-1', type: 'flowNode', position: { x: 0, y: 0 },
        data: {
          id: 'cmd-1', nodeKind: 'command', edgeDirection: 'TB', onSuccess: 'end-1',
          customHandlers,
        },
      },
      {
        id: 'end-1', type: 'flowNode', position: { x: 0, y: 164 },
        data: { id: 'end-1', nodeKind: 'terminal', edgeDirection: 'TB' },
      },
    ];
  }

  it('offers command custom handlers alongside on_success so a removed custom edge can be reconnected', () => {
    const { result } = renderHook(() => useLayoutHarness(false));
    act(() => result.current.setNodes(() => commandRoutingNodes([
      { name: 'on_clarify', transition: 'end-1', maxLoopCount: null, sessionPolicy: '' },
      { name: 'on_submit', transition: 'end-1', maxLoopCount: null, sessionPolicy: '' },
    ])));

    const commandNode = result.current.nodes.find((node) => node.id === 'cmd-1');
    expect(result.current.getRouteOptions(commandNode)).toEqual([
      { value: 'on_success', label: 'on_success' },
      { value: 'on_clarify', label: 'on_clarify' },
    ]);
  });

  it('keeps only on_success for a command node without custom handlers', () => {
    const { result } = renderHook(() => useLayoutHarness(false));
    act(() => result.current.setNodes(() => commandRoutingNodes([])));

    const commandNode = result.current.nodes.find((node) => node.id === 'cmd-1');
    expect(result.current.getRouteOptions(commandNode)).toEqual([
      { value: 'on_success', label: 'on_success' },
    ]);
  });

  it('offers command on_rework for reconnect only when it is already wired', () => {
    const { result } = renderHook(() => useLayoutHarness(false));
    act(() => result.current.setNodes(() => commandRoutingNodes([]).map((node) => (
      node.id === 'cmd-1'
        ? {
          ...node,
          data: {
            ...node.data,
            onRework: { transition: 'end-1', maxLoopCount: 2, keepChanges: true, sessionPolicy: 'resume_previous_session' },
          },
        }
        : node
    ))));

    const commandNode = result.current.nodes.find((node) => node.id === 'cmd-1');
    expect(result.current.getRouteOptions(commandNode)).toEqual([
      { value: 'on_success', label: 'on_success' },
      { value: 'on_rework', label: 'on_rework' },
    ]);
  });

  it('offers existing custom handlers of a gate so a removed custom edge can be reconnected', () => {
    const { result } = renderHook(() => useLayoutHarness(false));
    act(() => result.current.setNodes(() => [
      {
        id: 'approval-1', type: 'flowNode', position: { x: 0, y: 0 },
        data: {
          id: 'approval-1', nodeKind: 'human_approval', edgeDirection: 'TB', onApprove: 'end-1',
          customHandlers: [{ name: 'on_clarify', transition: 'end-1', maxLoopCount: null, sessionPolicy: '' }],
        },
      },
      {
        id: 'end-1', type: 'flowNode', position: { x: 0, y: 164 },
        data: { id: 'end-1', nodeKind: 'terminal', edgeDirection: 'TB' },
      },
    ]));

    const gateNode = result.current.nodes.find((node) => node.id === 'approval-1');
    expect(result.current.getRouteOptions(gateNode)).toEqual([
      { value: 'on_approve', label: 'on_approve' },
      { value: 'on_rework', label: 'on_rework' },
      { value: 'on_clarify', label: 'on_clarify' },
    ]);
  });
});

// Регрессия: rename ноды должен переписывать node_id в execution_context /
// expected_mutations. До фикса ссылка оставалась на старый id, sync human_input
// больше не видел источник в предшественниках и молча удалял artifact_ref.
describe('renameSelectedNodeId — ссылки node_id', () => {
  it('переписывает node_id в execution_context и expected_mutations', async () => {
    const { result } = renderHook(() => useLayoutHarness(false));
    const nodes: FlowGraphNode[] = [
      {
        id: 'writer', type: 'flowNode', position: { x: 0, y: 0 },
        data: {
          id: 'writer', nodeKind: 'ai', onSuccess: 'gate',
          producedArtifacts: [{ scope: 'run', path: 'out/report.md', required: true }],
        },
      },
      {
        id: 'gate', type: 'flowNode', position: { x: 0, y: 164 },
        data: {
          id: 'gate', nodeKind: 'human_input', onSubmit: 'audit',
          executionContext: [{
            type: 'artifact_ref', required: true, scope: 'run', path: 'out/report.md',
            node_id: 'writer', modifiable: true, transfer_mode: 'by_ref',
          }],
          producedArtifacts: [{ scope: 'run', path: 'out/report.md', required: true }],
        },
      },
      {
        id: 'audit', type: 'flowNode', position: { x: 0, y: 328 },
        data: {
          id: 'audit', nodeKind: 'command', onSuccess: 'done',
          expectedMutations: [{ scope: 'project', path: 'src/**', node_id: 'writer', required: true }],
        },
      },
      {
        id: 'done', type: 'flowNode', position: { x: 0, y: 492 },
        data: { id: 'done', nodeKind: 'terminal' },
      },
    ];

    act(() => result.current.setNodes(() => nodes));
    await act(async () => { await new Promise((resolve) => setTimeout(resolve, 0)); });
    act(() => result.current.setSelectedNodeId('writer'));
    act(() => result.current.renameSelectedNodeId('writer-v2'));
    await act(async () => { await new Promise((resolve) => setTimeout(resolve, 0)); });

    const gate = result.current.nodes.find((node) => node.id === 'gate');
    const audit = result.current.nodes.find((node) => node.id === 'audit');
    const ctxEntry = (gate?.data?.executionContext ?? []).find((entry) => entry.path === 'out/report.md');

    expect(result.current.nodes.some((node) => node.id === 'writer-v2')).toBe(true);
    expect(ctxEntry?.node_id).toBe('writer-v2');
    // sync не стёр запись после rename: источник по-прежнему предшественник
    expect(ctxEntry?.modifiable).toBe(true);
    expect(audit?.data?.expectedMutations?.[0]?.node_id).toBe('writer-v2');
  });
});

// Регрессия: удаление ноды должно убирать ссылки node_id из execution_context /
// expected_mutations остальных нод — битые ссылки не ловит ни один валидатор.
describe('removeNodeById — ссылки node_id', () => {
  it('убирает execution_context/expected_mutations записи со ссылкой на удалённую ноду', async () => {
    const { result } = renderHook(() => useLayoutHarness(false));
    const nodes: FlowGraphNode[] = [
      {
        id: 'writer', type: 'flowNode', position: { x: 0, y: 0 },
        data: {
          id: 'writer', nodeKind: 'ai', onSuccess: 'gate',
          producedArtifacts: [{ scope: 'run', path: 'out/report.md', required: true }],
        },
      },
      {
        id: 'gate', type: 'flowNode', position: { x: 0, y: 164 },
        data: {
          id: 'gate', nodeKind: 'human_input', onSubmit: 'reader',
          executionContext: [{
            type: 'artifact_ref', required: true, scope: 'run', path: 'out/report.md',
            node_id: 'writer', modifiable: true, transfer_mode: 'by_ref',
          }],
          producedArtifacts: [{ scope: 'run', path: 'out/report.md', required: true }],
        },
      },
      {
        id: 'reader', type: 'flowNode', position: { x: 0, y: 328 },
        data: {
          id: 'reader', nodeKind: 'command', onSuccess: 'done',
          executionContext: [{
            type: 'artifact_ref', required: true, scope: 'run', path: 'out/report.md',
            node_id: 'writer', transfer_mode: 'by_ref',
          }],
          expectedMutations: [{ scope: 'project', path: 'src/**', node_id: 'writer', required: true }],
        },
      },
      {
        id: 'done', type: 'flowNode', position: { x: 0, y: 492 },
        data: { id: 'done', nodeKind: 'terminal' },
      },
    ];

    act(() => result.current.setNodes(() => nodes));
    await act(async () => { await new Promise((resolve) => setTimeout(resolve, 0)); });
    act(() => result.current.removeNodeById('writer'));
    await act(async () => { await new Promise((resolve) => setTimeout(resolve, 0)); });

    const gate = result.current.nodes.find((node) => node.id === 'gate');
    const reader = result.current.nodes.find((node) => node.id === 'reader');

    expect(result.current.nodes.some((node) => node.id === 'writer')).toBe(false);
    expect(gate?.data?.executionContext).toEqual([]);
    expect(reader?.data?.executionContext).toEqual([]);
    expect(reader?.data?.expectedMutations).toEqual([]);
  });
});
