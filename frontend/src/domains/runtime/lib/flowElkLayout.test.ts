import BundledElk from 'elkjs/lib/elk.bundled';
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest';

import {
  alignLinearPrimaryChains,
  alignPrimaryForwardChains,
  buildElkLayoutGraph,
  buildElkLayoutEdges,
  buildFlowLayoutSignature,
  createElkLayoutEngine,
  finalizeFlowGraphLayout,
  layoutFlowGraphWithElk,
  runFlowGraphElkLayout,
  setElkLayoutEngineFactory,
} from './flowElkLayout';
import type { EdgeDirection, FlowGraphNode } from './types';
import { routeIntersectsNodes } from './workflow-layout';

let restoreElkFactory: (() => void) | undefined;

beforeAll(() => {
  restoreElkFactory = setElkLayoutEngineFactory(() => new BundledElk());
});

afterAll(() => restoreElkFactory?.());

function buildNodes(direction: EdgeDirection): FlowGraphNode[] {
  return [
    {
      id: 'start',
      type: 'flowNode',
      position: { x: 0, y: 0 },
      width: 412,
      height: 168,
      data: { id: 'start', title: 'Start', nodeKind: 'ai', edgeDirection: direction, onSuccess: 'review' },
    },
    {
      id: 'review',
      type: 'flowNode',
      position: { x: 360, y: 0 },
      data: {
        id: 'review',
        title: 'Review',
        nodeKind: 'human_approval',
        edgeDirection: direction,
        onApprove: 'done',
        onRework: { transition: 'start', maxLoopCount: null, keepChanges: null, sessionPolicy: '' },
      },
    },
    {
      id: 'done',
      type: 'flowNode',
      position: { x: 720, y: 0 },
      data: { id: 'done', title: 'Done', nodeKind: 'terminal', edgeDirection: direction },
    },
  ];
}

function expectNoOverlaps(nodes: FlowGraphNode[]): void {
  for (let leftIndex = 0; leftIndex < nodes.length; leftIndex += 1) {
    for (let rightIndex = leftIndex + 1; rightIndex < nodes.length; rightIndex += 1) {
      const left = nodes[leftIndex]!;
      const right = nodes[rightIndex]!;
      const leftWidth = left.width && left.width > 0 ? left.width : 300;
      const leftHeight = left.height && left.height > 0 ? left.height : 104;
      const rightWidth = right.width && right.width > 0 ? right.width : 300;
      const rightHeight = right.height && right.height > 0 ? right.height : 104;
      const separated = left.position.x + leftWidth <= right.position.x
        || right.position.x + rightWidth <= left.position.x
        || left.position.y + leftHeight <= right.position.y
        || right.position.y + rightHeight <= left.position.y;
      expect(separated, `${left.id} and ${right.id} overlap`).toBe(true);
    }
  }
}

describe('flowElkLayout', () => {
  it('constructs the asynchronous ELK API with an injected Web Worker', async () => {
    class EchoWorker {
      onmessage: ((event: MessageEvent) => void) | null = null;

      postMessage(message: { id: number; cmd: string; graph?: unknown }): void {
        queueMicrotask(() => this.onmessage?.({
          data: { id: message.id, data: message.cmd === 'layout' ? message.graph : undefined },
        } as MessageEvent));
      }

      terminate(): void {}
    }

    const engine = createElkLayoutEngine(EchoWorker as unknown as new () => Worker);
    const graph = { id: 'root', children: [] };

    await expect(engine.layout(graph)).resolves.toEqual(graph);
    engine.terminateWorker();
  });

  it.each(['error', 'messageerror'] as const)(
    'rejects pending layouts, terminates, and reports a fatal worker %s',
    async (eventType) => {
      vi.useFakeTimers();
      const fatal = vi.fn();
      class FatalWorker {
        onmessage: ((event: MessageEvent) => void) | null = null;
        onerror: ((event: ErrorEvent) => void) | null = null;
        onmessageerror: ((event: MessageEvent) => void) | null = null;
        terminate = vi.fn();

        postMessage(message: { cmd: string }): void {
          if (message.cmd !== 'layout') return;
          queueMicrotask(() => {
            if (eventType === 'error') {
              this.onerror?.({ error: new Error('worker crashed'), message: 'worker crashed' } as ErrorEvent);
            } else {
              this.onmessageerror?.({ data: 'invalid worker response' } as MessageEvent);
            }
          });
        }
      }
      const worker = new FatalWorker();
      const engine = createElkLayoutEngine(
        class { constructor() { return worker; } } as unknown as new () => Worker,
        { timeoutMs: 1_000, onFatal: fatal },
      );
      let rejection: unknown;
      void engine.layout({ id: 'root' }).catch((error: unknown) => { rejection = error; });

      await Promise.resolve();
      await vi.runAllTimersAsync();

      expect(rejection).toBeInstanceOf(Error);
      expect(worker.terminate).toHaveBeenCalledTimes(1);
      expect(fatal).toHaveBeenCalledTimes(1);
    },
  );

  it('times out a silent worker, rejecting pending layouts and terminating it', async () => {
    vi.useFakeTimers();
    const fatal = vi.fn();
    class SilentWorker {
      onmessage: ((event: MessageEvent) => void) | null = null;
      onerror: ((event: ErrorEvent) => void) | null = null;
      onmessageerror: ((event: MessageEvent) => void) | null = null;
      terminate = vi.fn();
      postMessage(): void {}
    }
    const worker = new SilentWorker();
    const engine = createElkLayoutEngine(
      class { constructor() { return worker; } } as unknown as new () => Worker,
      { timeoutMs: 25, onFatal: fatal },
    );
    let rejection: unknown;
    void engine.layout({ id: 'root' }).catch((error: unknown) => { rejection = error; });

    await vi.advanceTimersByTimeAsync(26);

    expect(rejection).toMatchObject({ message: expect.stringContaining('timed out') });
    expect(worker.terminate).toHaveBeenCalledTimes(1);
    expect(fatal).toHaveBeenCalledTimes(1);
    vi.useRealTimers();
  });

  it('recreates the singleton after a fatal worker failure', async () => {
    let constructionCount = 0;
    class RecoveringWorker {
      onmessage: ((event: MessageEvent) => void) | null = null;
      onerror: ((event: ErrorEvent) => void) | null = null;
      onmessageerror: ((event: MessageEvent) => void) | null = null;
      private readonly attempt = ++constructionCount;

      postMessage(message: { id: number; cmd: string; graph?: unknown }): void {
        if (this.attempt === 1) {
          throw new Error('first worker crashed');
        } else if (message.cmd === 'register') {
          queueMicrotask(() => this.onmessage?.({ data: { id: message.id } } as MessageEvent));
        } else {
          queueMicrotask(() => this.onmessage?.({
            data: { id: message.id, data: message.graph },
          } as MessageEvent));
        }
      }

      terminate(): void {}
    }
    const restore = setElkLayoutEngineFactory((onFatal) => createElkLayoutEngine(
      RecoveringWorker as unknown as new () => Worker,
      { timeoutMs: 1_000, onFatal },
    ));
    const nodes = buildNodes('TB');

    await expect(runFlowGraphElkLayout(nodes, 'TB')).rejects.toThrow('first worker crashed');
    await expect(runFlowGraphElkLayout(nodes, 'TB')).resolves.toMatchObject({
      nodes: expect.arrayContaining([expect.objectContaining({ id: 'start' })]),
    });
    expect(constructionCount).toBe(2);
    restore();
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('passes every acyclic custom fork/join edge to ELK with longest-path ranks', () => {
    const custom = (name: string, transition: string) => ({
      name, transition, maxLoopCount: null, sessionPolicy: '' as const,
    });
    const node = (id: string, data: FlowGraphNode['data'] = { id, nodeKind: 'ai' }): FlowGraphNode => ({
      id,
      type: 'flowNode',
      position: { x: 0, y: 0 },
      data: { id, nodeKind: 'ai', edgeDirection: 'TB', ...data },
    });
    const nodes = [
      node('A', { id: 'A', nodeKind: 'ai', customHandlers: [
        custom('on_branch_b', 'B'), custom('on_branch_c', 'C'),
      ] }),
      node('B', { id: 'B', nodeKind: 'ai', customHandlers: [custom('on_join_b', 'D')] }),
      node('C', { id: 'C', nodeKind: 'ai', onSuccess: 'E' }),
      node('D'),
      node('E', { id: 'E', nodeKind: 'ai', customHandlers: [custom('on_join_e', 'D')] }),
    ];

    const edges = buildElkLayoutEdges(nodes);
    const join = edges.find((edge) => edge.source === 'E' && edge.target === 'D');
    const elkGraph = buildElkLayoutGraph(nodes, edges, 'TB');

    expect(join).toMatchObject({
      data: { layoutKind: 'forward', routingKind: 'forward', sourceRank: 2, targetRank: 3 },
    });
    expect(elkGraph.edges?.map((edge) => edge.id)).toContain(join?.id);
  });

  it('aligns a collision-free linear primary chain on one TB axis', () => {
    const nodes: FlowGraphNode[] = [
      {
        id: 'approval',
        type: 'flowNode',
        position: { x: 0, y: 0 },
        width: 300,
        height: 104,
        data: {
          id: 'approval',
          nodeKind: 'human_approval',
          edgeDirection: 'TB',
          onApprove: 'executor',
        },
      },
      {
        id: 'executor',
        type: 'flowNode',
        position: { x: 190, y: 244 },
        width: 300,
        height: 104,
        data: {
          id: 'executor',
          nodeKind: 'ai',
          edgeDirection: 'TB',
          onSuccess: 'next-gate',
        },
      },
      {
        id: 'next-gate',
        type: 'flowNode',
        position: { x: 190, y: 488 },
        width: 300,
        height: 104,
        data: { id: 'next-gate', nodeKind: 'human_approval', edgeDirection: 'TB' },
      },
    ];

    const result = alignLinearPrimaryChains(nodes, 'TB');

    expect(result.map((node) => node.position.x)).toEqual([0, 0, 0]);
  });

  it('keeps a linear target and its rank neighbour unchanged when the axis is occupied', () => {
    const nodes: FlowGraphNode[] = [
      {
        id: 'source',
        type: 'flowNode',
        position: { x: 200, y: 0 },
        width: 300,
        height: 104,
        data: {
          id: 'source',
          nodeKind: 'ai',
          edgeDirection: 'TB',
          onSuccess: 'target',
        },
      },
      {
        id: 'side-root',
        type: 'flowNode',
        position: { x: 0, y: 0 },
        width: 300,
        height: 104,
        data: {
          id: 'side-root',
          nodeKind: 'ai',
          edgeDirection: 'TB',
          onSuccess: 'neighbour',
        },
      },
      {
        id: 'neighbour',
        type: 'flowNode',
        position: { x: 0, y: 244 },
        width: 300,
        height: 104,
        data: { id: 'neighbour', nodeKind: 'ai', edgeDirection: 'TB' },
      },
      {
        id: 'target',
        type: 'flowNode',
        position: { x: 380, y: 244 },
        width: 300,
        height: 104,
        data: { id: 'target', nodeKind: 'ai', edgeDirection: 'TB' },
      },
    ];

    const result = alignLinearPrimaryChains(nodes, 'TB');
    const byId = new Map(result.map((node) => [node.id, node]));

    expect(byId.get('target')?.position.x).toBe(380);
    expect(byId.get('neighbour')?.position.x).toBe(0);
  });

  it('aligns a single primary chain with the downstream fork axis in TB layout', () => {
    const nodes: FlowGraphNode[] = [
      {
        id: 'side-root',
        type: 'flowNode',
        position: { x: -15, y: 0 },
        width: 300,
        height: 104,
        data: {
          id: 'side-root',
          nodeKind: 'ai',
          edgeDirection: 'TB',
          onSuccess: 'side-task',
        },
      },
      {
        id: 'analysis',
        type: 'flowNode',
        position: { x: 350, y: 0 },
        width: 300,
        height: 104,
        data: {
          id: 'analysis',
          nodeKind: 'ai',
          edgeDirection: 'TB',
          onSuccess: 'approval',
        },
      },
      {
        id: 'side-task',
        type: 'flowNode',
        position: { x: -15, y: 244 },
        width: 300,
        height: 104,
        data: { id: 'side-task', nodeKind: 'ai', edgeDirection: 'TB' },
      },
      {
        id: 'approval',
        type: 'flowNode',
        position: { x: 350, y: 244 },
        width: 300,
        height: 104,
        data: {
          id: 'approval',
          nodeKind: 'human_input',
          edgeDirection: 'TB',
          onSubmit: 'decision',
        },
      },
      {
        id: 'decision',
        type: 'flowNode',
        position: { x: 270, y: 488 },
        width: 300,
        height: 104,
        data: {
          id: 'decision',
          nodeKind: 'ai',
          edgeDirection: 'TB',
          customHandlers: [
            { name: 'on_addendum', transition: 'addendum', maxLoopCount: null, sessionPolicy: '' },
            { name: 'on_inline', transition: 'inline', maxLoopCount: null, sessionPolicy: '' },
          ],
        },
      },
      {
        id: 'addendum',
        type: 'flowNode',
        position: { x: 80, y: 732 },
        width: 300,
        height: 104,
        data: {
          id: 'addendum',
          nodeKind: 'ai',
          edgeDirection: 'TB',
          onSuccess: 'join',
        },
      },
      {
        id: 'inline',
        type: 'flowNode',
        position: { x: 460, y: 732 },
        width: 300,
        height: 104,
        data: {
          id: 'inline',
          nodeKind: 'ai',
          edgeDirection: 'TB',
          onSuccess: 'join',
        },
      },
      {
        id: 'join',
        type: 'flowNode',
        position: { x: 270, y: 976 },
        width: 300,
        height: 104,
        data: { id: 'join', nodeKind: 'human_approval', edgeDirection: 'TB' },
      },
    ];

    const result = alignPrimaryForwardChains(nodes, 'TB');
    const byId = new Map(result.map((node) => [node.id, node]));
    const centerX = (id: string) => {
      const node = byId.get(id)!;
      return node.position.x + (node.width ?? 300) / 2;
    };

    expect(centerX('analysis')).toBe(centerX('decision'));
    expect(centerX('approval')).toBe(centerX('decision'));
    expect(byId.get('side-task')!.position.x + 300 + 80)
      .toBeLessThanOrEqual(byId.get('approval')!.position.x);
    expect(byId.get('decision')?.position).toEqual({ x: 270, y: 488 });
    expect(byId.get('addendum')?.position).toEqual({ x: 80, y: 732 });
    expect(byId.get('inline')?.position).toEqual({ x: 460, y: 732 });
    expect(centerX('decision')).toBe((centerX('addendum') + centerX('inline')) / 2);
  });

  it('does not partially move a chain when an earlier aligned rank blocks it', () => {
    const node = (
      id: string,
      x: number,
      y: number,
      data: FlowGraphNode['data'],
    ): FlowGraphNode => ({
      id,
      type: 'flowNode',
      position: { x, y },
      width: 300,
      height: 104,
      data: { id, nodeKind: 'ai', edgeDirection: 'TB', ...data },
    });
    const nodes: FlowGraphNode[] = [
      node('first-root', 0, 0, { onSuccess: 'first-entry' }),
      node('second-root', 380, 0, { onSuccess: 'blocked-entry' }),
      node('first-entry', 0, 244, { onSubmit: 'first-fork' }),
      node('blocked-entry', 380, 244, { onSuccess: 'blocked-middle' }),
      node('first-fork', 0, 488, {
        customHandlers: [
          { name: 'on_left', transition: 'first-left', maxLoopCount: null, sessionPolicy: '' },
          { name: 'on_right', transition: 'first-right', maxLoopCount: null, sessionPolicy: '' },
        ],
      }),
      node('blocked-middle', 380, 488, { onSuccess: 'blocked-tail' }),
      node('first-left', -380, 732, {}),
      node('first-right', 0, 732, {}),
      node('blocked-tail', 380, 732, { onSubmit: 'second-fork' }),
      node('second-fork', 200, 976, {
        customHandlers: [
          { name: 'on_left', transition: 'second-left', maxLoopCount: null, sessionPolicy: '' },
          { name: 'on_right', transition: 'second-right', maxLoopCount: null, sessionPolicy: '' },
        ],
      }),
      node('second-left', 10, 1220, {}),
      node('second-right', 390, 1220, {}),
    ];
    const originalPositions = Object.fromEntries(nodes.map((item) => [item.id, item.position]));

    const result = alignPrimaryForwardChains(nodes, 'TB');
    const positions = Object.fromEntries(result.map((item) => [item.id, item.position]));

    expect(positions['blocked-entry']).toEqual(originalPositions['blocked-entry']);
    expect(positions['blocked-middle']).toEqual(originalPositions['blocked-middle']);
    expect(positions['blocked-tail']).toEqual(originalPositions['blocked-tail']);
    expect(positions['first-fork']).toEqual(originalPositions['first-fork']);
  });

  it.each([
    ['LR', 'RIGHT'],
    ['TB', 'DOWN'],
  ] as const)('maps %s to ELK %s and models the visible fixed handles', (direction, elkDirection) => {
    const nodes = buildNodes(direction);
    const graph = buildElkLayoutGraph(nodes, buildElkLayoutEdges(nodes), direction);

    expect(graph.layoutOptions).toEqual({
      'elk.algorithm': 'layered',
      'elk.direction': elkDirection,
      'elk.edgeRouting': 'ORTHOGONAL',
      'elk.spacing.nodeNode': '80',
      'elk.layered.spacing.nodeNodeBetweenLayers': '140',
      'elk.layered.spacing.edgeNodeBetweenLayers': '80',
      'elk.layered.nodePlacement.strategy': 'SIMPLE',
    });
    expect(graph.children).toHaveLength(3);
    expect(graph.children?.[0]).toMatchObject({
      id: 'start',
      width: 412,
      height: 168,
      layoutOptions: { 'org.eclipse.elk.portConstraints': 'FIXED_ORDER' },
    });
    expect(graph.children?.[1]).toMatchObject({ id: 'review', width: 300, height: 104 });

    const expectedSides = direction === 'LR'
      ? ['WEST', 'EAST', 'NORTH', 'NORTH', 'SOUTH', 'SOUTH']
      : ['NORTH', 'SOUTH', 'WEST', 'WEST', 'EAST', 'EAST'];
    for (const child of graph.children ?? []) {
      const ports = child.ports ?? [];
      expect(child.layoutOptions).toEqual({ 'org.eclipse.elk.portConstraints': 'FIXED_ORDER' });
      expect(ports).toHaveLength(6);
      expect(ports.map((port) => port.id)).toEqual([
        `${child.id}::main-target`,
        `${child.id}::main-source`,
        `${child.id}::${direction === 'LR' ? 'loop-target' : 'rework-target'}`,
        `${child.id}::${direction === 'LR' ? 'loop-source' : 'rework-source'}`,
        `${child.id}::${direction === 'LR' ? 'rework-target' : 'loop-target'}`,
        `${child.id}::${direction === 'LR' ? 'rework-source' : 'loop-source'}`,
      ]);
      expect(ports.map((port) => port.layoutOptions?.['org.eclipse.elk.port.side'])).toEqual(expectedSides);
      expect(ports.some((port) => port.id?.includes('easy-connect'))).toBe(false);
    }

    expect(graph.edges).toEqual([
      {
        id: '["start","review","on_success","main",0]',
        sources: ['start::main-source'],
        targets: ['review::main-target'],
      },
      {
        id: '["review","done","on_approve","main",0]',
        sources: ['review::main-source'],
        targets: ['done::main-target'],
      },
    ]);
  });

  it.each(['LR', 'TB'] as const)('returns finite, non-overlapping %s positions from ELK', async (direction) => {
    const result = await layoutFlowGraphWithElk(buildNodes(direction), direction);

    expect(result.nodes).toHaveLength(3);
    expect(result.edges).toHaveLength(3);
    expect(result.nodes.every((node) => (
      Number.isFinite(node.position.x) && Number.isFinite(node.position.y)
    ))).toBe(true);
    expect(result.nodes.every((node) => node.data.edgeDirection === direction)).toBe(true);
    expectNoOverlaps(result.nodes);
    expect(result.nodes.map((node) => node.data.workflowRank)).toEqual([0, 1, 2]);
    expect(result.edges.filter((edge) => edge.data?.layoutKind === 'forward').every((edge) => (
      edge.data?.geometry
      && !routeIntersectsNodes(
        edge.data.geometry.points,
        result.nodes,
        new Set([edge.source, edge.target]),
        1,
      )
      && !routeIntersectsNodes(edge.data.geometry.points, result.nodes, new Set(), 0)
    ))).toBe(true);
  });

  it('sanitizes non-finite input positions before ELK and edge routing', async () => {
    const nodes = buildNodes('TB').map((node, index) => ({
      ...node,
      position: index === 0
        ? { x: Number.NaN, y: 0 }
        : index === 1
          ? { x: Number.NEGATIVE_INFINITY, y: Number.POSITIVE_INFINITY }
          : { x: 720, y: Number.NaN },
    }));

    const result = await layoutFlowGraphWithElk(nodes, 'TB');

    expect(result.nodes.every((node) => (
      Number.isFinite(node.position.x) && Number.isFinite(node.position.y)
    ))).toBe(true);
    expect(result.edges.every((edge) => (
      edge.data?.geometry?.points.every((point) => (
        Number.isFinite(point.x) && Number.isFinite(point.y)
      ))
    ))).toBe(true);
  });

  it('sanitizes non-finite coordinates returned by the ELK worker before routing', async () => {
    const restore = setElkLayoutEngineFactory(() => ({
      layout: async (graph: { children?: Array<Record<string, unknown>> }) => ({
        ...graph,
        children: graph.children?.map((child) => ({
          ...child,
          x: Number.NaN,
          y: Number.POSITIVE_INFINITY,
        })),
      }),
      terminateWorker: () => undefined,
    }) as never);

    try {
      const raw = await runFlowGraphElkLayout(buildNodes('TB'), 'TB');
      const firstPositions = raw.nodes.map((node) => ({ ...node.position }));
      const repeated = await runFlowGraphElkLayout(buildNodes('TB'), 'TB');
      const finalized = finalizeFlowGraphLayout(raw);

      expect(raw.nodes.every((node) => (
        Number.isFinite(node.position.x) && Number.isFinite(node.position.y)
      ))).toBe(true);
      expect(repeated.nodes.map((node) => node.position)).toEqual(firstPositions);
      expect(finalized.edges.every((edge) => edge.data?.geometry?.points.every((point) => (
        Number.isFinite(point.x) && Number.isFinite(point.y)
      )))).toBe(true);
    } finally {
      restore();
    }
  });

  it('keeps layout signature and node positions unchanged when feedback is added', async () => {
    const withFeedback = buildNodes('TB');
    const withoutFeedback = withFeedback.map((node) => node.id === 'review'
      ? {
          ...node,
          data: {
            ...node.data,
            onRework: { transition: '', maxLoopCount: null, keepChanges: null, sessionPolicy: '' },
          },
        }
      : node);

    expect(buildFlowLayoutSignature(withFeedback)).toBe(buildFlowLayoutSignature(withoutFeedback));

    const before = await layoutFlowGraphWithElk(withoutFeedback, 'TB');
    const after = await layoutFlowGraphWithElk(withFeedback, 'TB');
    const positions = (nodes: FlowGraphNode[]) => Object.fromEntries(
      nodes.map((node) => [node.id, node.position]),
    );

    expect(positions(after.nodes)).toEqual(positions(before.nodes));
    expect(after.edges.some((edge) => edge.data?.label === 'on_rework')).toBe(true);
  });

  it('keeps secondary fork branches straight after rank-band normalization', async () => {
    const nodes: FlowGraphNode[] = [
      {
        id: 'ai-decide-prd-format',
        type: 'flowNode',
        position: { x: 0, y: 0 },
        width: 300,
        height: 104,
        data: {
          id: 'ai-decide-prd-format',
          nodeKind: 'ai',
          edgeDirection: 'TB',
          customHandlers: [
            { name: 'on_addendum', transition: 'ai-update-prd-addendum', maxLoopCount: null, sessionPolicy: '' },
            { name: 'on_inline', transition: 'ai-update-prd-inline', maxLoopCount: null, sessionPolicy: '' },
          ],
        },
      },
      {
        id: 'ai-update-prd-addendum',
        type: 'flowNode',
        position: { x: 0, y: 0 },
        width: 300,
        height: 104,
        data: { id: 'ai-update-prd-addendum', nodeKind: 'ai', edgeDirection: 'TB' },
      },
      {
        id: 'ai-update-prd-inline',
        type: 'flowNode',
        position: { x: 0, y: 0 },
        width: 300,
        height: 104,
        data: { id: 'ai-update-prd-inline', nodeKind: 'ai', edgeDirection: 'TB' },
      },
    ];

    const result = await layoutFlowGraphWithElk(nodes, 'TB');
    const branches = result.edges.filter((edge) => edge.source === 'ai-decide-prd-format');

    expect(branches).toHaveLength(2);
    branches.forEach((edge) => {
      const points = edge.data?.geometry?.points ?? [];
      expect(points).toHaveLength(4);
      expect(points[0]?.x).toBe(points[1]?.x);
      expect(points[1]?.y).toBe(points[2]?.y);
      expect(points[2]?.x).toBe(points[3]?.x);
      expect(routeIntersectsNodes(
        points,
        result.nodes,
        new Set([edge.source, edge.target]),
        12,
      )).toBe(false);
      expect(routeIntersectsNodes(points, result.nodes, new Set(), 0)).toBe(false);
    });
  });
});
