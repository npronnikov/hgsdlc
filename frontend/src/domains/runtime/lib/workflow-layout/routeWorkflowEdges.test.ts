import { describe, expect, it } from 'vitest';

import type { CustomHandler, FlowGraphEdge, FlowGraphNode, FlowNodeData, ReworkHandler } from '../types';
import { routeIntersectsNodes } from './geometry';
import {
  buildWorkflowLayoutSignature,
  buildWorkflowRoutingInputSignature,
  routeWorkflowGraph,
} from './routeWorkflowEdges';

const rework = (transition: string): ReworkHandler => ({
  transition,
  maxLoopCount: 3,
  keepChanges: true,
  sessionPolicy: 'resume_previous_session',
});

const handler = (name: string, transition: string): CustomHandler => ({
  name,
  transition,
  maxLoopCount: null,
  sessionPolicy: '',
});

function graphNode(
  id: string,
  rank: number,
  x: number,
  data: Partial<FlowNodeData> = {},
): FlowGraphNode {
  return {
    id,
    type: 'flowNode',
    position: { x, y: rank * 180 },
    width: 300,
    height: 104,
    data: { id, nodeKind: 'ai', edgeDirection: 'TB', ...data },
  };
}

function collinearOverlapLength(
  leftStart: { x: number; y: number },
  leftEnd: { x: number; y: number },
  rightStart: { x: number; y: number },
  rightEnd: { x: number; y: number },
): number {
  if (leftStart.x === leftEnd.x && rightStart.x === rightEnd.x && leftStart.x === rightStart.x) {
    return Math.max(0, Math.min(
      Math.max(leftStart.y, leftEnd.y),
      Math.max(rightStart.y, rightEnd.y),
    ) - Math.max(
      Math.min(leftStart.y, leftEnd.y),
      Math.min(rightStart.y, rightEnd.y),
    ));
  }
  if (leftStart.y === leftEnd.y && rightStart.y === rightEnd.y && leftStart.y === rightStart.y) {
    return Math.max(0, Math.min(
      Math.max(leftStart.x, leftEnd.x),
      Math.max(rightStart.x, rightEnd.x),
    ) - Math.max(
      Math.min(leftStart.x, leftEnd.x),
      Math.min(rightStart.x, rightEnd.x),
    ));
  }
  return 0;
}

function routesHaveLongOverlap(left: FlowGraphEdge, right: FlowGraphEdge): boolean {
  const leftPoints = left.data?.geometry?.points ?? [];
  const rightPoints = right.data?.geometry?.points ?? [];
  return leftPoints.slice(1).some((leftEnd, leftIndex) => (
    rightPoints.slice(1).some((rightEnd, rightIndex) => (
      collinearOverlapLength(
        leftPoints[leftIndex]!,
        leftEnd,
        rightPoints[rightIndex]!,
        rightEnd,
      ) > 24
    ))
  ));
}

function mixedWorkflow(): FlowGraphNode[] {
  return [
    graphNode('start', 0, 300, {
      isStart: true,
      onSuccess: 'analysis-left',
      customHandlers: [handler('on_proceed', 'analysis-right')],
    }),
    graphNode('analysis-left', 1, 0, { onSuccess: 'impact-left' }),
    graphNode('analysis-right', 1, 600, { onSuccess: 'impact-right' }),
    graphNode('impact-left', 2, 0, { onSuccess: 'join' }),
    graphNode('impact-right', 2, 600, { onSuccess: 'join' }),
    graphNode('join', 3, 300, { onSuccess: 'input-gate' }),
    graphNode('input-gate', 4, 300, {
      nodeKind: 'human_input',
      onSubmit: 'draft',
      onRework: rework('join'),
    }),
    graphNode('draft', 5, 300, { onSuccess: 'approval-gate' }),
    graphNode('approval-gate', 6, 300, {
      nodeKind: 'human_approval',
      onApprove: 'build-left',
      onRework: rework('draft'),
      customHandlers: [handler('on_proceed', 'build-right')],
    }),
    graphNode('build-left', 7, 0, {
      onSuccess: 'build-join',
      onRework: rework('analysis-left'),
      customHandlers: [handler('on_inline', 'build-right')],
    }),
    graphNode('build-right', 7, 600, {
      onSuccess: 'build-join',
      onRework: rework('impact-right'),
    }),
    graphNode('build-join', 8, 300, { onSuccess: 'test' }),
    graphNode('test', 9, 300, { onSuccess: 'final-gate', onFailure: 'terminal' }),
    graphNode('final-gate', 10, 300, {
      nodeKind: 'human_approval',
      onApprove: 'terminal',
      onRework: rework('start'),
    }),
    graphNode('terminal', 11, 300, { nodeKind: 'terminal', isTerminal: true }),
  ];
}

describe('routeWorkflowGraph', () => {
  it('assembles a mixed workflow with forward, lateral, local, and global routes', () => {
    const nodes = mixedWorkflow();
    const result = routeWorkflowGraph(nodes);
    const feedback = result.edges.filter((edge) => edge.data?.layoutKind === 'feedback');
    const lateral = result.edges.find((edge) => edge.data?.routingKind === 'lateral');

    expect(result.nodes).toHaveLength(15);
    expect(result.edges).toHaveLength(23);
    expect(result.edges.filter((edge) => edge.data?.layoutKind === 'forward').every((edge) => (
      edge.sourceHandle === 'main-source' && edge.targetHandle === 'main-target'
    ))).toBe(true);
    expect(lateral).toMatchObject({
      source: 'build-left',
      target: 'build-right',
      data: { semantic: 'inline', routingKind: 'lateral' },
    });
    expect(feedback.map((edge) => edge.data?.routingKind)).toEqual(expect.arrayContaining([
      'feedback-local',
      'feedback-global',
    ]));
    expect(new Set(feedback.map((edge) => edge.data?.feedbackSide))).toEqual(new Set(['left', 'right']));
    expect(feedback.every((edge) => {
      const side = edge.data?.feedbackSide;
      return side === 'left'
        ? edge.sourceHandle === 'rework-source' && edge.targetHandle === 'rework-target'
        : edge.sourceHandle === 'loop-source' && edge.targetHandle === 'loop-target';
    })).toBe(true);
    expect(feedback.every((edge) => (
      edge.data?.geometry
      && !routeIntersectsNodes(
        edge.data.geometry.points,
        nodes,
        new Set([edge.source, edge.target]),
        12,
      )
    ))).toBe(true);
  });

  it('is deterministic and keeps its layout signature when feedback changes', () => {
    const nodes = mixedWorkflow();
    const withoutFeedback = nodes.map((node) => ({
      ...node,
      data: {
        ...node.data,
        onRework: node.data.onRework ? rework('') : node.data.onRework,
      },
    }));

    expect(routeWorkflowGraph(structuredClone(nodes))).toEqual(routeWorkflowGraph(structuredClone(nodes)));
    expect(buildWorkflowLayoutSignature(nodes)).toBe(buildWorkflowLayoutSignature(withoutFeedback));
    expect(routeWorkflowGraph(nodes).routingSignature).not.toBe(
      routeWorkflowGraph(withoutFeedback).routingSignature,
    );
  });

  it('changes the routing input signature for classification metadata only', () => {
    const nodes = mixedWorkflow();
    const withExplicitFeedback = nodes.map((node) => node.id === 'build-left'
      ? {
          ...node,
          data: {
            ...node.data,
            transitionMetadata: { on_inline: { layoutKind: 'feedback' as const } },
          },
        }
      : node);

    expect(buildWorkflowLayoutSignature(withExplicitFeedback)).toBe(buildWorkflowLayoutSignature(nodes));
    expect(buildWorkflowRoutingInputSignature(withExplicitFeedback))
      .not.toBe(buildWorkflowRoutingInputSignature(nodes));
  });

  it('aligns left-right feedback geometry with top or bottom semantic handles', () => {
    const nodes = [
      {
        ...graphNode('A', 0, 0, { onSuccess: 'B' }),
        position: { x: 0, y: 0 },
        data: { ...graphNode('A', 0, 0).data, edgeDirection: 'LR' as const, onSuccess: 'B' },
      },
      {
        ...graphNode('B', 1, 0, { onRework: rework('A') }),
        position: { x: 400, y: 0 },
        data: { ...graphNode('B', 1, 0).data, edgeDirection: 'LR' as const, onRework: rework('A') },
      },
    ];

    const edge = routeWorkflowGraph(nodes).edges.find((candidate) => candidate.data?.semantic === 'rework')!;
    const geometry = edge.data?.geometry;

    expect(geometry?.side).toBe('top');
    expect(edge).toMatchObject({ sourceHandle: 'loop-source', targetHandle: 'loop-target' });
    expect(geometry?.points[0]).toEqual({ x: 586, y: 0 });
    expect(geometry?.points.at(-1)).toEqual({ x: 114, y: 0 });
  });

  it('routes a lateral edge around another node in the same stage', () => {
    const nodes = [
      graphNode('A', 0, 360, {
        onSuccess: 'B',
        customHandlers: [handler('on_addendum', 'C'), handler('on_proceed', 'D')],
      }),
      graphNode('B', 1, 0, { customHandlers: [handler('on_inline', 'D')] }),
      graphNode('C', 1, 360),
      graphNode('D', 1, 720),
    ];

    const edge = routeWorkflowGraph(nodes).edges.find((candidate) => candidate.data?.semantic === 'inline')!;

    expect(edge.data?.routingKind).toBe('lateral');
    expect(edge.data?.geometry).toBeDefined();
    expect(routeIntersectsNodes(
      edge.data!.geometry!.points,
      nodes,
      new Set(['B', 'D']),
      12,
    )).toBe(false);
  });

  it('precomputes a lateral detour beyond the bounded local corridors', () => {
    const nodes = [
      graphNode('A', 0, 0, {
        customHandlers: [handler('on_inline', 'B')],
        transitionMetadata: { on_inline: { layoutKind: 'secondary' } },
      }),
      graphNode('B', 0, 720),
      {
        ...graphNode('wall', 0, 360),
        position: { x: 360, y: -400 },
        width: 300,
        height: 1_000,
      },
    ];

    const edge = routeWorkflowGraph(nodes).edges[0]!;
    const geometry = edge.data?.geometry;

    expect(edge.data?.routingKind).toBe('lateral');
    expect(geometry).toBeDefined();
    expect(routeIntersectsNodes(
      geometry!.points,
      nodes,
      new Set(['A', 'B']),
      12,
    )).toBe(false);
  });

  it('routes a downward secondary fork as clean vertical-horizontal-vertical branches', () => {
    const nodes = [
      graphNode('decision', 0, 360, {
        customHandlers: [
          handler('on_addendum', 'addendum'),
          handler('on_inline', 'inline'),
        ],
      }),
      graphNode('addendum', 1, 0),
      graphNode('inline', 1, 720),
    ];

    const branches = routeWorkflowGraph(nodes).edges.filter((edge) => (
      edge.source === 'decision'
    ));

    expect(branches).toHaveLength(2);
    expect(branches.every((edge) => edge.data?.layoutKind === 'forward')).toBe(true);
    expect(branches.map((edge) => edge.data?.geometry?.points)).toEqual([
      [
        { x: 510, y: 104 },
        { x: 510, y: 128 },
        { x: 150, y: 128 },
        { x: 150, y: 180 },
      ],
      [
        { x: 510, y: 104 },
        { x: 510, y: 128 },
        { x: 870, y: 128 },
        { x: 870, y: 180 },
      ],
    ]);
  });

  it.each(['TB', 'LR'] as const)('fans ordinary %s fork and join routes out within port clearance', (direction) => {
    const positions = direction === 'TB'
      ? {
          A: { x: 300, y: 0 },
          B: { x: 0, y: 300 },
          C: { x: 600, y: 300 },
          D: { x: 300, y: 600 },
        }
      : {
          A: { x: 0, y: 300 },
          B: { x: 400, y: 0 },
          C: { x: 400, y: 600 },
          D: { x: 800, y: 300 },
        };
    const makeNode = (
      id: keyof typeof positions,
      data: Partial<FlowNodeData> = {},
    ): FlowGraphNode => ({
      ...graphNode(id, 0, 0, { edgeDirection: direction, ...data }),
      position: positions[id],
    });
    const nodes = [
      makeNode('A', {
        onSuccess: 'B',
        customHandlers: [handler('on_proceed', 'C')],
      }),
      makeNode('B', { onSuccess: 'D' }),
      makeNode('C', { onSuccess: 'D' }),
      makeNode('D'),
    ];

    const edges = routeWorkflowGraph(nodes).edges;
    const fork = edges.filter((edge) => edge.source === 'A');
    const join = edges.filter((edge) => edge.target === 'D');

    expect(fork).toHaveLength(2);
    expect(join).toHaveLength(2);
    expect([...fork, ...join].every((edge) => {
      const points = edge.data?.geometry?.points;
      return points
        && points.slice(1).every((point, index) => (
          point.x === points[index]!.x || point.y === points[index]!.y
        ))
        && !routeIntersectsNodes(points, nodes, new Set([edge.source, edge.target]), 12)
        && !routeIntersectsNodes(points, nodes, new Set(), 0);
    }), JSON.stringify(edges.map((edge) => ({
      label: edge.label,
      points: edge.data?.geometry?.points,
    })))).toBe(true);
    expect(routesHaveLongOverlap(fork[0]!, fork[1]!)).toBe(false);
    expect(routesHaveLongOverlap(join[0]!, join[1]!)).toBe(false);

    const flowAxis = direction === 'TB' ? 'y' : 'x';
    const expectedSourcePort = direction === 'TB' ? 104 : 300;
    const expectedTargetPort = direction === 'TB' ? 600 : 800;
    expect(fork.map((edge) => edge.data?.geometry?.points[1]?.[flowAxis]))
      .toEqual([expectedSourcePort + 24, expectedSourcePort + 24]);
    expect(join.map((edge) => edge.data?.geometry?.points.at(-2)?.[flowAxis]))
      .toEqual([expectedTargetPort - 24, expectedTargetPort - 24]);
  });

  it('positions a forward label away from a node beside its long vertical segment', () => {
    const source = { ...graphNode('source', 0, 202, { onSuccess: 'target' }), position: { x: 202, y: 12 } };
    const target = { ...graphNode('target', 3, 202), position: { x: 202, y: 540 } };
    const blocker = { ...graphNode('blocker', 1, 392), position: { x: 392, y: 276 } };

    const edge = routeWorkflowGraph([source, target, blocker]).edges[0]!;
    const position = edge.data?.geometry?.labelPosition;
    const labelWidth = Math.max(56, String(edge.data?.label ?? '').length * 7 + 16);

    expect(position).toBeDefined();
    expect(position!.x + labelWidth / 2).toBeLessThanOrEqual(blocker.position.x);
  });

  it('precomputes a node-safe orthogonal detour for a blocked ordinary forward edge', () => {
    const nodes = [
      { ...graphNode('source', 0, 0, { onSuccess: 'target' }), position: { x: 0, y: 0 } },
      { ...graphNode('blocker', 1, 0), position: { x: 0, y: 216 } },
      { ...graphNode('target', 3, 0), position: { x: 0, y: 540 } },
    ];

    const edge = routeWorkflowGraph(nodes).edges.find((candidate) => candidate.source === 'source')!;
    const geometry = edge.data?.geometry;

    expect(geometry).toBeDefined();
    expect(geometry!.points.slice(1).every((point, index) => (
      point.x === geometry!.points[index]!.x || point.y === geometry!.points[index]!.y
    ))).toBe(true);
    expect(routeIntersectsNodes(
      geometry!.points,
      nodes,
      new Set(['source', 'target']),
      12,
    )).toBe(false);
  });

  it('never routes a backward-positioned semantic forward edge through endpoint interiors', () => {
    const nodes = [
      { ...graphNode('source', 0, 0, { onSuccess: 'target' }), position: { x: 0, y: 200 } },
      { ...graphNode('target', 1, 0), position: { x: 0, y: 0 } },
    ];

    const edge = routeWorkflowGraph(nodes).edges[0]!;
    const points = edge.data?.geometry?.points;

    expect(points).toBeDefined();
    expect(routeIntersectsNodes(points!, nodes, new Set(), 0)).toBe(false);
  });

  it('routes feedback after forward geometry so a protected main segment changes the chosen side', () => {
    const nodes = [
      graphNode('target', 0, 0, { onSuccess: 'middle-1' }),
      graphNode('middle-1', 1, 0, { onSuccess: 'middle-2' }),
      graphNode('middle-2', 2, 0, { onSuccess: 'source' }),
      graphNode('source', 3, 0, { onRework: rework('target') }),
      {
        ...graphNode('long-start', 0, -200, { onSuccess: 'long-end' }),
        position: { x: -200, y: 0 },
        width: 100,
      },
      {
        ...graphNode('long-end', 1, -200),
        position: { x: -200, y: 720 },
        width: 100,
      },
      { ...graphNode('right-bound', 4, 900), position: { x: 900, y: 900 } },
    ];

    const result = routeWorkflowGraph(nodes);
    const forward = result.edges.find((edge) => edge.source === 'long-start')!;
    const feedback = result.edges.find((edge) => edge.data?.semantic === 'rework')!;

    expect(forward.data?.geometry).toBeDefined();
    expect(feedback.data?.geometry).toBeDefined();
    expect(feedback.data?.feedbackSide).toBe('right');
  });

  it('routes a self-loop outside its own node and label bounds', () => {
    const nodes = [graphNode('A', 0, 0, { onSuccess: 'A' })];

    const edge = routeWorkflowGraph(nodes).edges[0]!;
    const geometry = edge.data?.geometry;
    const labelPosition = geometry?.labelPosition;
    expect(geometry).toBeDefined();
    expect(labelPosition).toBeDefined();
    const labelWidth = Math.max(56, String(edge.data?.label ?? '').length * 7 + 16);
    const labelLeft = labelPosition!.x - labelWidth / 2;
    const labelTop = labelPosition!.y - 12;

    expect(edge).toMatchObject({ source: 'A', target: 'A', sourceHandle: 'loop-source', targetHandle: 'loop-target' });
    expect(edge.id).toBe('["A","A","on_success","main",0]');
    expect(geometry!.points.length).toBeGreaterThanOrEqual(4);
    expect(geometry!.points[0]).toEqual({ x: 300, y: 64.48 });
    expect(geometry!.points.at(-1)).toEqual({ x: 300, y: 39.52 });
    expect(geometry!.points.slice(1).every((point, index) => (
      point.x === geometry!.points[index]!.x || point.y === geometry!.points[index]!.y
    ))).toBe(true);
    expect(routeIntersectsNodes(geometry!.points, nodes, new Set(), 0)).toBe(false);
    expect(
      labelLeft + labelWidth <= 0
      || labelLeft >= 300
      || labelTop + 24 <= 0
      || labelTop >= 104,
    ).toBe(true);
    expect([...new Set(routeWorkflowGraph(nodes).edges.map((candidate) => candidate.id))]).toHaveLength(1);
  });

  it('routes a self-loop around a neighboring node on its default side', () => {
    const nodes = [
      graphNode('A', 0, 0, { onSuccess: 'A' }),
      graphNode('blocker', 0, 340),
    ];

    const edges = routeWorkflowGraph(nodes).edges;
    const geometry = edges[0]?.data?.geometry;

    expect([...new Set(edges.map((edge) => edge.id))]).toHaveLength(1);
    expect(geometry).toBeDefined();
    expect(routeIntersectsNodes(geometry!.points, nodes, new Set(['A']), 12)).toBe(false);
  });

  it('routes a self-loop through an external visibility corridor when every simple escape is blocked', () => {
    const nodes = [
      { ...graphNode('A', 0, 0, { onSuccess: 'A' }), position: { x: 0, y: 0 } },
      { ...graphNode('right', 0, 324), position: { x: 324, y: 0 } },
      {
        ...graphNode('top', 0, 290),
        position: { x: 290, y: -500 },
        width: 20,
        height: 476,
      },
      {
        ...graphNode('bottom', 0, 290),
        position: { x: 290, y: 128 },
        width: 20,
        height: 500,
      },
    ];

    const edge = routeWorkflowGraph(nodes).edges[0]!;
    const points = edge.data?.geometry?.points;

    expect(points).toBeDefined();
    expect(points!.slice(1).every((point, index) => (
      point.x === points![index]!.x || point.y === points![index]!.y
    ))).toBe(true);
    expect(routeIntersectsNodes(points!, nodes, new Set(), 0)).toBe(false);
    expect(routeIntersectsNodes(points!, nodes, new Set(['A']), 12)).toBe(false);
  });

  it('assigns distinct orthogonal geometry to parallel transitions with different labels', () => {
    const nodes = [
      graphNode('A', 0, 0, {
        onSuccess: 'B',
        customHandlers: [handler('on_escalate', 'B')],
      }),
      graphNode('B', 1, 0),
    ];

    const edges = routeWorkflowGraph(nodes).edges;

    expect(edges.map((edge) => edge.label)).toEqual(['on_success', 'on_escalate']);
    expect([...new Set(edges.map((edge) => edge.id))]).toHaveLength(2);
    expect([...new Set(edges.map((edge) => JSON.stringify(edge.data?.geometry?.points)))]).toHaveLength(2);
    expect(edges.every((edge) => {
      const points = edge.data?.geometry?.points ?? [];
      return points.length >= 2
        && points[0]?.x === 150
        && points[0]?.y === 104
        && points.at(-1)?.x === 150
        && points.at(-1)?.y === 180
        && points.slice(1).every((point, index) => (
          point.x === points[index]!.x || point.y === points[index]!.y
        ))
        && !routeIntersectsNodes(points, nodes, new Set([edge.source, edge.target]), 12);
    }), JSON.stringify(edges.map((edge) => ({
      label: edge.label,
      points: edge.data?.geometry?.points,
    })))).toBe(true);
  });

  it('totally routes same-rank-positioned parallel forward edges around asymmetric blockers', () => {
    const nodes: FlowGraphNode[] = [
      {
        ...graphNode('T', 0, 0),
        position: { x: 0, y: 230 },
        width: 288,
        height: 115,
      },
      {
        ...graphNode('S', 0, 430, {
          onSuccess: 'T',
          onFailure: 'T',
          customHandlers: [handler('on_notify', 'T')],
        }),
        position: { x: 430, y: 230 },
        width: 295,
        height: 91,
      },
      {
        ...graphNode('R', 0, 860),
        position: { x: 860, y: 230 },
        width: 301,
        height: 115,
      },
    ];

    const edges = routeWorkflowGraph(nodes).edges.filter((candidate) => candidate.source === 'S');

    expect(edges).toHaveLength(3);
    expect(edges.every((edge) => {
      const points = edge.data?.geometry?.points;
      return points
        && points[0]?.x === 577.5
        && points[0]?.y === 321
        && points.at(-1)?.x === 144
        && points.at(-1)?.y === 230
        && points.slice(1).every((point, index) => (
          point.x === points[index]!.x || point.y === points[index]!.y
        ))
        && !routeIntersectsNodes(points, nodes, new Set(['S', 'T']), 12)
        && !routeIntersectsNodes(points, nodes, new Set(), 0);
    }), JSON.stringify(edges.map((edge) => ({
      label: edge.label,
      points: edge.data?.geometry?.points,
    })))).toBe(true);
    expect(edges.every((edge, index) => edges.slice(index + 1).every((peer) => (
      !routesHaveLongOverlap(edge, peer)
    )))).toBe(true);
    expect(Math.min(...edges.flatMap((edge) => (
      edge.data?.geometry?.points.map((point) => point.x) ?? []
    )))).toBeLessThan(0);
    expect(Math.max(...edges.flatMap((edge) => (
      edge.data?.geometry?.points.map((point) => point.x) ?? []
    ))), JSON.stringify(edges.map((edge) => edge.data?.geometry?.points))).toBeLessThanOrEqual(1_161);
  });

  it('preserves total parallel routing after transposing the asymmetric case to LR', () => {
    const lrData = { edgeDirection: 'LR' as const };
    const nodes: FlowGraphNode[] = [
      {
        ...graphNode('T', 0, 0, lrData),
        position: { x: 230, y: 0 },
        width: 115,
        height: 288,
      },
      {
        ...graphNode('S', 0, 0, {
          ...lrData,
          onSuccess: 'T',
          onFailure: 'T',
          customHandlers: [handler('on_notify', 'T')],
        }),
        position: { x: 230, y: 430 },
        width: 91,
        height: 295,
      },
      {
        ...graphNode('R', 0, 0, lrData),
        position: { x: 230, y: 860 },
        width: 115,
        height: 301,
      },
    ];

    const edges = routeWorkflowGraph(nodes).edges.filter((candidate) => candidate.source === 'S');

    expect(edges).toHaveLength(3);
    expect(edges.every((edge) => {
      const points = edge.data?.geometry?.points;
      return points
        && points[0]?.x === 321
        && points[0]?.y === 577.5
        && points.at(-1)?.x === 230
        && points.at(-1)?.y === 144
        && points.slice(1).every((point, index) => (
          point.x === points[index]!.x || point.y === points[index]!.y
        ))
        && !routeIntersectsNodes(points, nodes, new Set(['S', 'T']), 12)
        && !routeIntersectsNodes(points, nodes, new Set(), 0);
    }), JSON.stringify(edges.map((edge) => ({
      label: edge.label,
      points: edge.data?.geometry?.points,
    })))).toBe(true);
    expect(edges.every((edge, index) => edges.slice(index + 1).every((peer) => (
      !routesHaveLongOverlap(edge, peer)
    )))).toBe(true);
    expect(Math.min(...edges.flatMap((edge) => (
      edge.data?.geometry?.points.map((point) => point.y) ?? []
    )))).toBeLessThan(0);
    expect(Math.max(...edges.flatMap((edge) => (
      edge.data?.geometry?.points.map((point) => point.y) ?? []
    ))), JSON.stringify(edges.map((edge) => edge.data?.geometry?.points))).toBeLessThanOrEqual(1_161);
  });

  it('keeps a practical high-cardinality parallel group total and distinguishable', () => {
    const nodes: FlowGraphNode[] = [
      {
        ...graphNode('T', 0, 0),
        position: { x: 0, y: 230 },
        width: 288,
        height: 115,
      },
      {
        ...graphNode('S', 0, 430, {
          onSuccess: 'T',
          onFailure: 'T',
          customHandlers: Array.from({ length: 6 }, (_, index) => (
            handler(`on_parallel_${index}`, 'T')
          )),
        }),
        position: { x: 430, y: 230 },
        width: 295,
        height: 91,
      },
      {
        ...graphNode('R', 0, 860),
        position: { x: 860, y: 230 },
        width: 301,
        height: 115,
      },
    ];

    const edges = routeWorkflowGraph(nodes).edges.filter((candidate) => candidate.source === 'S');

    expect(edges).toHaveLength(8);
    expect(edges.every((edge) => {
      const points = edge.data?.geometry?.points;
      return points
        && points[0]?.x === 577.5
        && points[0]?.y === 321
        && points.at(-1)?.x === 144
        && points.at(-1)?.y === 230
        && points.slice(1).every((point, index) => (
          point.x === points[index]!.x || point.y === points[index]!.y
        ))
        && !routeIntersectsNodes(points, nodes, new Set(['S', 'T']), 12)
        && !routeIntersectsNodes(points, nodes, new Set(), 0);
    }), JSON.stringify(edges.map((edge) => ({
      label: edge.label,
      points: edge.data?.geometry?.points,
    })))).toBe(true);
    expect(edges.every((edge, index) => edges.slice(index + 1).every((peer) => (
      !routesHaveLongOverlap(edge, peer)
    )))).toBe(true);
  });

  it('finds distinct safe precomputed lanes when a blocker occupies a parallel route', () => {
    const nodes = [
      graphNode('A', 0, 0, {
        onSuccess: 'B',
        customHandlers: [handler('on_escalate', 'B')],
      }),
      { ...graphNode('B', 2, 0), position: { x: 0, y: 360 } },
      { ...graphNode('blocker', 1, -160), position: { x: -160, y: 216 } },
    ];

    const edges = routeWorkflowGraph(nodes).edges;
    const longestSegments = edges.map((edge) => {
      const points = edge.data?.geometry?.points ?? [];
      return points.slice(1).map((end, index) => ({
        start: points[index]!,
        end,
        length: Math.abs(end.x - points[index]!.x) + Math.abs(end.y - points[index]!.y),
      })).sort((left, right) => right.length - left.length)[0];
    });

    expect([...new Set(edges.map((edge) => edge.id))]).toHaveLength(2);
    expect(edges.every((edge) => {
      const points = edge.data?.geometry?.points;
      return points && points.length >= 4
        && !routeIntersectsNodes(points, nodes, new Set([edge.source, edge.target]), 12);
    })).toBe(true);
    expect(longestSegments.every((segment) => segment && segment.length > 100)).toBe(true);
    expect(new Set(longestSegments.map((segment) => JSON.stringify(segment)))).toHaveLength(2);
  });

  it('reserves distinct safe lanes for three parallel routes around a blocked center lane', () => {
    const nodes = [
      graphNode('A', 0, 0, {
        onSuccess: 'B',
        customHandlers: [handler('on_escalate', 'B'), handler('on_notify', 'B')],
      }),
      { ...graphNode('B', 2, 0), position: { x: 0, y: 360 } },
      { ...graphNode('blocker', 1, 0), position: { x: 0, y: 216 } },
    ];

    const edges = routeWorkflowGraph(nodes).edges;
    const longSegments = (edge: typeof edges[number]) => {
      const points = edge.data?.geometry?.points ?? [];
      return points.slice(1).map((end, index) => ({
        start: points[index]!,
        end,
        length: Math.abs(end.x - points[index]!.x) + Math.abs(end.y - points[index]!.y),
      })).filter((segment) => segment.length >= 100);
    };
    const sameSegment = (
      left: { start: { x: number; y: number }; end: { x: number; y: number } },
      right: { start: { x: number; y: number }; end: { x: number; y: number } },
    ) => left.start.x === right.start.x
      && left.start.y === right.start.y
      && left.end.x === right.end.x
      && left.end.y === right.end.y;

    expect([...new Set(edges.map((edge) => edge.id))]).toHaveLength(3);
    expect(edges.every((edge) => {
      const points = edge.data?.geometry?.points;
      return points && points.length >= 4
        && !routeIntersectsNodes(points, nodes, new Set([edge.source, edge.target]), 12);
    })).toBe(true);
    expect(edges.every((edge) => longSegments(edge).length > 0)).toBe(true);
    expect(edges.every((edge, index) => edges.slice(index + 1).every((peer) => (
      longSegments(edge).every((segment) => (
        longSegments(peer).every((peerSegment) => !sameSegment(segment, peerSegment))
      ))
    )))).toBe(true);
  });

  it('keeps three parallel fallback routes distinct beyond a full-width wall', () => {
    const nodes = [
      { ...graphNode('A', 0, 0, {
        onSuccess: 'B',
        customHandlers: [handler('on_escalate', 'B'), handler('on_notify', 'B')],
      }), position: { x: 0, y: 0 } },
      { ...graphNode('B', 2, 0), position: { x: 0, y: 360 } },
      {
        ...graphNode('wall', 1, -500),
        position: { x: -500, y: 180 },
        width: 1_200,
        height: 140,
      },
    ];

    const edges = routeWorkflowGraph(nodes).edges.filter((edge) => edge.source === 'A');
    const geometries = edges.map((edge) => edge.data?.geometry);

    expect(edges).toHaveLength(3);
    expect(geometries.every(Boolean), JSON.stringify(edges.map((edge) => ({
      label: edge.label,
      points: edge.data?.geometry?.points,
    })))).toBe(true);
    expect(new Set(geometries.map((geometry) => JSON.stringify(geometry?.points)))).toHaveLength(3);
    expect(geometries.every((geometry) => (
      !routeIntersectsNodes(geometry!.points, nodes, new Set(['A', 'B']), 12)
      && !routeIntersectsNodes(geometry!.points, nodes, new Set(), 0)
    ))).toBe(true);
  });

  it('prevents long collinear fallback overlap across different endpoint groups', () => {
    const twoTransitions = (target: string): Partial<FlowNodeData> => ({
      onSuccess: target,
      customHandlers: [handler('on_escalate', target)],
    });
    const nodes = [
      { ...graphNode('A', 0, 0, twoTransitions('B')), position: { x: 0, y: 0 } },
      { ...graphNode('B', 2, 0), position: { x: 0, y: 360 } },
      { ...graphNode('C', 0, 400, twoTransitions('D')), position: { x: 400, y: 0 } },
      { ...graphNode('D', 2, 400), position: { x: 400, y: 360 } },
      {
        ...graphNode('wall', 1, -500),
        position: { x: -500, y: 180 },
        width: 1_200,
        height: 140,
      },
    ];

    const edges = routeWorkflowGraph(nodes).edges.filter((edge) => edge.source === 'A' || edge.source === 'C');
    expect(edges).toHaveLength(4);
    expect(edges.every((edge) => edge.data?.geometry), JSON.stringify(edges.map((edge) => ({
      source: edge.source,
      label: edge.label,
      points: edge.data?.geometry?.points,
    })))).toBe(true);
    expect(
      edges.every((edge, index) => edges.slice(index + 1).every((peer) => (
        edge.source === peer.source || !routesHaveLongOverlap(edge, peer)
      ))),
      JSON.stringify(edges.map((edge) => ({ source: edge.source, points: edge.data?.geometry?.points }))),
    ).toBe(true);
  });

  it('prevents graph-wide fallback overlap for left-right endpoint groups', () => {
    const twoTransitions = (target: string): Partial<FlowNodeData> => ({
      edgeDirection: 'LR',
      onSuccess: target,
      customHandlers: [handler('on_escalate', target)],
    });
    const lrNode = (
      id: string,
      x: number,
      y: number,
      data: Partial<FlowNodeData> = { edgeDirection: 'LR' },
    ): FlowGraphNode => ({
      ...graphNode(id, 0, 0, { edgeDirection: 'LR', ...data }),
      position: { x, y },
      width: 104,
      height: 300,
    });
    const nodes = [
      lrNode('A', 0, 0, twoTransitions('B')),
      lrNode('B', 360, 0),
      lrNode('C', 0, 400, twoTransitions('D')),
      lrNode('D', 360, 400),
      { ...lrNode('wall', 180, -500), width: 140, height: 1_200 },
    ];

    const edges = routeWorkflowGraph(nodes).edges.filter((edge) => edge.source === 'A' || edge.source === 'C');

    expect(edges).toHaveLength(4);
    expect(edges.every((edge) => edge.data?.geometry), JSON.stringify(edges.map((edge) => ({
      source: edge.source,
      label: edge.label,
      points: edge.data?.geometry?.points,
    })))).toBe(true);
    expect(edges.every((edge, index) => edges.slice(index + 1).every((peer) => (
      edge.source === peer.source || !routesHaveLongOverlap(edge, peer)
    )))).toBe(true);
    expect(edges.every((edge) => (
      !routeIntersectsNodes(edge.data!.geometry!.points, nodes, new Set([edge.source, edge.target]), 12)
      && !routeIntersectsNodes(edge.data!.geometry!.points, nodes, new Set(), 0)
    ))).toBe(true);
  });

  it('keeps NUL-containing parallel endpoint pairs independent', () => {
    const firstSource = 'a\u0000b';
    const firstTarget = 'c';
    const secondSource = 'a';
    const secondTarget = 'b\u0000c';
    const nodes = [
      graphNode(firstSource, 0, 0, {
        onSuccess: firstTarget,
        customHandlers: [handler('on_escalate', firstTarget)],
      }),
      { ...graphNode(firstTarget, 2, 0), position: { x: 0, y: 360 } },
      graphNode(secondSource, 0, 600, {
        onSuccess: secondTarget,
        customHandlers: [handler('on_notify', secondTarget)],
      }),
      { ...graphNode(secondTarget, 2, 600), position: { x: 600, y: 360 } },
    ];

    const edges = routeWorkflowGraph(nodes).edges;
    const firstPair = edges.filter((edge) => edge.source === firstSource && edge.target === firstTarget);
    const secondPair = edges.filter((edge) => edge.source === secondSource && edge.target === secondTarget);

    expect([...new Set(edges.map((edge) => edge.id))]).toHaveLength(4);
    expect(firstPair.map((edge) => edge.data?.parallelEdgeCount)).toEqual([2, 2]);
    expect(firstPair.map((edge) => edge.data?.parallelEdgeIndex)).toEqual([0, 1]);
    expect(secondPair.map((edge) => edge.data?.parallelEdgeCount)).toEqual([2, 2]);
    expect(secondPair.map((edge) => edge.data?.parallelEdgeIndex)).toEqual([0, 1]);
    expect(edges.every((edge) => {
      const points = edge.data?.geometry?.points;
      return points && !routeIntersectsNodes(points, nodes, new Set([edge.source, edge.target]), 12);
    })).toBe(true);
  });

  it('reserves distinct safe lanes for left-right parallel routes around a blocked center lane', () => {
    const lrData = { edgeDirection: 'LR' as const };
    const nodes = [
      {
        ...graphNode('A', 0, 0, {
          ...lrData,
          onSuccess: 'B',
          customHandlers: [handler('on_escalate', 'B'), handler('on_notify', 'B')],
        }),
        position: { x: 0, y: 0 },
      },
      {
        ...graphNode('B', 0, 0, lrData),
        position: { x: 600, y: 0 },
      },
      {
        ...graphNode('blocker', 0, 0, lrData),
        position: { x: 400, y: 0 },
        width: 80,
      },
    ];

    const edges = routeWorkflowGraph(nodes).edges;
    const longSegments = (edge: typeof edges[number]) => {
      const points = edge.data?.geometry?.points ?? [];
      return points.slice(1).map((end, index) => ({
        start: points[index]!,
        end,
        length: Math.abs(end.x - points[index]!.x) + Math.abs(end.y - points[index]!.y),
      })).filter((segment) => segment.length >= 100);
    };
    const sameSegment = (
      left: { start: { x: number; y: number }; end: { x: number; y: number } },
      right: { start: { x: number; y: number }; end: { x: number; y: number } },
    ) => left.start.x === right.start.x
      && left.start.y === right.start.y
      && left.end.x === right.end.x
      && left.end.y === right.end.y;

    expect(edges.every((edge) => {
      const points = edge.data?.geometry?.points;
      return points && points.length >= 4
        && !routeIntersectsNodes(points, nodes, new Set([edge.source, edge.target]), 12);
    })).toBe(true);
    expect(edges.every((edge) => longSegments(edge).length > 0)).toBe(true);
    expect(edges.every((edge, index) => edges.slice(index + 1).every((peer) => (
      longSegments(edge).every((segment) => (
        longSegments(peer).every((peerSegment) => !sameSegment(segment, peerSegment))
      ))
    )))).toBe(true);
  });

  it('fans out three same-side feedback connectors within one port-clearance', () => {
    const nodes = [
      graphNode('target', 0, 0, { onSuccess: 'source' }),
      graphNode('source', 3, 0, {
        onRework: rework('target'),
        customHandlers: [
          handler('on_retry', 'target'),
          handler('on_return', 'target'),
        ],
      }),
      { ...graphNode('right-bound', 4, 3_000), position: { x: 3_000, y: 720 } },
    ];

    const feedbackEdges = routeWorkflowGraph(nodes).edges.filter((edge) => (
      ['rework', 'retry', 'return'].includes(String(edge.data?.semantic))
    ));

    expect(feedbackEdges).toHaveLength(3);
    expect(feedbackEdges.every((edge) => edge.data?.feedbackSide === 'left')).toBe(true);
    expect(feedbackEdges.every((edge) => {
      const points = edge.data?.geometry?.points;
      return points
        && points.slice(1).every((point, index) => (
          point.x === points[index]!.x || point.y === points[index]!.y
        ))
        && !routeIntersectsNodes(points, nodes, new Set(['source', 'target']), 12);
    })).toBe(true);
    expect(feedbackEdges.every((edge, index) => feedbackEdges.slice(index + 1).every((peer) => (
      !routesHaveLongOverlap(edge, peer)
    ))), JSON.stringify(feedbackEdges.map((edge) => ({
      semantic: edge.data?.semantic,
      side: edge.data?.feedbackSide,
      lane: edge.data?.feedbackLane,
      points: edge.data?.geometry?.points,
    })))).toBe(true);

    const bySemantic = new Map(feedbackEdges.map((edge) => [edge.data?.semantic, edge]));
    const sourcePortY = 3 * 180 + 104 * 0.62;
    expect(bySemantic.get('rework')?.data?.geometry?.points.slice(0, 2)).toEqual([
      { x: 0, y: sourcePortY },
      expect.objectContaining({ y: sourcePortY }),
    ]);
    expect(bySemantic.get('retry')?.data?.geometry?.points.slice(0, 3)).toEqual([
      { x: 0, y: sourcePortY },
      { x: -24, y: sourcePortY },
      { x: -24, y: sourcePortY - 8 },
    ]);
    expect(bySemantic.get('return')?.data?.geometry?.points.slice(0, 3)).toEqual([
      { x: 0, y: sourcePortY },
      { x: -24, y: sourcePortY },
      { x: -24, y: sourcePortY + 8 },
    ]);
  });

  it('mirrors same-side feedback connector fan-out in left-right mode', () => {
    const withLr = (item: FlowGraphNode, position: { x: number; y: number }): FlowGraphNode => ({
      ...item,
      position,
      data: { ...item.data, edgeDirection: 'LR' },
    });
    const nodes = [
      withLr(graphNode('target', 0, 0, { onSuccess: 'source' }), { x: 0, y: 0 }),
      withLr(graphNode('source', 0, 0, {
        onRework: rework('target'),
        customHandlers: [handler('on_retry', 'target'), handler('on_return', 'target')],
      }), { x: 600, y: 0 }),
      withLr(graphNode('bottom-bound', 0, 0), { x: 720, y: 3_000 }),
    ];

    const feedbackEdges = routeWorkflowGraph(nodes).edges.filter((edge) => (
      ['rework', 'retry', 'return'].includes(String(edge.data?.semantic))
    ));

    expect(feedbackEdges).toHaveLength(3);
    expect(feedbackEdges.every((edge) => edge.data?.feedbackSide === 'top')).toBe(true);
    expect(feedbackEdges.every((edge, index) => feedbackEdges.slice(index + 1).every((peer) => (
      !routesHaveLongOverlap(edge, peer)
    )))).toBe(true);
    expect(feedbackEdges.every((edge) => (
      edge.data?.geometry
      && !routeIntersectsNodes(edge.data.geometry.points, nodes, new Set(['source', 'target']), 12)
    ))).toBe(true);

    const bySemantic = new Map(feedbackEdges.map((edge) => [edge.data?.semantic, edge]));
    const sourcePortX = 600 + 300 * 0.62;
    expect(bySemantic.get('rework')?.data?.geometry?.points.slice(0, 2)).toEqual([
      { x: sourcePortX, y: 0 },
      expect.objectContaining({ x: sourcePortX }),
    ]);
    expect(bySemantic.get('retry')?.data?.geometry?.points.slice(0, 3)).toEqual([
      { x: sourcePortX, y: 0 },
      { x: sourcePortX, y: -24 },
      { x: sourcePortX - 8, y: -24 },
    ]);
    expect(bySemantic.get('return')?.data?.geometry?.points.slice(0, 3)).toEqual([
      { x: sourcePortX, y: 0 },
      { x: sourcePortX, y: -24 },
      { x: sourcePortX + 8, y: -24 },
    ]);
  });

  it('normalizes non-finite routing configuration to finite safe defaults', () => {
    const nodes = [
      graphNode('target', 0, 0, { onSuccess: 'source' }),
      graphNode('source', 3, 0, { onRework: rework('target') }),
    ];

    const edge = routeWorkflowGraph(nodes, {
      config: {
        maxLocalLaneAttempts: Number.NaN,
        laneSpacing: Number.POSITIVE_INFINITY,
        localCorridorPadding: Number.NaN,
      },
    }).edges.find((candidate) => candidate.data?.semantic === 'rework');

    expect(edge?.data?.geometry).toBeDefined();
    expect(edge?.data?.geometry?.points.every((point) => (
      Number.isFinite(point.x) && Number.isFinite(point.y)
    ))).toBe(true);
  });

  it('normalizes non-finite node positions before bounds and routing', () => {
    const nodes = [
      {
        ...graphNode('A', 0, 0, { onSuccess: 'B' }),
        position: { x: Number.NaN, y: 0 },
      },
      {
        ...graphNode('B', 1, 0, { onSuccess: 'C' }),
        position: { x: Number.NEGATIVE_INFINITY, y: 180 },
      },
      graphNode('C', 2, 0),
      {
        ...graphNode('finite-x', 0, 600),
        position: { x: 600, y: Number.POSITIVE_INFINITY },
      },
    ];

    const result = routeWorkflowGraph(nodes);

    expect(result.nodes.every((node) => (
      Number.isFinite(node.position.x) && Number.isFinite(node.position.y)
    ))).toBe(true);
    expect(result.edges).toHaveLength(2);
    expect(result.edges.every((edge) => {
      const points = edge.data?.geometry?.points;
      return points
        && points.every((point) => Number.isFinite(point.x) && Number.isFinite(point.y))
        && points.slice(1).every((point, index) => (
          point.x === points[index]!.x || point.y === points[index]!.y
        ))
        && !routeIntersectsNodes(points, result.nodes, new Set([edge.source, edge.target]), 12)
        && !routeIntersectsNodes(points, result.nodes, new Set(), 0);
    })).toBe(true);
  });
});
