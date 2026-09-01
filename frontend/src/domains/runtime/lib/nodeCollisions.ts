/**
 * Раздвигает пересекающиеся ReactFlow-ноды после ручного перемещения.
 *
 * Алгоритм основан на React Flow Node Collisions: каждая пересекающаяся пара
 * смещается поровну по оси с наименьшей глубиной пересечения. Повторные проходы
 * разрешают цепочки коллизий, не затрагивая уже свободные ноды.
 */

import type { FlowGraphNode } from './types';

const DEFAULT_NODE_WIDTH = 300;
const DEFAULT_NODE_HEIGHT = 104;
const DEFAULT_MAX_ITERATIONS = 50;
const DEFAULT_GAP = 15;
const DEFAULT_OVERLAP_THRESHOLD = 0.5;

export interface ResolveNodeCollisionsOptions {
  gap?: number;
  maxIterations?: number;
  overlapThreshold?: number;
}

interface CollisionBounds {
  x: number;
  y: number;
  width: number;
  height: number;
  node: FlowGraphNode;
  moved: boolean;
  originalIndex: number;
}

function positiveSize(value: number | null | undefined, fallback: number): number {
  return typeof value === 'number' && Number.isFinite(value) && value > 0
    ? value
    : fallback;
}

function compareNodeIds(left: string, right: string): number {
  return left < right ? -1 : left > right ? 1 : 0;
}

function finiteNonNegative(value: number | undefined, fallback: number): number {
  return typeof value === 'number' && Number.isFinite(value)
    ? Math.max(0, value)
    : fallback;
}

function finitePosition(value: number | null | undefined): number {
  return typeof value === 'number' && Number.isFinite(value) ? value : 0;
}

export function resolveNodeCollisions(
  nodes: FlowGraphNode[],
  options: ResolveNodeCollisionsOptions = {},
): FlowGraphNode[] {
  const gap = finiteNonNegative(options.gap, DEFAULT_GAP);
  const overlapThreshold = finiteNonNegative(
    options.overlapThreshold,
    DEFAULT_OVERLAP_THRESHOLD,
  );
  const { maxIterations } = options;
  const derivedIterationLimit = Math.max(DEFAULT_MAX_ITERATIONS, nodes.length * 8);
  const iterationLimit = Number.isFinite(maxIterations)
    ? Math.max(0, Math.floor(maxIterations!))
    : derivedIterationLimit;
  const padding = Math.max(0, gap) / 2;
  const bounds: CollisionBounds[] = nodes.map((node, originalIndex) => ({
    x: finitePosition(node.position?.x) - padding,
    y: finitePosition(node.position?.y) - padding,
    width: positiveSize(node.width, DEFAULT_NODE_WIDTH) + padding * 2,
    height: positiveSize(node.height, DEFAULT_NODE_HEIGHT) + padding * 2,
    node,
    moved: !Number.isFinite(node.position?.x) || !Number.isFinite(node.position?.y),
    originalIndex,
  })).sort((left, right) => (
    left.y - right.y
    || left.x - right.x
    || compareNodeIds(left.node.id, right.node.id)
  ));

  const overlaps = (left: CollisionBounds, right: CollisionBounds): boolean => {
    const overlapX = Math.min(left.x + left.width, right.x + right.width)
      - Math.max(left.x, right.x);
    const overlapY = Math.min(left.y + left.height, right.y + right.height)
      - Math.max(left.y, right.y);
    return overlapX > overlapThreshold && overlapY > overlapThreshold;
  };

  for (let iteration = 0; iteration < iterationLimit; iteration += 1) {
    let collisionFound = false;

    for (let leftIndex = 0; leftIndex < bounds.length; leftIndex += 1) {
      for (let rightIndex = leftIndex + 1; rightIndex < bounds.length; rightIndex += 1) {
        const left = bounds[leftIndex]!;
        const right = bounds[rightIndex]!;
        const deltaX = left.x + left.width / 2 - (right.x + right.width / 2);
        const deltaY = left.y + left.height / 2 - (right.y + right.height / 2);
        const overlapX = (left.width + right.width) / 2 - Math.abs(deltaX);
        const overlapY = (left.height + right.height) / 2 - Math.abs(deltaY);

        if (overlapX <= overlapThreshold || overlapY <= overlapThreshold) {
          continue;
        }

        collisionFound = true;
        left.moved = true;
        right.moved = true;

        if (overlapX < overlapY) {
          const offset = overlapX / 2 * (deltaX > 0 ? 1 : -1);
          left.x += offset;
          right.x -= offset;
        } else {
          const offset = overlapY / 2 * (deltaY > 0 ? 1 : -1);
          left.y += offset;
          right.y -= offset;
        }
      }
    }

    if (!collisionFound) {
      break;
    }
  }

  if (bounds.some((left, leftIndex) => (
    bounds.slice(leftIndex + 1).some((right) => overlaps(left, right))
  ))) {
    const placed: CollisionBounds[] = [];
    bounds.sort((left, right) => (
      left.y - right.y
      || left.x - right.x
      || compareNodeIds(left.node.id, right.node.id)
    ));
    bounds.forEach((entry) => {
      let nextY = entry.y;
      for (let attempt = 0; attempt <= placed.length; attempt += 1) {
        entry.y = nextY;
        const colliding = placed.filter((candidate) => overlaps(entry, candidate));
        if (colliding.length === 0) break;
        nextY = Math.max(...colliding.map((candidate) => candidate.y + candidate.height));
        entry.moved = true;
      }
      placed.push(entry);
    });
  }

  return bounds.sort((left, right) => left.originalIndex - right.originalIndex).map((entry) => entry.moved
    ? {
        ...entry.node,
        position: {
          x: entry.x + padding,
          y: entry.y + padding,
        },
      }
    : entry.node);
}
