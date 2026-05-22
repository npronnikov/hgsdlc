import { describe, expect, it } from 'vitest';

import type { FlowGraphNode } from '../types';
import { calculateGraphBounds, findOrthogonalRoute, getNodeBounds, routeIntersectsNodes } from './geometry';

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
