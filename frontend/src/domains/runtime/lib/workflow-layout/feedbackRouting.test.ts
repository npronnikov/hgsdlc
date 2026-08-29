import { describe, expect, it } from 'vitest';

import type { FlowGraphNode } from '../types';
import { allocateReusableLane, type LaneReservation } from './allocateLanes';
import { routeIntersectsNodes } from './geometry';
import { normalizeRoutingConfig, routeFeedbackEdges } from './feedbackRouting';
import type { ClassifiedWorkflowEdge, Point, RoutingKind } from './types';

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
