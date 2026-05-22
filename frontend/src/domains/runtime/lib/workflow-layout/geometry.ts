import type { FlowGraphNode } from '../types';
import type { Point } from './types';

export interface NodeBounds {
  id: string;
  x: number;
  y: number;
  width: number;
  height: number;
}
export interface GraphBounds {
  minX: number;
  minY: number;
  maxX: number;
  maxY: number;
  centerX: number;
}

const DEFAULT_NODE_WIDTH = 300;
const DEFAULT_NODE_HEIGHT = 104;
const EPSILON = 0.000_001;

function positiveDimension(value: number | null | undefined, fallback: number): number {
  return typeof value === 'number' && Number.isFinite(value) && value > 0 ? value : fallback;
}

export function normalizeCoordinate(value: number | null | undefined): number {
  return typeof value === 'number' && Number.isFinite(value) ? value : 0;
}

export function getNodeBounds(node: FlowGraphNode): NodeBounds {
  return {
    id: node.id,
    x: normalizeCoordinate(node.position?.x),
    y: normalizeCoordinate(node.position?.y),
    width: positiveDimension(node.width, DEFAULT_NODE_WIDTH),
    height: positiveDimension(node.height, DEFAULT_NODE_HEIGHT),
  };
}

export function calculateGraphBounds(nodes: FlowGraphNode[]): GraphBounds {
  if (nodes.length === 0) {
    return { minX: 0, minY: 0, maxX: 0, maxY: 0, centerX: 0 };
  }
  const nodeBounds = nodes.map(getNodeBounds);
  const minX = Math.min(...nodeBounds.map((bounds) => bounds.x));
  const minY = Math.min(...nodeBounds.map((bounds) => bounds.y));
  const maxX = Math.max(...nodeBounds.map((bounds) => bounds.x + bounds.width));
  const maxY = Math.max(...nodeBounds.map((bounds) => bounds.y + bounds.height));
  return { minX, minY, maxX, maxY, centerX: (minX + maxX) / 2 };
}

export function expandBounds(bounds: NodeBounds, clearance: number): NodeBounds {
  return {
    ...bounds,
    x: bounds.x - clearance,
    y: bounds.y - clearance,
    width: bounds.width + clearance * 2,
    height: bounds.height + clearance * 2,
  };
}

export function segmentIntersectsBounds(start: Point, end: Point, bounds: NodeBounds): boolean {
  if (Math.abs(start.y - end.y) <= EPSILON) {
    if (start.y <= bounds.y + EPSILON || start.y >= bounds.y + bounds.height - EPSILON) {
      return false;
    }
    return Math.max(Math.min(start.x, end.x), bounds.x)
      < Math.min(Math.max(start.x, end.x), bounds.x + bounds.width) - EPSILON;
  }
  if (Math.abs(start.x - end.x) <= EPSILON) {
    if (start.x <= bounds.x + EPSILON || start.x >= bounds.x + bounds.width - EPSILON) {
      return false;
    }
    return Math.max(Math.min(start.y, end.y), bounds.y)
      < Math.min(Math.max(start.y, end.y), bounds.y + bounds.height) - EPSILON;
  }
  return true;
}

export function routeIntersectsNodes(
  points: Point[],
  nodes: FlowGraphNode[],
  excludedNodeIds: Set<string> = new Set(),
  clearance = 0,
): boolean {
  const obstacles = nodes
    .filter((node) => !excludedNodeIds.has(node.id))
    .map((node) => expandBounds(getNodeBounds(node), clearance));
  return points.slice(1).some((point, index) => (
    obstacles.some((bounds) => segmentIntersectsBounds(points[index]!, point, bounds))
  ));
}

export function simplifyOrthogonalPoints(points: Point[]): Point[] {
  const unique = points.filter((point, index) => (
    index === 0
    || point.x !== points[index - 1]!.x
    || point.y !== points[index - 1]!.y
  ));
  return unique.filter((point, index) => {
    if (index === 0 || index === unique.length - 1) {
      return true;
    }
    const previous = unique[index - 1]!;
    const next = unique[index + 1]!;
    return !(
      (previous.x === point.x && point.x === next.x)
      || (previous.y === point.y && point.y === next.y)
    );
  });
}

export function pointsToSvgPath(points: Point[]): string {
  return points.map((point, index) => `${index === 0 ? 'M' : 'L'} ${point.x},${point.y}`).join(' ');
}

interface SearchEntry {
  pointIndex: number;
  direction: 0 | 1 | 2;
  cost: number;
  sequence: number;
}

class SearchQueue {
  private readonly entries: SearchEntry[] = [];

  push(entry: SearchEntry): void {
    this.entries.push(entry);
    let index = this.entries.length - 1;
    while (index > 0) {
      const parent = Math.floor((index - 1) / 2);
      if (!SearchQueue.precedes(entry, this.entries[parent]!)) {
        break;
      }
      this.entries[index] = this.entries[parent]!;
      index = parent;
    }
    this.entries[index] = entry;
  }

  pop(): SearchEntry | undefined {
    const first = this.entries[0];
    const last = this.entries.pop();
    if (!first || !last || this.entries.length === 0) {
      return first;
    }
    let index = 0;
    while (true) {
      const left = index * 2 + 1;
      const right = left + 1;
      if (left >= this.entries.length) {
        break;
      }
      const child = right < this.entries.length
        && SearchQueue.precedes(this.entries[right]!, this.entries[left]!)
        ? right
        : left;
      if (!SearchQueue.precedes(this.entries[child]!, last)) {
        break;
      }
      this.entries[index] = this.entries[child]!;
      index = child;
    }
    this.entries[index] = last;
    return first;
  }

  private static precedes(left: SearchEntry, right: SearchEntry): boolean {
    return left.cost < right.cost
      || (left.cost === right.cost && left.sequence < right.sequence);
  }
}

function pointStrictlyInsideBounds(point: Point, bounds: NodeBounds): boolean {
  return point.x > bounds.x + EPSILON
    && point.x < bounds.x + bounds.width - EPSILON
    && point.y > bounds.y + EPSILON
    && point.y < bounds.y + bounds.height - EPSILON;
}

/**
 * Finds a deterministic rectilinear detour on the visibility grid formed by
 * obstacle boundaries. External coordinates make the search finite while
 * still leaving a route around every finite set of non-enclosing obstacles.
 */
export function findOrthogonalRoute(
  start: Point,
  end: Point,
  nodes: FlowGraphNode[],
  excludedNodeIds: Set<string> = new Set(),
  clearance = 0,
  externalPadding = 96,
): Point[] | undefined {
  const obstacles = nodes
    .filter((node) => !excludedNodeIds.has(node.id))
    .map((node) => expandBounds(getNodeBounds(node), clearance));
  if (obstacles.some((bounds) => (
    pointStrictlyInsideBounds(start, bounds) || pointStrictlyInsideBounds(end, bounds)
  ))) {
    return undefined;
  }

  const graphBounds = calculateGraphBounds(nodes);
  const xs = [...new Set([
    start.x,
    end.x,
    graphBounds.minX - clearance - externalPadding,
    graphBounds.maxX + clearance + externalPadding,
    ...obstacles.flatMap((bounds) => [bounds.x, bounds.x + bounds.width]),
  ])].sort((left, right) => left - right);
  const ys = [...new Set([
    start.y,
    end.y,
    graphBounds.minY - clearance - externalPadding,
    graphBounds.maxY + clearance + externalPadding,
    ...obstacles.flatMap((bounds) => [bounds.y, bounds.y + bounds.height]),
  ])].sort((left, right) => left - right);
  const points: Point[] = [];
  const pointIndexByGrid = new Map<string, number>();
  ys.forEach((y, yIndex) => {
    xs.forEach((x, xIndex) => {
      const point = { x, y };
      if (!obstacles.some((bounds) => pointStrictlyInsideBounds(point, bounds))) {
        pointIndexByGrid.set(`${xIndex}:${yIndex}`, points.length);
        points.push(point);
      }
    });
  });
  const startIndex = points.findIndex((point) => point.x === start.x && point.y === start.y);
  const endIndex = points.findIndex((point) => point.x === end.x && point.y === end.y);
  if (startIndex < 0 || endIndex < 0) {
    return undefined;
  }

  const gridByPointIndex = new Map<number, { x: number; y: number }>();
  pointIndexByGrid.forEach((pointIndex, key) => {
    const [x, y] = key.split(':').map(Number);
    gridByPointIndex.set(pointIndex, { x: x!, y: y! });
  });
  const routeSegmentIsSafe = (from: Point, to: Point): boolean => (
    !obstacles.some((bounds) => segmentIntersectsBounds(from, to, bounds))
  );
  const neighbours = (pointIndex: number): Array<{ pointIndex: number; direction: 1 | 2 }> => {
    const grid = gridByPointIndex.get(pointIndex)!;
    const current = points[pointIndex]!;
    const result: Array<{ pointIndex: number; direction: 1 | 2 }> = [];
    for (const [dx, dy, direction] of [
      [-1, 0, 1],
      [1, 0, 1],
      [0, -1, 2],
      [0, 1, 2],
    ] as const) {
      for (
        let x = grid.x + dx, y = grid.y + dy;
        x >= 0 && x < xs.length && y >= 0 && y < ys.length;
        x += dx, y += dy
      ) {
        const candidateIndex = pointIndexByGrid.get(`${x}:${y}`);
        if (candidateIndex === undefined) {
          continue;
        }
        if (routeSegmentIsSafe(current, points[candidateIndex]!)) {
          result.push({ pointIndex: candidateIndex, direction });
        }
        break;
      }
    }
    return result;
  };

  const queue = new SearchQueue();
  const costs = new Map<string, number>();
  const previous = new Map<string, string>();
  let sequence = 0;
  const startKey = `${startIndex}:0`;
  costs.set(startKey, 0);
  queue.push({ pointIndex: startIndex, direction: 0, cost: 0, sequence: sequence++ });
  let endKey: string | undefined;
  while (true) {
    const current = queue.pop();
    if (!current) {
      break;
    }
    const currentKey = `${current.pointIndex}:${current.direction}`;
    if (current.cost !== costs.get(currentKey)) {
      continue;
    }
    if (current.pointIndex === endIndex) {
      endKey = currentKey;
      break;
    }
    for (const neighbour of neighbours(current.pointIndex)) {
      const from = points[current.pointIndex]!;
      const to = points[neighbour.pointIndex]!;
      const distance = Math.abs(to.x - from.x) + Math.abs(to.y - from.y);
      const bendCost = current.direction !== 0 && current.direction !== neighbour.direction ? 24 : 0;
      const nextCost = current.cost + distance + bendCost;
      const nextKey = `${neighbour.pointIndex}:${neighbour.direction}`;
      if (nextCost >= (costs.get(nextKey) ?? Number.POSITIVE_INFINITY)) {
        continue;
      }
      costs.set(nextKey, nextCost);
      previous.set(nextKey, currentKey);
      queue.push({
        pointIndex: neighbour.pointIndex,
        direction: neighbour.direction,
        cost: nextCost,
        sequence: sequence++,
      });
    }
  }
  if (!endKey) {
    return undefined;
  }
  const reversed: Point[] = [];
  let key: string | undefined = endKey;
  while (key) {
    const pointIndex = Number(key.slice(0, key.indexOf(':')));
    reversed.push(points[pointIndex]!);
    key = previous.get(key);
  }
  return simplifyOrthogonalPoints(reversed.reverse());
}
