import { describe, expect, it } from 'vitest';

import type { FlowGraphEdge, FlowGraphNode } from '../types';
import { positionRoutedEdgeLabels } from './labelRouting';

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
