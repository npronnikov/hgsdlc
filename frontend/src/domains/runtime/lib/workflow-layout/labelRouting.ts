import type { FlowGraphEdge, FlowGraphNode } from '../types';
import { calculateGraphBounds, getNodeBounds } from './geometry';
import type { Point } from './types';

interface Rectangle {
  x: number;
  y: number;
  width: number;
  height: number;
}

interface RouteSegment {
  start: Point;
  end: Point;
}

const LABEL_HEIGHT = 24;
const LABEL_NODE_CLEARANCE = 6;
const LABEL_LABEL_CLEARANCE = 4;
const LABEL_EDGE_CLEARANCE = 3;
const ENDPOINT_CLEARANCE = 28;
const SEGMENT_FRACTIONS = [0.5, 0.25, 0.75, 0.125, 0.375, 0.625, 0.875];
const CANDIDATE_RINGS = 8;

function labelRectangle(label: string, position: Point): Rectangle {
  const width = Math.max(56, label.length * 7 + 16);
  return {
    x: position.x - width / 2,
    y: position.y - LABEL_HEIGHT / 2,
    width,
    height: LABEL_HEIGHT,
  };
}

function rectanglesOverlap(left: Rectangle, right: Rectangle, clearance: number): boolean {
  return left.x < right.x + right.width + clearance
    && right.x < left.x + left.width + clearance
    && left.y < right.y + right.height + clearance
    && right.y < left.y + left.height + clearance;
}

function segmentIntersectsRectangle(
  segment: RouteSegment,
  rectangle: Rectangle,
  clearance: number,
): boolean {
  const left = rectangle.x - clearance;
  const right = rectangle.x + rectangle.width + clearance;
  const top = rectangle.y - clearance;
  const bottom = rectangle.y + rectangle.height + clearance;
  if (segment.start.y === segment.end.y) {
    return segment.start.y >= top && segment.start.y <= bottom
      && Math.max(Math.min(segment.start.x, segment.end.x), left)
        <= Math.min(Math.max(segment.start.x, segment.end.x), right);
  }
  if (segment.start.x === segment.end.x) {
    return segment.start.x >= left && segment.start.x <= right
      && Math.max(Math.min(segment.start.y, segment.end.y), top)
        <= Math.min(Math.max(segment.start.y, segment.end.y), bottom);
  }
  return rectanglesOverlap({
    x: Math.min(segment.start.x, segment.end.x),
    y: Math.min(segment.start.y, segment.end.y),
    width: Math.abs(segment.end.x - segment.start.x),
    height: Math.abs(segment.end.y - segment.start.y),
  }, rectangle, clearance);
}

function labelCandidates(points: Point[], label: string): Point[] {
  const labelWidth = Math.max(56, label.length * 7 + 16);
  const segments = points.slice(1).map((end, order) => {
    const start = points[order]!;
    return {
      start,
      end,
      order,
      horizontal: start.y === end.y,
      length: Math.abs(end.x - start.x) + Math.abs(end.y - start.y),
    };
  }).filter((segment) => segment.length > 0)
    .sort((left, right) => (
      Number(right.horizontal) - Number(left.horizontal)
      || right.length - left.length
      || left.order - right.order
    ));

  return segments.flatMap((segment) => SEGMENT_FRACTIONS.flatMap((fraction) => {
    const point = {
      x: segment.start.x + (segment.end.x - segment.start.x) * fraction,
      y: segment.start.y + (segment.end.y - segment.start.y) * fraction,
    };
    return Array.from({ length: CANDIDATE_RINGS }, (_, ring) => {
      const ringDistance = ring * (LABEL_HEIGHT + LABEL_LABEL_CLEARANCE);
      return segment.horizontal
        ? [
          { x: point.x, y: point.y - LABEL_HEIGHT / 2 - 4 - ringDistance },
          { x: point.x, y: point.y + LABEL_HEIGHT / 2 + 4 + ringDistance },
        ]
        : [
          { x: point.x + labelWidth / 2 + 8 + ringDistance, y: point.y },
          { x: point.x - labelWidth / 2 - 8 - ringDistance, y: point.y },
        ];
    }).flat();
  }));
}

function distanceFromPointToRectangle(point: Point, rectangle: Rectangle): number {
  const deltaX = Math.max(
    rectangle.x - point.x,
    0,
    point.x - (rectangle.x + rectangle.width),
  );
  const deltaY = Math.max(
    rectangle.y - point.y,
    0,
    point.y - (rectangle.y + rectangle.height),
  );
  return Math.hypot(deltaX, deltaY);
}

function farEnoughFromEndpoints(position: Point, points: Point[], label: string): boolean {
  const source = points[0];
  const target = points.at(-1);
  const rectangle = labelRectangle(label, position);
  return Boolean(source && target)
    && distanceFromPointToRectangle(source!, rectangle) > ENDPOINT_CLEARANCE
    && distanceFromPointToRectangle(target!, rectangle) > ENDPOINT_CLEARANCE;
}

function routeBounds(edges: FlowGraphEdge[], nodes: FlowGraphNode[]): {
  minX: number;
  maxX: number;
  minY: number;
  maxY: number;
} {
  if (nodes.length > 0) {
    return calculateGraphBounds(nodes);
  }
  const points = edges.flatMap((edge) => edge.data?.geometry?.points ?? []);
  if (points.length === 0) {
    return { minX: 0, maxX: 0, minY: 0, maxY: 0 };
  }
  return {
    minX: Math.min(...points.map((point) => point.x)),
    maxX: Math.max(...points.map((point) => point.x)),
    minY: Math.min(...points.map((point) => point.y)),
    maxY: Math.max(...points.map((point) => point.y)),
  };
}

function externalRingCount(edgeCount: number): number {
  return Math.max(16, edgeCount * 2 + 4);
}

function externalDistance(ring: number): number {
  return 48 + ring * (LABEL_HEIGHT + LABEL_LABEL_CLEARANCE);
}

function uniquePoints(points: Point[]): Point[] {
  const seen = new Set<string>();
  return points.filter((point) => {
    const key = JSON.stringify([point.x, point.y]);
    if (seen.has(key)) return false;
    seen.add(key);
    return true;
  });
}

function routeAnchors(points: Point[]): Point[] {
  const projected = points.slice(1).flatMap((end, index) => {
    const start = points[index]!;
    return [0.25, 0.5, 0.75].map((fraction) => ({
      x: start.x + (end.x - start.x) * fraction,
      y: start.y + (end.y - start.y) * fraction,
    }));
  });
  return uniquePoints([...points, ...projected]);
}

function clamp(value: number, min: number, max: number): number {
  return Math.max(min, Math.min(max, value));
}

function projectedExternalCandidates(
  bounds: ReturnType<typeof routeBounds>,
  route: Point[],
  edgeCount: number,
): Point[] {
  const anchors = routeAnchors(route);
  return uniquePoints(Array.from({ length: externalRingCount(edgeCount) }, (_, ring) => {
    const distance = externalDistance(ring);
    return anchors.flatMap((anchor) => [
      { x: clamp(anchor.x, bounds.minX, bounds.maxX), y: bounds.minY - distance },
      { x: clamp(anchor.x, bounds.minX, bounds.maxX), y: bounds.maxY + distance },
      { x: bounds.minX - distance, y: clamp(anchor.y, bounds.minY, bounds.maxY) },
      { x: bounds.maxX + distance, y: clamp(anchor.y, bounds.minY, bounds.maxY) },
    ]);
  }).flat());
}

function globalMidpointCandidates(
  bounds: ReturnType<typeof routeBounds>,
  edgeCount: number,
): Point[] {
  const centerX = (bounds.minX + bounds.maxX) / 2;
  const centerY = (bounds.minY + bounds.maxY) / 2;
  return Array.from({ length: externalRingCount(edgeCount) }, (_, ring) => {
    const distance = externalDistance(ring);
    return [
      { x: centerX, y: bounds.minY - distance },
      { x: centerX, y: bounds.maxY + distance },
      { x: bounds.minX - distance, y: centerY },
      { x: bounds.maxX + distance, y: centerY },
    ];
  }).flat();
}

function isSafeLabel(
  rectangle: Rectangle,
  nodeRectangles: Rectangle[],
  reservations: Rectangle[],
  routeObstacles: RouteSegment[],
): boolean {
  return !nodeRectangles.some((node) => (
    rectanglesOverlap(rectangle, node, LABEL_NODE_CLEARANCE)
  )) && !reservations.some((reservation) => (
    rectanglesOverlap(rectangle, reservation, LABEL_LABEL_CLEARANCE)
  )) && !routeObstacles.some((segment) => (
    segmentIntersectsRectangle(segment, rectangle, LABEL_EDGE_CLEARANCE)
  ));
}

function distanceFromPointToSegment(point: Point, start: Point, end: Point): number {
  const deltaX = end.x - start.x;
  const deltaY = end.y - start.y;
  const lengthSquared = deltaX * deltaX + deltaY * deltaY;
  if (lengthSquared === 0) return Math.hypot(point.x - start.x, point.y - start.y);
  const projection = Math.max(0, Math.min(1, (
    (point.x - start.x) * deltaX + (point.y - start.y) * deltaY
  ) / lengthSquared));
  return Math.hypot(
    point.x - (start.x + projection * deltaX),
    point.y - (start.y + projection * deltaY),
  );
}

function distanceFromPointToRoute(point: Point, points: Point[]): number {
  return Math.min(...points.slice(1).map((end, index) => (
    distanceFromPointToSegment(point, points[index]!, end)
  )));
}

function nearestSafeCandidate(
  candidates: Point[],
  label: string,
  route: Point[],
  nodeRectangles: Rectangle[],
  reservations: Rectangle[],
  routeObstacles: RouteSegment[],
): { position: Point; rectangle: Rectangle } | undefined {
  return candidates
    .map((position, order) => ({
      position,
      order,
      rectangle: labelRectangle(label, position),
      routeDistance: distanceFromPointToRoute(position, route),
    }))
    .filter(({ position, rectangle }) => (
      farEnoughFromEndpoints(position, route, label)
      && isSafeLabel(rectangle, nodeRectangles, reservations, routeObstacles)
    ))
    .sort((left, right) => left.routeDistance - right.routeDistance || left.order - right.order)[0];
}

export function positionRoutedEdgeLabels(
  edges: FlowGraphEdge[],
  nodes: FlowGraphNode[],
): FlowGraphEdge[] {
  const nodeRectangles: Rectangle[] = nodes.map((node) => {
    const bounds = getNodeBounds(node);
    return { x: bounds.x, y: bounds.y, width: bounds.width, height: bounds.height };
  });
  const reservations: Rectangle[] = [];
  const bounds = routeBounds(edges, nodes);
  const segmentsByEdge = edges.map((edge) => {
    const points = edge.data?.geometry?.points ?? [];
    return points.slice(1).map((end, index) => ({ start: points[index]!, end }));
  });

  return edges.map((edge, edgeIndex) => {
    const geometry = edge.data?.geometry;
    const label = String(edge.data?.label ?? edge.label ?? '');
    if (!geometry || geometry.points.length < 2 || !label) {
      return edge;
    }
    const routeObstacles = segmentsByEdge.flatMap((segments, index) => (
      index === edgeIndex ? [] : segments
    ));
    const selected = nearestSafeCandidate(
      labelCandidates(geometry.points, label),
      label,
      geometry.points,
      nodeRectangles,
      reservations,
      routeObstacles,
    ) ?? nearestSafeCandidate(
      projectedExternalCandidates(bounds, geometry.points, edges.length),
      label,
      geometry.points,
      nodeRectangles,
      reservations,
      routeObstacles,
    ) ?? nearestSafeCandidate(
      globalMidpointCandidates(bounds, edges.length),
      label,
      geometry.points,
      nodeRectangles,
      reservations,
      routeObstacles,
    );
    if (!selected) return edge;
    reservations.push(selected.rectangle);
    return {
      ...edge,
      data: {
        ...edge.data,
        geometry: {
          ...geometry,
          labelPosition: selected.position,
        },
      },
    };
  });
}
