// Слитный сьют: 8 исходных файлов (рецепт merge-suites v2 + канонический мок-харнесс).

import { describe, expect, it, vi } from 'vitest';
import type { SemanticEdge, ClassifiedWorkflowEdge, Point, RoutingKind } from './types';
import { calculateWorkflowRanks, selectRankForwardEdges } from './calculateRanks';
import type { FlowGraphNode, FlowNodeData, FlowGraphEdge, CustomHandler, ReworkHandler } from '../types';
import { classifyWorkflowGraph } from './classifyEdges';
import { isWorkflowLayoutDebugEnabled, logWorkflowLayoutDebug } from './debug';
import { allocateReusableLane, type LaneReservation } from './allocateLanes';
import { routeIntersectsNodes, calculateGraphBounds, findOrthogonalRoute, getNodeBounds } from './geometry';
import { normalizeRoutingConfig, routeFeedbackEdges } from './feedbackRouting';
import { positionRoutedEdgeLabels } from './labelRouting';
import { buildWorkflowLayoutSignature, buildWorkflowRoutingInputSignature, routeWorkflowGraph } from './routeWorkflowEdges';
import { extractSemanticEdges, normalizeTransitionSemantic } from './semanticEdges';

describe('calculateRanks.test', () => {
function edge(
  source: string,
  target: string,
  label = 'on_success',
  sourceOrder = 0,
  edgeOrder = 0,
): SemanticEdge {
  const semantic = label.startsWith('on_') ? label.slice(3) : label;
  return {
    id: `${source}-${target}-${label}`,
    source,
    target,
    label,
    semantic,
    visualRouteType: semantic === 'rework' ? 'rework' : 'main',
    sourceOrder,
    edgeOrder,
  };
}

function rankObject(ranks: Map<string, number>): Record<string, number> {
  return Object.fromEntries(ranks.entries());
}

describe('calculateWorkflowRanks', () => {
  it('keeps a linear flow ranked forward when rework points backward', () => {
    const edges = [
      edge('A', 'B', 'on_success', 0),
      edge('B', 'C', 'on_success', 1),
      edge('C', 'D', 'on_success', 2),
      edge('D', 'B', 'on_rework', 3),
    ];

    expect(rankObject(calculateWorkflowRanks(['A', 'B', 'C', 'D'], edges))).toEqual({
      A: 0,
      B: 1,
      C: 2,
      D: 3,
    });
  });

  it('places fork peers together and the join after both branches', () => {
    const edges = [
      edge('A', 'B', 'on_success', 0, 0),
      edge('A', 'C', 'on_proceed', 0, 1),
      edge('B', 'D', 'on_success', 1),
      edge('C', 'D', 'on_success', 2),
    ];

    expect(rankObject(calculateWorkflowRanks(['A', 'B', 'C', 'D'], edges))).toEqual({
      A: 0,
      B: 1,
      C: 1,
      D: 2,
    });
  });

  it('rejects an on_success edge that closes a cycle and is stable after edge reordering', () => {
    const edges = [
      edge('A', 'B', 'on_success', 0),
      edge('B', 'C', 'on_success', 1),
      edge('C', 'A', 'on_success', 2),
    ];
    const expected = { A: 0, B: 1, C: 2 };

    expect(rankObject(calculateWorkflowRanks(['A', 'B', 'C'], edges))).toEqual(expected);
    expect(rankObject(calculateWorkflowRanks(['A', 'B', 'C'], [...edges].reverse()))).toEqual(expected);
  });

  it('keeps every acyclic custom fork and join edge in longest-path ranks', () => {
    const edges = [
      edge('A', 'B', 'on_branch_b', 0, 0),
      edge('A', 'C', 'on_branch_c', 0, 1),
      edge('B', 'D', 'on_join_b', 1, 0),
      edge('C', 'E', 'on_success', 2, 0),
      edge('E', 'D', 'on_join_e', 4, 0),
    ];

    expect(rankObject(calculateWorkflowRanks(['A', 'B', 'C', 'D', 'E'], edges))).toEqual({
      A: 0,
      B: 1,
      C: 1,
      D: 3,
      E: 2,
    });
    expect(selectRankForwardEdges(edges).map((candidate) => candidate.id)).toContain('E-D-on_join_e');
  });

  it('does not let parallel backbone transitions corrupt sibling rank bands', () => {
    const edges = [
      edge('A', 'B', 'on_success', 0, 0),
      edge('A', 'B', 'on_escalate', 0, 1),
      edge('B', 'C', 'on_success', 1, 0),
      edge('B', 'D', 'on_proceed', 1, 1),
      edge('C', 'D', 'on_inline', 2, 0),
    ];

    expect(rankObject(calculateWorkflowRanks(['A', 'B', 'C', 'D'], edges))).toEqual({
      A: 0,
      B: 1,
      C: 2,
      D: 2,
    });
    expect(selectRankForwardEdges(edges).map((candidate) => candidate.id)).not.toContain(
      'C-D-on_inline',
    );
  });

  it('still rejects the deterministic closing edge of an all-custom cycle', () => {
    const edges = [
      edge('A', 'B', 'on_next_b', 0),
      edge('B', 'C', 'on_next_c', 1),
      edge('C', 'A', 'on_return_a', 2),
    ];

    expect(selectRankForwardEdges(edges).map((candidate) => candidate.id)).toEqual([
      'A-B-on_next_b',
      'B-C-on_next_c',
    ]);
    expect(selectRankForwardEdges([...edges].reverse()).map((candidate) => candidate.id)).toEqual([
      'A-B-on_next_b',
      'B-C-on_next_c',
    ]);
  });
});
});

describe('classifyEdges.test', () => {
function node(id: string, order: number, data: Partial<FlowNodeData> = {}): FlowGraphNode {
  return {
    id,
    type: 'flowNode',
    position: { x: (order % 2) * 360, y: order * 164 },
    data: { id, nodeKind: 'ai', edgeDirection: 'TB', ...data },
  };
}

function routingKind(
  graph: ReturnType<typeof classifyWorkflowGraph>,
  source: string,
  target: string,
): string | undefined {
  return graph.edges.find((edge) => edge.source === source && edge.target === target)?.routingKind;
}

describe('classifyWorkflowGraph', () => {
  it('distinguishes local and global feedback by rank distance', () => {
    const nodes = [
      node('A', 0, { onSuccess: 'B' }),
      node('B', 1, { onSuccess: 'C' }),
      node('C', 2, {
        onSuccess: 'D',
        onRework: { transition: 'B', maxLoopCount: 2, keepChanges: true, sessionPolicy: '' },
      }),
      node('D', 3, { onSuccess: 'E' }),
      node('E', 4, {
        onRework: { transition: 'A', maxLoopCount: 2, keepChanges: true, sessionPolicy: '' },
      }),
    ];

    const graph = classifyWorkflowGraph(nodes, undefined, 2);

    expect(routingKind(graph, 'C', 'B')).toBe('feedback-local');
    expect(routingKind(graph, 'E', 'A')).toBe('feedback-global');
    expect(graph.ranks.get('E')).toBe(4);
  });

  it('keeps a secondary edge between fork peers lateral', () => {
    const nodes = [
      node('A', 0, {
        onSuccess: 'B',
        customHandlers: [
          { name: 'on_proceed', transition: 'C', maxLoopCount: null, sessionPolicy: '' },
        ],
      }),
      node('B', 1, {
        customHandlers: [
          { name: 'on_inline', transition: 'C', maxLoopCount: null, sessionPolicy: '' },
        ],
      }),
      node('C', 2),
    ];

    const graph = classifyWorkflowGraph(nodes);
    const lateral = graph.edges.find((edge) => edge.label === 'on_inline');

    expect(graph.ranks.get('B')).toBe(1);
    expect(graph.ranks.get('C')).toBe(1);
    expect(lateral).toMatchObject({ layoutKind: 'secondary', routingKind: 'lateral' });
  });

  it('does not turn an acyclic success transition into feedback because of YAML order', () => {
    const nodes = [
      node('review', 0),
      node('apply', 1, { onSuccess: 'review' }),
    ];

    expect(classifyWorkflowGraph(nodes).edges[0]).toMatchObject({
      layoutKind: 'forward',
      routingKind: 'forward',
      sourceRank: 0,
      targetRank: 1,
    });
  });

  it('keeps a reverse-order transition between same-stage peers lateral', () => {
    const nodes = [
      node('A', 0, {
        onSuccess: 'B',
        customHandlers: [
          { name: 'on_proceed', transition: 'C', maxLoopCount: null, sessionPolicy: '' },
        ],
      }),
      node('B', 1),
      node('C', 2, {
        customHandlers: [
          { name: 'on_inline', transition: 'B', maxLoopCount: null, sessionPolicy: '' },
        ],
      }),
    ];

    expect(classifyWorkflowGraph(nodes).edges.find((edge) => edge.label === 'on_inline')).toMatchObject({
      layoutKind: 'secondary',
      routingKind: 'lateral',
      sourceRank: 1,
      targetRank: 1,
    });
  });

  it('keeps long normal progress and terminal transitions forward', () => {
    const nodes = [
      node('A', 0, { onSuccess: 'D' }),
      node('B', 1),
      node('C', 2),
      node('D', 3, { onSuccess: 'terminal' }),
      node('terminal', 4, { nodeKind: 'terminal', isTerminal: true }),
    ];

    const graph = classifyWorkflowGraph(nodes);

    expect(graph.edges.find((edge) => edge.source === 'A')).toMatchObject({
      layoutKind: 'forward',
      routingKind: 'forward',
    });
    expect(graph.edges.find((edge) => edge.target === 'terminal')).toMatchObject({
      layoutKind: 'forward',
      routingKind: 'forward',
    });
  });

  it('honors explicit feedback metadata before known forward semantics', () => {
    const nodes = [
      node('A', 0, {
        onSuccess: 'B',
        transitionMetadata: { on_success: { layoutKind: 'feedback' } },
      }),
      node('B', 1),
    ];

    expect(classifyWorkflowGraph(nodes).edges[0]).toMatchObject({
      layoutKind: 'feedback',
      routingKind: 'feedback-local',
    });
  });

  it('honors explicit forward metadata before a known feedback semantic', () => {
    const nodes = [
      node('A', 0, {
        onRework: { transition: 'B', maxLoopCount: 2, keepChanges: true, sessionPolicy: '' },
        transitionMetadata: { on_rework: { layoutKind: 'forward' } },
      }),
      node('B', 1),
    ];

    expect(classifyWorkflowGraph(nodes).edges[0]).toMatchObject({
      layoutKind: 'forward',
      routingKind: 'forward',
      sourceRank: 0,
      targetRank: 1,
    });
  });
});
});

describe('debug.test', () => {
describe('logWorkflowLayoutDebug', () => {
  it('prints rank and routed feedback metadata only when enabled', () => {
    const table = vi.spyOn(console, 'table').mockImplementation(() => undefined);
    const nodes = [{
      id: 'review',
      type: 'flowNode',
      position: { x: 0, y: 100 },
      data: { id: 'review', nodeKind: 'ai', workflowRank: 2 },
    }] as FlowGraphNode[];
    const edges = [{
      id: 'review-plan-on_rework',
      source: 'review',
      target: 'plan',
      data: {
        semantic: 'rework',
        routingKind: 'feedback-global',
        feedbackSide: 'right',
        feedbackLane: 1,
      },
    }] as FlowGraphEdge[];

    logWorkflowLayoutDebug(nodes, edges, false);
    expect(table).not.toHaveBeenCalled();

    logWorkflowLayoutDebug(nodes, edges, true);
    expect(table).toHaveBeenCalledWith([
      expect.objectContaining({ item: 'node', id: 'review', rank: 2 }),
      expect.objectContaining({
        item: 'edge',
        id: 'review-plan-on_rework',
        routing: 'feedback-global',
        side: 'right',
        lane: 1,
      }),
    ]);
  });

  it('uses the development flowLayoutDebug query flag', () => {
    expect(isWorkflowLayoutDebugEnabled('?flowLayoutDebug=1')).toBe(true);
    expect(isWorkflowLayoutDebugEnabled('?workflowLayoutDebug=1')).toBe(false);
  });
});
});

describe('feedbackRouting.test', () => {
function node(id: string, x: number, rank: number): FlowGraphNode {
  return {
    id,
    type: 'flowNode',
    position: { x, y: rank * 180 },
    width: 300,
    height: 104,
    data: { id, nodeKind: 'ai', edgeDirection: 'TB', workflowRank: rank },
  };
}

function feedback(
  id: string,
  source: string,
  target: string,
  sourceRank: number,
  targetRank: number,
  routingKind: RoutingKind,
): ClassifiedWorkflowEdge {
  return {
    id,
    source,
    target,
    label: 'on_rework',
    semantic: 'rework',
    visualRouteType: 'rework',
    sourceOrder: sourceRank,
    edgeOrder: 0,
    layoutKind: 'feedback',
    routingKind,
    sourceRank,
    targetRank,
    rankDistance: targetRank - sourceRank,
  };
}

function collinearOverlapLength(
  leftStart: Point,
  leftEnd: Point,
  rightStart: Point,
  rightEnd: Point,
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

function routesHaveLongOverlap(left: Point[], right: Point[]): boolean {
  return left.slice(1).some((leftEnd, leftIndex) => (
    right.slice(1).some((rightEnd, rightIndex) => (
      collinearOverlapLength(
        left[leftIndex]!,
        leftEnd,
        right[rightIndex]!,
        rightEnd,
      ) > 24
    ))
  ));
}

describe('allocateReusableLane', () => {
  it('separates conflicting intervals and reuses a lane after clearance', () => {
    const reservations: LaneReservation[] = [
      { edgeId: 'existing', lane: 0, min: 0, max: 100 },
    ];

    expect(allocateReusableLane(reservations, { min: 40, max: 120 }, 8)).toBe(1);
    expect(allocateReusableLane(reservations, { min: 120, max: 220 }, 8)).toBe(0);
  });
});

describe('routeFeedbackEdges', () => {
  it('clamps huge finite routing options before coordinate arithmetic', () => {
    const config = normalizeRoutingConfig({
      nodeClearance: Number.MAX_VALUE,
      edgeClearance: Number.MAX_VALUE,
      portClearance: Number.MAX_VALUE,
      localCorridorPadding: Number.MAX_VALUE,
      globalCorridorPadding: Number.MAX_VALUE,
      laneSpacing: Number.MAX_VALUE,
      localFeedbackRankThreshold: Number.MAX_VALUE,
      maxLocalLaneAttempts: Number.MAX_VALUE,
    });

    expect(Object.values(config).every((value) => (
      Number.isFinite(value) && value <= 1_000_000
    ))).toBe(true);
  });

  it('keeps adjacent-stage feedback in a local side corridor', () => {
    const nodes = [node('A', 0, 0), node('B', 0, 1), node('C', 0, 2)];
    const edge = feedback('C-B-on_rework', 'C', 'B', 2, 1, 'feedback-local');

    const geometry = routeFeedbackEdges(nodes, [edge]).get(edge.id)!;
    const verticalXs = geometry.points
      .slice(1)
      .filter((point, index) => point.x === geometry.points[index]!.x)
      .map((point) => point.x);

    expect(geometry.side).toBe('left');
    expect(geometry.lane).toBe(0);
    expect(geometry.labelPosition?.x).toBeLessThan(-48);
    expect(Math.min(...verticalXs)).toBeGreaterThan(-96);
    expect(routeIntersectsNodes(geometry.points, nodes, new Set(['B', 'C']), 12)).toBe(false);
  });

  it('routes long feedback outside graph bounds and distributes branch edges to both sides', () => {
    const nodes = [
      node('A-left', 0, 0),
      node('A-right', 600, 0),
      node('B-left', 0, 1),
      node('B-right', 600, 1),
      node('C-left', 0, 2),
      node('C-right', 600, 2),
      node('D-left', 0, 3),
      node('D-right', 600, 3),
      node('E-left', 0, 4),
      node('E-right', 600, 4),
    ];
    const edges = [
      feedback('left-global', 'E-left', 'A-left', 4, 0, 'feedback-global'),
      feedback('right-global', 'E-right', 'A-right', 4, 0, 'feedback-global'),
    ];

    const routed = routeFeedbackEdges(nodes, edges);
    const left = routed.get('left-global')!;
    const right = routed.get('right-global')!;

    expect(left.side).toBe('left');
    expect(right.side).toBe('right');
    expect(Math.min(...left.points.map((point) => point.x))).toBeLessThan(-90);
    expect(Math.max(...right.points.map((point) => point.x))).toBeGreaterThan(990);
    expect(routeIntersectsNodes(left.points, nodes, new Set(['E-left', 'A-left']), 12)).toBe(false);
    expect(routeIntersectsNodes(right.points, nodes, new Set(['E-right', 'A-right']), 12)).toBe(false);
  });

  it('uses distinct lanes for overlapping intervals and reuses them for disjoint intervals', () => {
    const nodes = [
      node('A', 0, 0),
      node('B', 0, 1),
      node('C', 0, 2),
      node('D', 0, 3),
      node('E', 0, 4),
      node('F', 0, 5),
      node('G', 0, 6),
      node('right-bound', 900, 7),
    ];
    const edges = [
      feedback('early', 'C', 'A', 2, 0, 'feedback-global'),
      feedback('overlap', 'F', 'B', 5, 1, 'feedback-global'),
      feedback('late', 'G', 'E', 6, 4, 'feedback-global'),
    ];

    const routed = routeFeedbackEdges(nodes, edges);

    expect(routed.get('early')).toMatchObject({ side: 'left', lane: 0 });
    expect(routed.get('overlap')).toMatchObject({ side: 'left', lane: 1 });
    expect(routed.get('late')).toMatchObject({ side: 'left', lane: 0 });
    expect(routed.get('early')?.labelPosition?.y).toBeCloseTo(nodes[2]!.position.y + 104 * 0.62 - 16);
  });

  it.each(['TB', 'LR'] as const)(
    'reserves accepted %s feedback connectors across local and global scopes',
    (direction) => {
      const nodes = Array.from({ length: 8 }, (_, rank) => {
        const item = node(`N${rank}`, 0, rank);
        return direction === 'TB'
          ? item
          : {
              ...item,
              position: { x: rank * 180, y: 0 },
              width: 104,
              height: 300,
              data: { ...item.data, edgeDirection: 'LR' as const },
            };
      });
      nodes.push(direction === 'TB'
        ? node('right-bound', 3_000, 8)
        : {
            ...node('bottom-bound', 0, 8),
            position: { x: 8 * 180, y: 3_000 },
            width: 104,
            height: 300,
            data: { id: 'bottom-bound', nodeKind: 'ai', edgeDirection: 'LR' as const },
          });
      const edges = [
        feedback('block-local', 'N6', 'N3', 6, 3, 'feedback-local'),
        feedback('block-global', 'N7', 'N2', 7, 2, 'feedback-global'),
        feedback('wanted-local', 'N5', 'N4', 5, 4, 'feedback-local'),
        feedback('wanted-global', 'N7', 'N4', 7, 4, 'feedback-global'),
      ];

      const routed = routeFeedbackEdges(nodes, edges, { globalCorridorPadding: 200 }, direction);
      const local = routed.get('wanted-local');
      const global = routed.get('wanted-global');

      expect(local).toMatchObject({ lane: 1 });
      expect(global).toMatchObject({ lane: 1 });
      expect(local?.side).toBe(direction === 'TB' ? 'left' : 'top');
      expect(global?.side).toBe(direction === 'TB' ? 'left' : 'top');
      expect(local?.points).toBeDefined();
      expect(global?.points).toBeDefined();
      expect(routesHaveLongOverlap(local!.points, global!.points)).toBe(false);
      expect([local!, global!].every((geometry) => (
        geometry.points.slice(1).every((point, index) => (
          point.x === geometry.points[index]!.x || point.y === geometry.points[index]!.y
        ))
        && !routeIntersectsNodes(geometry.points, nodes, new Set(), 0)
      ))).toBe(true);
    },
  );

  it('reserves the actual side when obstacle avoidance switches sides', () => {
    const nodes = [
      node('A', 0, 0),
      node('B', 0, 2),
      {
        ...node('left-blocker', -400, 1),
        width: 360,
        height: 240,
      },
      {
        ...node('right-bounds', 340, 4),
        width: 360,
      },
    ];
    const edges = [
      feedback('first', 'B', 'A', 2, 0, 'feedback-local'),
      feedback('second', 'B', 'A', 2, 0, 'feedback-local'),
    ];

    const routed = routeFeedbackEdges(nodes, edges);
    const first = routed.get('first')!;
    const second = routed.get('second')!;

    expect(first.side).toBe('right');
    expect(second.side).toBe('right');
    expect(second.lane).not.toBe(first.lane);
    expect(second.points).not.toEqual(first.points);
    expect(second.labelPosition).not.toEqual(first.labelPosition);
  });

  it('reports a local route as global when both local corridors are blocked', () => {
    const nodes = [
      node('A', 0, 0),
      node('B', 0, 2),
      { ...node('left-blocker', -400, 1), width: 360, height: 200 },
      { ...node('right-blocker', 340, 1), width: 360, height: 200 },
    ];
    const edge = feedback('promoted', 'B', 'A', 2, 0, 'feedback-local');

    const geometry = routeFeedbackEdges(nodes, [edge]).get(edge.id)!;

    expect(geometry.routingKind).toBe('feedback-global');
    expect(
      Math.min(...geometry.points.map((point) => point.x)) < -400
      || Math.max(...geometry.points.map((point) => point.x)) > 700,
    ).toBe(true);
    expect(routeIntersectsNodes(geometry.points, nodes, new Set(['A', 'B']), 12)).toBe(false);
  });

  it('uses an external emergency corridor when endpoint walls exhaust bounded candidates', () => {
    const nodes = [
      node('A', 0, 0),
      { ...node('B', 0, 4), position: { x: 0, y: 720 } },
      {
        ...node('left-wall', -400, 0),
        position: { x: -400, y: -240 },
        width: 360,
        height: 1_400,
      },
      {
        ...node('right-wall', 340, 0),
        position: { x: 340, y: -240 },
        width: 360,
        height: 1_400,
      },
    ];
    const edge = feedback('walled', 'B', 'A', 4, 0, 'feedback-global');
    const peer = feedback('walled-peer', 'B', 'A', 4, 0, 'feedback-global');

    const routed = routeFeedbackEdges(nodes, [edge, peer]);
    const geometry = routed.get(edge.id);
    const peerGeometry = routed.get(peer.id);

    expect(geometry).toBeDefined();
    expect(peerGeometry).toBeDefined();
    expect(geometry!.points.slice(1).every((point, index) => (
      point.x === geometry!.points[index]!.x || point.y === geometry!.points[index]!.y
    ))).toBe(true);
    expect(routeIntersectsNodes(geometry!.points, nodes, new Set(['A', 'B']), 12)).toBe(false);
    expect(
      Math.min(...geometry!.points.map((point) => point.x)) < -400
      || Math.max(...geometry!.points.map((point) => point.x)) > 700,
    ).toBe(true);
    expect(routeIntersectsNodes(peerGeometry!.points, nodes, new Set(['A', 'B']), 12)).toBe(false);
    const mainCorridorX = (points: Point[]): number | undefined => (
      points.slice(1).find((point, index) => {
        const previous = points[index]!;
        return point.x === previous.x
          && (point.x < -400 || point.x > 700)
          && Math.min(point.y, previous.y) <= 39.52
          && Math.max(point.y, previous.y) >= 784.48;
      })?.x
    );
    expect(mainCorridorX(geometry!.points)).toBeDefined();
    expect(mainCorridorX(peerGeometry!.points)).toBeDefined();
    expect(mainCorridorX(peerGeometry!.points)).not.toBe(mainCorridorX(geometry!.points));
  });

  it('reserves overlapping local corridors by their absolute coordinate', () => {
    const nodes = [
      node('A', 0, 0),
      node('B', 36, 1),
      node('C', 0, 2),
      node('D', 36, 3),
      node('right-bound', 900, 4),
    ];
    const edges = [
      feedback('first', 'C', 'A', 2, 0, 'feedback-local'),
      feedback('second', 'D', 'B', 3, 1, 'feedback-local'),
    ];

    const routed = routeFeedbackEdges(nodes, edges);
    const first = routed.get('first')!;
    const second = routed.get('second')!;
    const longestVerticalX = (points: typeof first.points): number => {
      const segment = points.slice(1)
        .map((point, index) => ({
          x: point.x,
          verticalLength: point.x === points[index]!.x
            ? Math.abs(point.y - points[index]!.y)
            : -1,
        }))
        .sort((left, right) => right.verticalLength - left.verticalLength)[0]!;
      return segment.x;
    };

    expect(first.side).toBe('left');
    expect(second.side).toBe('left');
    expect(longestVerticalX(first.points)).not.toBe(longestVerticalX(second.points));
  });

  it('prefers the longer side when the nearer feedback corridor crosses protected forward flow', () => {
    const nodes = [
      node('A', 0, 0),
      { ...node('B', 0, 3), position: { x: 0, y: 540 } },
      node('right-bound', 30_000, 4),
    ];
    const edge = feedback('crossing-aware', 'B', 'A', 3, 0, 'feedback-global');
    const protectedForwardRoute = [
      { x: -1_000, y: 300 },
      { x: 40, y: 300 },
    ];

    const geometry = routeFeedbackEdges(
      nodes,
      [edge],
      {},
      'TB',
      [protectedForwardRoute],
    ).get(edge.id);

    expect(geometry).toBeDefined();
    expect(geometry!.side).toBe('right');
  });
});
});

describe('geometry.test', () => {
function graphNode(id: string, x: number, y: number, width = 300, height = 104): FlowGraphNode {
  return {
    id,
    type: 'flowNode',
    position: { x, y },
    width,
    height,
    data: { id, nodeKind: 'ai', edgeDirection: 'TB' },
  };
}

describe('findOrthogonalRoute', () => {
  it('deterministically routes around an expanded node obstacle', () => {
    const nodes = [
      graphNode('source', 0, 0),
      graphNode('blocker', 0, 216),
      graphNode('target', 0, 540),
    ];
    const excluded = new Set(['source', 'target']);

    const first = findOrthogonalRoute(
      { x: 150, y: 104 },
      { x: 150, y: 540 },
      nodes,
      excluded,
      12,
    );
    const second = findOrthogonalRoute(
      { x: 150, y: 104 },
      { x: 150, y: 540 },
      structuredClone(nodes),
      excluded,
      12,
    );

    expect(first).toBeDefined();
    expect(second).toEqual(first);
    expect(first!.slice(1).every((point, index) => (
      point.x === first![index]!.x || point.y === first![index]!.y
    ))).toBe(true);
    expect(first!.some((point) => point.x <= -12 || point.x >= 312)).toBe(true);
    expect(routeIntersectsNodes(first!, nodes, excluded, 12)).toBe(false);
  });

  it('keeps bounds finite for non-finite external node positions', () => {
    const nodes = [
      graphNode('nan', Number.NaN, 20),
      graphNode('positive-infinity', 400, Number.POSITIVE_INFINITY),
      graphNode('negative-infinity', Number.NEGATIVE_INFINITY, 240),
    ];

    expect(nodes.map(getNodeBounds)).toEqual([
      { id: 'nan', x: 0, y: 20, width: 300, height: 104 },
      { id: 'positive-infinity', x: 400, y: 0, width: 300, height: 104 },
      { id: 'negative-infinity', x: 0, y: 240, width: 300, height: 104 },
    ]);
    expect(calculateGraphBounds(nodes)).toEqual({
      minX: 0,
      minY: 0,
      maxX: 700,
      maxY: 344,
      centerX: 350,
    });
  });

  it('returns undefined when an endpoint is enclosed by another expanded node', () => {
    const nodes = [graphNode('obstacle', 0, 0)];

    expect(findOrthogonalRoute(
      { x: 150, y: 52 },
      { x: 500, y: 52 },
      nodes,
      new Set(),
      12,
    )).toBeUndefined();
  });
});
});

describe('labelRouting.test', () => {
const LABEL_HEIGHT = 24;
const LABEL_LABEL_CLEARANCE = 4;
const ENDPOINT_CLEARANCE = 28;

function routedEdge(id: string, points: Array<{ x: number; y: number }>): FlowGraphEdge {
  return {
    id,
    source: 'source',
    target: 'target',
    type: 'flowEdge',
    label: `parallel-${id}`,
    data: {
      label: `parallel-${id}`,
      geometry: { points },
    },
  };
}

function labelBounds(edge: FlowGraphEdge) {
  const label = String(edge.data?.label ?? edge.label ?? '');
  const position = edge.data?.geometry?.labelPosition;
  expect(position).toBeDefined();
  const width = Math.max(56, label.length * 7 + 16);
  return {
    left: position!.x - width / 2,
    right: position!.x + width / 2,
    top: position!.y - LABEL_HEIGHT / 2,
    bottom: position!.y + LABEL_HEIGHT / 2,
    position: position!,
  };
}

function overlapsWithClearance(
  left: ReturnType<typeof labelBounds>,
  right: ReturnType<typeof labelBounds>,
  clearance: number,
): boolean {
  return left.left < right.right + clearance
    && right.left < left.right + clearance
    && left.top < right.bottom + clearance
    && right.top < left.bottom + clearance;
}

function distanceFromPointToLabel(
  point: { x: number; y: number },
  bounds: ReturnType<typeof labelBounds>,
): number {
  const deltaX = Math.max(bounds.left - point.x, 0, point.x - bounds.right);
  const deltaY = Math.max(bounds.top - point.y, 0, point.y - bounds.bottom);
  return Math.hypot(deltaX, deltaY);
}

function distanceFromPointToHorizontalRoute(
  point: { x: number; y: number },
  minX: number,
  maxX: number,
  y: number,
): number {
  const deltaX = Math.max(minX - point.x, 0, point.x - maxX);
  return Math.hypot(deltaX, point.y - y);
}

function labelAvoidsNode(
  bounds: ReturnType<typeof labelBounds>,
  node: FlowGraphNode,
): boolean {
  const right = node.position.x + (node.width ?? 300);
  const bottom = node.position.y + (node.height ?? 104);
  return bounds.right <= node.position.x
    || bounds.left >= right
    || bounds.bottom <= node.position.y
    || bounds.top >= bottom;
}

describe('positionRoutedEdgeLabels', () => {
  it('keeps a label rectangle clear of every other routed edge segment', () => {
    const horizontal = routedEdge('horizontal', [{ x: 0, y: 0 }, { x: 100, y: 0 }]);
    const vertical = routedEdge('vertical', [{ x: 50, y: -100 }, { x: 50, y: 100 }]);

    const [positionedHorizontal] = positionRoutedEdgeLabels([horizontal, vertical], []);
    const bounds = labelBounds(positionedHorizontal!);

    expect(50 <= bounds.left || 50 >= bounds.right || bounds.bottom <= -100 || bounds.top >= 100).toBe(true);
  });
  it('keeps seven dense routed labels distinct and clear of nodes and endpoints', () => {
    const points = [{ x: 0, y: 120 }, { x: 560, y: 120 }];
    const nodes: FlowGraphNode[] = [
      {
        id: 'obstacle-above',
        type: 'flowNode',
        position: { x: 180, y: 0 },
        width: 200,
        height: 80,
        data: { id: 'obstacle-above', nodeKind: 'ai' },
      },
    ];
    const edges = Array.from({ length: 7 }, (_, index) => routedEdge(String(index), points));

    const first = positionRoutedEdgeLabels(edges, nodes);
    const repeated = positionRoutedEdgeLabels(edges, nodes);
    const bounds = first.map(labelBounds);

    expect(first.map((edge) => edge.data?.geometry?.labelPosition)).toEqual(
      repeated.map((edge) => edge.data?.geometry?.labelPosition),
    );
    bounds.forEach((label, index) => {
      expect(Math.hypot(label.position.x, label.position.y - 120)).toBeGreaterThan(ENDPOINT_CLEARANCE);
      expect(Math.hypot(label.position.x - 560, label.position.y - 120)).toBeGreaterThan(ENDPOINT_CLEARANCE);
      expect(label.right <= 180 || label.left >= 380 || label.bottom <= 0 || label.top >= 80).toBe(true);
      bounds.slice(index + 1).forEach((peer) => {
        expect(overlapsWithClearance(label, peer, LABEL_LABEL_CLEARANCE)).toBe(false);
      });
    });
  });

  it('expands a short-route label instead of returning a missing or known-colliding position', () => {
    const points = [{ x: 0, y: 0 }, { x: 10, y: 0 }];
    const edge = routedEdge('short', points);

    const [positioned] = positionRoutedEdgeLabels([edge], []);
    const bounds = labelBounds(positioned!);

    expect(Math.hypot(bounds.position.x, bounds.position.y)).toBeGreaterThan(ENDPOINT_CLEARANCE);
    expect(Math.hypot(bounds.position.x - 10, bounds.position.y)).toBeGreaterThan(ENDPOINT_CLEARANCE);
    expect(positionRoutedEdgeLabels([edge], [])[0]?.data?.geometry?.labelPosition).toEqual(bounds.position);
  });

  it('keeps the complete label rectangle clear of endpoint markers', () => {
    const points = [{ x: 0, y: 0 }, { x: 70, y: 0 }];
    const [positioned] = positionRoutedEdgeLabels([routedEdge('marker', points)], []);
    const bounds = labelBounds(positioned!);

    expect(distanceFromPointToLabel(points[0]!, bounds)).toBeGreaterThan(ENDPOINT_CLEARANCE);
    expect(distanceFromPointToLabel(points[1]!, bounds)).toBeGreaterThan(ENDPOINT_CLEARANCE);
  });

  it('chooses the nearest safe fallback to a short route near the bottom of a tall graph', () => {
    const points = [{ x: 0, y: 10_000 }, { x: 10, y: 10_000 }];
    const topRightAnchor: FlowGraphNode = {
      id: 'top-right-anchor',
      type: 'flowNode',
      position: { x: 9_700, y: 0 },
      width: 300,
      height: 104,
      data: { id: 'top-right-anchor', nodeKind: 'ai' },
    };
    const localRingBlocker: FlowGraphNode = {
      id: 'local-ring-blocker',
      type: 'flowNode',
      position: { x: -100, y: 9_700 },
      width: 210,
      height: 600,
      data: { id: 'local-ring-blocker', nodeKind: 'ai' },
    };
    const edge = routedEdge('bottom-route', points);

    const nodes = [topRightAnchor, localRingBlocker];
    const [positioned] = positionRoutedEdgeLabels([edge], nodes);
    const [repeated] = positionRoutedEdgeLabels([edge], nodes);
    const bounds = labelBounds(positioned!);

    expect(distanceFromPointToHorizontalRoute(bounds.position, 0, 10, 10_000)).toBeLessThan(400);
    expect(nodes.every((item) => labelAvoidsNode(bounds, item))).toBe(true);
    expect(distanceFromPointToLabel(points[0]!, bounds)).toBeGreaterThan(ENDPOINT_CLEARANCE);
    expect(distanceFromPointToLabel(points[1]!, bounds)).toBeGreaterThan(ENDPOINT_CLEARANCE);
    expect(positioned?.data?.geometry?.labelPosition).toEqual(repeated?.data?.geometry?.labelPosition);
  });

  it('projects a safe external fallback near a short route at the top-right corner', () => {
    const points = [{ x: 9_990, y: 300 }, { x: 10_000, y: 300 }];
    const bottomLeftAnchor: FlowGraphNode = {
      id: 'bottom-left-anchor',
      type: 'flowNode',
      position: { x: 0, y: 10_000 },
      width: 300,
      height: 300,
      data: { id: 'bottom-left-anchor', nodeKind: 'ai' },
    };
    const localRingBlocker: FlowGraphNode = {
      id: 'top-right-ring-blocker',
      type: 'flowNode',
      position: { x: 9_890, y: 0 },
      width: 210,
      height: 600,
      data: { id: 'top-right-ring-blocker', nodeKind: 'ai' },
    };
    const edge = routedEdge('top-right-route', points);
    const nodes = [bottomLeftAnchor, localRingBlocker];

    const [positioned] = positionRoutedEdgeLabels([edge], nodes);
    const [repeated] = positionRoutedEdgeLabels([edge], nodes);
    const bounds = labelBounds(positioned!);

    expect(distanceFromPointToHorizontalRoute(bounds.position, 9_990, 10_000, 300)).toBeLessThan(400);
    expect(nodes.every((item) => labelAvoidsNode(bounds, item))).toBe(true);
    expect(distanceFromPointToLabel(points[0]!, bounds)).toBeGreaterThan(ENDPOINT_CLEARANCE);
    expect(distanceFromPointToLabel(points[1]!, bounds)).toBeGreaterThan(ENDPOINT_CLEARANCE);
    expect(positioned?.data?.geometry?.labelPosition).toEqual(repeated?.data?.geometry?.labelPosition);
  });
});
});

describe('routeWorkflowEdges.test', () => {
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

  it('keeps success on the main axis and gives timeout a clear parallel lane', () => {
    const nodes = [
      graphNode('gate', 0, 0, {
        onSuccess: 'done',
        customHandlers: [handler('on_timeout', 'done')],
      }),
      graphNode('done', 2, 0),
    ];

    const edges = routeWorkflowGraph(nodes).edges;
    const success = edges.find((edge) => edge.label === 'on_success');
    const timeout = edges.find((edge) => edge.label === 'on_timeout');
    const successPoints = success?.data?.geometry?.points ?? [];
    const timeoutPoints = timeout?.data?.geometry?.points ?? [];

    expect(successPoints.every((point) => point.x === 150)).toBe(true);
    expect(timeoutPoints.some((point) => point.x >= 210)).toBe(true);
    expect(timeoutPoints[0]).toEqual({ x: 150, y: 104 });
    expect(timeoutPoints.at(-1)).toEqual({ x: 150, y: 360 });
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
});

describe('semanticEdges.test', () => {
function buildFixture(): FlowGraphNode[] {
  return [
    {
      id: 'start',
      type: 'flowNode',
      position: { x: 0, y: 0 },
      data: {
        id: 'start',
        nodeKind: 'ai',
        onSuccess: 'gate',
        edgeDirection: 'TB',
      },
    },
    {
      id: 'gate',
      type: 'flowNode',
      position: { x: 0, y: 200 },
      data: {
        id: 'gate',
        nodeKind: 'human_approval',
        onApprove: 'next',
        onRework: {
          transition: 'start',
          maxLoopCount: 3,
          keepChanges: true,
          sessionPolicy: 'resume_previous_session',
        },
        edgeDirection: 'TB',
      },
    },
    {
      id: 'next',
      type: 'flowNode',
      position: { x: 0, y: 400 },
      data: {
        id: 'next',
        nodeKind: 'ai',
        edgeDirection: 'TB',
        customHandlers: [
          {
            name: 'on_inline',
            transition: 'inline',
            maxLoopCount: null,
            sessionPolicy: '',
          },
          {
            name: 'on_proceed',
            transition: 'done',
            maxLoopCount: null,
            sessionPolicy: '',
          },
        ],
        transitionMetadata: {
          on_inline: { semantic: 'inline', layoutKind: 'secondary' },
        },
      },
    },
    {
      id: 'inline',
      type: 'flowNode',
      position: { x: -200, y: 600 },
      data: { id: 'inline', nodeKind: 'ai', edgeDirection: 'TB' },
    },
    {
      id: 'done',
      type: 'flowNode',
      position: { x: 200, y: 600 },
      data: { id: 'done', nodeKind: 'terminal', edgeDirection: 'TB' },
    },
  ];
}

describe('extractSemanticEdges', () => {
  it('extracts transition meaning without assigning handles or geometry', () => {
    const edges = extractSemanticEdges(buildFixture());

    expect(edges.map((edge) => ({
      id: edge.id,
      semantic: edge.semantic,
      visualRouteType: edge.visualRouteType,
    }))).toEqual([
      { id: '["start","gate","on_success","main",0]', semantic: 'success', visualRouteType: 'main' },
      { id: '["gate","next","on_approve","main",0]', semantic: 'approve', visualRouteType: 'main' },
      { id: '["gate","start","on_rework","rework",0]', semantic: 'rework', visualRouteType: 'rework' },
      { id: '["next","inline","on_inline","custom",0]', semantic: 'inline', visualRouteType: 'custom' },
      { id: '["next","done","on_proceed","custom",0]', semantic: 'proceed', visualRouteType: 'custom' },
    ]);
    expect(edges.every((edge) => !('sourceHandle' in edge) && !('geometry' in edge))).toBe(true);
  });

  it('keeps source and edge order stable and exposes explicit metadata', () => {
    const edges = extractSemanticEdges(buildFixture());

    expect(edges.map((edge) => [edge.sourceOrder, edge.edgeOrder])).toEqual([
      [0, 0],
      [1, 0],
      [1, 1],
      [2, 0],
      [2, 1],
    ]);
    expect(edges.find((edge) => edge.label === 'on_inline')?.explicitLayoutKind).toBe('secondary');
  });

  it('normalizes only the on_ prefix and preserves custom semantic names', () => {
    expect(normalizeTransitionSemantic('on_success')).toBe('success');
    expect(normalizeTransitionSemantic('retry')).toBe('retry');
    expect(normalizeTransitionSemantic('on_custom_route')).toBe('custom_route');
  });

  it('assigns distinct stable IDs to transitions whose hyphen-delimited parts are ambiguous', () => {
    const nodes = [
      {
        id: 'a-b',
        type: 'flowNode',
        position: { x: 0, y: 0 },
        data: { id: 'a-b', nodeKind: 'ai', edgeDirection: 'TB', onSuccess: 'c' },
      },
      {
        id: 'a',
        type: 'flowNode',
        position: { x: 400, y: 0 },
        data: { id: 'a', nodeKind: 'ai', edgeDirection: 'TB', onSuccess: 'b-c' },
      },
      {
        id: 'b-c',
        type: 'flowNode',
        position: { x: 400, y: 180 },
        data: { id: 'b-c', nodeKind: 'terminal', edgeDirection: 'TB' },
      },
      {
        id: 'c',
        type: 'flowNode',
        position: { x: 0, y: 180 },
        data: { id: 'c', nodeKind: 'terminal', edgeDirection: 'TB' },
      },
    ] satisfies FlowGraphNode[];

    const first = extractSemanticEdges(nodes);
    const second = extractSemanticEdges(structuredClone(nodes));

    expect(first.map((edge) => edge.id)).toEqual([
      '["a-b","c","on_success","main",0]',
      '["a","b-c","on_success","main",0]',
    ]);
    expect([...new Set(first.map((edge) => edge.id))]).toHaveLength(2);
    expect(second.map((edge) => edge.id)).toEqual(first.map((edge) => edge.id));
  });
});
});
