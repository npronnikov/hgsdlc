import { describe, expect, it } from 'vitest';

import type { FlowGraphNode } from './types';
import { resolveNodeCollisions } from './nodeCollisions';

function node(id: string, x: number, y: number, width = 300, height = 104): FlowGraphNode {
  return {
    id,
    type: 'flowNode',
    position: { x, y },
    width,
    height,
    data: { id, nodeKind: 'ai' },
  };
}

function separationBetween(left: FlowGraphNode, right: FlowGraphNode): number {
  const horizontal = Math.max(
    right.position.x - (left.position.x + 300),
    left.position.x - (right.position.x + 300),
  );
  const vertical = Math.max(
    right.position.y - (left.position.y + 104),
    left.position.y - (right.position.y + 104),
  );
  return Math.max(horizontal, vertical);
}

function positionsById(nodes: FlowGraphNode[]): Record<string, { x: number; y: number }> {
  return Object.fromEntries(nodes.map((item) => [item.id, item.position]));
}

function expectPairwiseGap(nodes: FlowGraphNode[], gap: number): void {
  nodes.forEach((left, leftIndex) => {
    nodes.slice(leftIndex + 1).forEach((right) => {
      expect(separationBetween(left, right), `${left.id} overlaps ${right.id}`).toBeGreaterThanOrEqual(gap - 0.001);
    });
  });
}

describe('resolveNodeCollisions', () => {
  it('separates overlapping nodes by the configured gap along the shortest axis', () => {
    const resolved = resolveNodeCollisions([
      node('left', 0, 0),
      node('right', 250, 0),
    ], { gap: 15, maxIterations: Infinity, overlapThreshold: 0.001 });

    const [left, right] = resolved;
    expect(right!.position.x - (left!.position.x + 300)).toBeCloseTo(15, 3);
    expect(left!.position.y).toBe(0);
    expect(right!.position.y).toBe(0);
  });

  it('resolves a chain of collisions and keeps an unrelated node untouched', () => {
    const untouched = node('untouched', 1200, 500);
    const resolved = resolveNodeCollisions([
      node('first', 0, 0),
      node('second', 200, 0),
      node('third', 400, 0),
      untouched,
    ], { gap: 15, maxIterations: Infinity, overlapThreshold: 0.001 });

    const cluster = resolved.slice(0, 3);
    expect(separationBetween(cluster[0]!, cluster[1]!)).toBeCloseTo(15, 2);
    expect(separationBetween(cluster[0]!, cluster[2]!)).toBeGreaterThanOrEqual(15);
    expect(separationBetween(cluster[1]!, cluster[2]!)).toBeCloseTo(15, 2);
    expect(resolved[3]).toBe(untouched);
  });

  it('uses the editor fallback dimensions until React Flow has measured a node', () => {
    const first = node('first', 0, 0);
    const second = node('second', 290, 0);
    first.width = null;
    first.height = null;
    second.width = null;
    second.height = null;

    const resolved = resolveNodeCollisions([first, second], {
      gap: 15,
      maxIterations: Infinity,
      overlapThreshold: 0.001,
    });

    expect(resolved[1]!.position.x - (resolved[0]!.position.x + 300)).toBeCloseTo(15, 3);
  });

  it('uses the width and height measured by React Flow', () => {
    const horizontal = resolveNodeCollisions([
      node('horizontal-first', 0, 0, 120, 60),
      node('horizontal-second', 100, 0, 200, 80),
    ], { gap: 15, maxIterations: Infinity, overlapThreshold: 0.001 });
    const vertical = resolveNodeCollisions([
      node('vertical-first', 0, 0, 120, 60),
      node('vertical-second', 0, 70, 200, 80),
    ], { gap: 15, maxIterations: Infinity, overlapThreshold: 0.001 });

    expect(horizontal[1]!.position.x - (horizontal[0]!.position.x + 120)).toBeCloseTo(15, 3);
    expect(vertical[1]!.position.y - (vertical[0]!.position.y + 60)).toBeCloseTo(15, 3);
  });

  it('normalizes a non-finite iteration override to the finite default', () => {
    const cluster = Array.from({ length: 12 }, (_, index) => node(`node-${index}`, 0, 0));

    const nonFinite = resolveNodeCollisions(cluster, {
      gap: 15,
      maxIterations: Infinity,
      overlapThreshold: 0.001,
    });
    const finiteDefault = resolveNodeCollisions(cluster, {
      gap: 15,
      overlapThreshold: 0.001,
    });

    expect(nonFinite.map((item) => item.position)).toEqual(
      finiteDefault.map((item) => item.position),
    );
  });

  it('fully separates sixteen identical nodes with the default finite bound', () => {
    const dense = Array.from({ length: 16 }, (_, index) => node(`node-${String(index).padStart(2, '0')}`, 0, 0));

    const resolved = resolveNodeCollisions(dense);

    expectPairwiseGap(resolved, 15);
  });

  it('uses node ids as a stable dense-cluster tie-break independent of input order', () => {
    const dense = Array.from({ length: 16 }, (_, index) => node(`node-${String(index).padStart(2, '0')}`, 0, 0));
    const reversed = [...dense].reverse();

    const expected = resolveNodeCollisions(dense);
    const reordered = resolveNodeCollisions(reversed);
    const repeated = resolveNodeCollisions(dense);

    expect(reordered.map((item) => item.id)).toEqual(reversed.map((item) => item.id));
    expect(positionsById(reordered)).toEqual(positionsById(expected));
    expect(positionsById(repeated)).toEqual(positionsById(expected));
    expectPairwiseGap(reordered, 15);
  });

  it.each([
    ['NaN gap and infinite threshold', { gap: Number.NaN, overlapThreshold: Number.POSITIVE_INFINITY }],
    ['infinite gap and NaN threshold', { gap: Number.POSITIVE_INFINITY, overlapThreshold: Number.NaN }],
  ])('normalizes %s to safe defaults', (_scenario, options) => {
    const untouched = node('untouched', 2_000, 700);
    const input = [node('left', 0, 0), node('right', 250, 0), untouched];

    const resolved = resolveNodeCollisions(input, options);
    const expected = resolveNodeCollisions(input);

    expect(resolved.map((item) => item.position)).toEqual(expected.map((item) => item.position));
    expect(resolved.every((item) => Number.isFinite(item.position.x) && Number.isFinite(item.position.y))).toBe(true);
    expect(resolved[2]).toBe(untouched);
  });

  it('clamps a negative gap to zero', () => {
    const [left, right] = resolveNodeCollisions([
      node('left', 0, 0),
      node('right', 250, 0),
    ], { gap: -100, overlapThreshold: 0.001 });

    expect(right!.position.x - (left!.position.x + 300)).toBeCloseTo(0, 3);
  });

  it('contains non-finite node positions instead of poisoning the collision cluster', () => {
    const resolved = resolveNodeCollisions([
      node('nan', Number.NaN, Number.POSITIVE_INFINITY),
      node('peer', 20, 20),
      node('untouched', 2_000, 700),
    ]);

    expect(resolved.every((item) => (
      Number.isFinite(item.position.x) && Number.isFinite(item.position.y)
    ))).toBe(true);
    expect(resolved.find((item) => item.id === 'untouched')?.position).toEqual({ x: 2_000, y: 700 });
  });
});
