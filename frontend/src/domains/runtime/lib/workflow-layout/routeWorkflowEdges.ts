import { MarkerType } from 'reactflow';

import type { EdgeDirection, FlowGraphEdge, FlowGraphNode, FlowNodeData } from '../types';
import { classifyWorkflowGraph } from './classifyEdges';
import {
  calculateGraphBounds,
  findOrthogonalRoute,
  getNodeBounds,
  normalizeCoordinate,
  routeIntersectsNodes,
  simplifyOrthogonalPoints,
} from './geometry';
import { positionRoutedEdgeLabels } from './labelRouting';
import {
  normalizeRoutingConfig,
  routeFeedbackEdges,
  type RoutingConfig,
} from './feedbackRouting';
import type {
  ClassifiedWorkflowEdge,
  FeedbackSide,
  Point,
  RankedWorkflowGraph,
  RoutedEdgeGeometry,
  SemanticEdge,
} from './types';

type EdgeMarker = { type: MarkerType.ArrowClosed; color: string };

interface ParallelRoute {
  index: number;
  count: number;
}

interface ForwardEndpointFanout {
  sourceIndex: number;
  sourceCount: number;
  sourceDiverges: boolean;
  targetIndex: number;
  targetCount: number;
  targetConverges: boolean;
}

const PARALLEL_ROUTE_GAP = 36;
const TWO_ROUTE_BRANCH_GAP = 72;
const ROUTE_NODE_CLEARANCE = 12;
const PORT_ESCAPE = 24;

const EDGE_MARKERS: Record<ClassifiedWorkflowEdge['visualRouteType'], EdgeMarker> = {
  main: { type: MarkerType.ArrowClosed, color: 'var(--primary)' },
  outcome: { type: MarkerType.ArrowClosed, color: 'var(--warning)' },
  rework: { type: MarkerType.ArrowClosed, color: 'var(--danger)' },
  custom: { type: MarkerType.ArrowClosed, color: 'var(--text-muted)' },
};

export interface RoutedWorkflowGraph {
  nodes: FlowGraphNode[];
  edges: FlowGraphEdge[];
  ranks: Map<string, number>;
  layoutSignature: string;
  routingSignature: string;
}

function directionOf(nodes: FlowGraphNode[]): EdgeDirection {
  return nodes.find((node) => node.data?.edgeDirection)?.data?.edgeDirection ?? 'TB';
}

function layoutSignatureFromGraph(nodes: FlowGraphNode[], graph: RankedWorkflowGraph): string {
  return JSON.stringify({
    nodes: nodes.map((node, order) => ({
      id: node.id,
      order,
      width: typeof node.width === 'number' && node.width > 0 ? node.width : 300,
      height: typeof node.height === 'number' && node.height > 0 ? node.height : 104,
      rank: graph.ranks.get(node.id) ?? 0,
    })),
    edges: graph.forwardEdges.map((edge) => ({
      id: edge.id,
      source: edge.source,
      target: edge.target,
      label: edge.label,
    })),
  });
}

export function buildWorkflowLayoutSignature(nodes: FlowGraphNode[]): string {
  return layoutSignatureFromGraph(nodes, classifyWorkflowGraph(nodes));
}

export function buildWorkflowRoutingInputSignature(nodes: FlowGraphNode[]): string {
  const graph = classifyWorkflowGraph(nodes);
  return JSON.stringify({
    nodes: nodes.map((node, nodeOrder) => ({
      id: node.id,
      nodeOrder,
      width: typeof node.width === 'number' && node.width > 0 ? node.width : 300,
      height: typeof node.height === 'number' && node.height > 0 ? node.height : 104,
    })),
    edges: graph.edges.map((edge) => ({
      id: edge.id,
      source: edge.source,
      target: edge.target,
      label: edge.label,
      semantic: edge.semantic,
      explicitLayoutKind: edge.explicitLayoutKind ?? '',
      layoutKind: edge.layoutKind,
      routingKind: edge.routingKind,
      sourceRank: edge.sourceRank,
      targetRank: edge.targetRank,
      sourceOrder: edge.sourceOrder,
      edgeOrder: edge.edgeOrder,
    })),
  });
}

export function buildWorkflowRoutingSignature(
  nodes: FlowGraphNode[],
  edges: ClassifiedWorkflowEdge[] = classifyWorkflowGraph(nodes).edges,
): string {
  return JSON.stringify({
    nodes: nodes.map((node) => ({
      id: node.id,
      x: normalizeCoordinate(node.position?.x),
      y: normalizeCoordinate(node.position?.y),
      width: typeof node.width === 'number' && node.width > 0 ? node.width : 300,
      height: typeof node.height === 'number' && node.height > 0 ? node.height : 104,
    })),
    edges: edges.map((edge) => ({
      id: edge.id,
      layoutKind: edge.layoutKind,
      routingKind: edge.routingKind,
      sourceRank: edge.sourceRank,
      targetRank: edge.targetRank,
    })),
  });
}

function lateralGeometry(
  edge: ClassifiedWorkflowEdge,
  nodesById: Map<string, FlowGraphNode>,
  nodes: FlowGraphNode[],
  direction: EdgeDirection,
): { geometry?: RoutedEdgeGeometry; sourceHandle: string; targetHandle: string } {
  const sourceNode = nodesById.get(edge.source);
  const targetNode = nodesById.get(edge.target);
  if (!sourceNode || !targetNode) {
    return { sourceHandle: 'main-source', targetHandle: 'main-target' };
  }
  const source = getNodeBounds(sourceNode);
  const target = getNodeBounds(targetNode);
  const excludedNodeIds = new Set([edge.source, edge.target]);
  const isSafe = (points: Point[]): boolean => (
    !routeIntersectsNodes(points, nodes, excludedNodeIds, ROUTE_NODE_CLEARANCE)
    && !routeIntersectsNodes(points, [sourceNode, targetNode], new Set(), 0)
  );
  const obstacleDetour = (
    start: Point,
    startEscape: Point,
    endEscape: Point,
    end: Point,
  ): RoutedEdgeGeometry | undefined => {
    const middle = findOrthogonalRoute(
      startEscape,
      endEscape,
      nodes,
      new Set(),
      ROUTE_NODE_CLEARANCE,
      96,
    );
    const points = middle
      ? simplifyOrthogonalPoints([start, ...middle, end])
      : undefined;
    if (!points || !isSafe(points)) {
      return undefined;
    }
    const longest = points.slice(1).map((point, index) => ({
      start: points[index]!,
      end: point,
      length: Math.abs(point.x - points[index]!.x) + Math.abs(point.y - points[index]!.y),
    })).sort((left, right) => right.length - left.length)[0];
    return {
      points,
      labelPosition: longest
        ? longest.start.y === longest.end.y
          ? { x: (longest.start.x + longest.end.x) / 2, y: longest.start.y - 14 }
          : { x: longest.start.x + 14, y: (longest.start.y + longest.end.y) / 2 }
        : undefined,
    };
  };

  if (direction === 'LR') {
    const targetIsBelow = target.y + target.height / 2 >= source.y + source.height / 2;
    const sourcePoint: Point = {
      x: source.x + source.width * 0.62,
      y: targetIsBelow ? source.y + source.height : source.y,
    };
    const targetPoint: Point = {
      x: target.x + target.width * 0.38,
      y: targetIsBelow ? target.y : target.y + target.height,
    };
    const midY = (sourcePoint.y + targetPoint.y) / 2;
    const direct = simplifyOrthogonalPoints([
      sourcePoint,
      { x: sourcePoint.x, y: midY },
      { x: targetPoint.x, y: midY },
      targetPoint,
    ]);
    const handleIds = targetIsBelow
      ? { sourceHandle: 'rework-source', targetHandle: 'loop-target' }
      : { sourceHandle: 'loop-source', targetHandle: 'rework-target' };
    if (isSafe(direct)) {
      return {
        geometry: {
          points: direct,
          labelPosition: { x: (sourcePoint.x + targetPoint.x) / 2, y: midY - 14 },
        },
        ...handleIds,
      };
    }
    for (let lane = 0; lane < 8; lane += 1) {
      for (const side of ['left', 'right'] as const) {
        const corridorX = side === 'left'
          ? Math.min(source.x, target.x) - 64 - lane * 36
          : Math.max(source.x + source.width, target.x + target.width) + 64 + lane * 36;
        const sourceEscapeY = sourcePoint.y + (targetIsBelow ? 24 : -24);
        const targetEscapeY = targetPoint.y + (targetIsBelow ? -24 : 24);
        const points = simplifyOrthogonalPoints([
          sourcePoint,
          { x: sourcePoint.x, y: sourceEscapeY },
          { x: corridorX, y: sourceEscapeY },
          { x: corridorX, y: targetEscapeY },
          { x: targetPoint.x, y: targetEscapeY },
          targetPoint,
        ]);
        if (isSafe(points)) {
          return {
            geometry: {
              points,
              labelPosition: { x: corridorX, y: (sourceEscapeY + targetEscapeY) / 2 },
            },
            ...handleIds,
          };
        }
      }
    }
    const sourceEscape: Point = {
      x: sourcePoint.x,
      y: sourcePoint.y + (targetIsBelow ? ROUTE_NODE_CLEARANCE : -ROUTE_NODE_CLEARANCE),
    };
    const targetEscape: Point = {
      x: targetPoint.x,
      y: targetPoint.y + (targetIsBelow ? -ROUTE_NODE_CLEARANCE : ROUTE_NODE_CLEARANCE),
    };
    return {
      geometry: obstacleDetour(sourcePoint, sourceEscape, targetEscape, targetPoint),
      ...handleIds,
    };
  }

  const targetIsRight = target.x + target.width / 2 >= source.x + source.width / 2;
  const sourcePoint: Point = {
    x: targetIsRight ? source.x + source.width : source.x,
    y: source.y + source.height * 0.62,
  };
  const targetPoint: Point = {
    x: targetIsRight ? target.x : target.x + target.width,
    y: target.y + target.height * 0.38,
  };
  const midX = (sourcePoint.x + targetPoint.x) / 2;
  const points = simplifyOrthogonalPoints([
    sourcePoint,
    { x: midX, y: sourcePoint.y },
    { x: midX, y: targetPoint.y },
    targetPoint,
  ]);
  const handleIds = {
    sourceHandle: targetIsRight ? 'loop-source' : 'rework-source',
    targetHandle: targetIsRight ? 'rework-target' : 'loop-target',
  };
  if (isSafe(points)) {
    return {
      geometry: {
        points,
        labelPosition: { x: midX, y: Math.min(sourcePoint.y, targetPoint.y) - 14 },
      },
      ...handleIds,
    };
  }
  for (let lane = 0; lane < 8; lane += 1) {
    for (const side of ['top', 'bottom'] as const) {
      const corridorY = side === 'top'
        ? Math.min(source.y, target.y) - 64 - lane * 36
        : Math.max(source.y + source.height, target.y + target.height) + 64 + lane * 36;
      const sourceEscapeX = sourcePoint.x + (targetIsRight ? 24 : -24);
      const targetEscapeX = targetPoint.x + (targetIsRight ? -24 : 24);
      const detour = simplifyOrthogonalPoints([
        sourcePoint,
        { x: sourceEscapeX, y: sourcePoint.y },
        { x: sourceEscapeX, y: corridorY },
        { x: targetEscapeX, y: corridorY },
        { x: targetEscapeX, y: targetPoint.y },
        targetPoint,
      ]);
      if (isSafe(detour)) {
        return {
          geometry: {
            points: detour,
            labelPosition: { x: (sourceEscapeX + targetEscapeX) / 2, y: corridorY - 14 },
          },
          ...handleIds,
        };
      }
    }
  }
  const sourceEscape: Point = {
    x: sourcePoint.x + (targetIsRight ? ROUTE_NODE_CLEARANCE : -ROUTE_NODE_CLEARANCE),
    y: sourcePoint.y,
  };
  const targetEscape: Point = {
    x: targetPoint.x + (targetIsRight ? -ROUTE_NODE_CLEARANCE : ROUTE_NODE_CLEARANCE),
    y: targetPoint.y,
  };
  return {
    geometry: obstacleDetour(sourcePoint, sourceEscape, targetEscape, targetPoint),
    ...handleIds,
  };
}

function parallelOffset(index: number, count: number): number {
  return (index - (count - 1) / 2) * PARALLEL_ROUTE_GAP;
}

function forwardParallelOffset(index: number, count: number): number {
  return count === 2 ? index * TWO_ROUTE_BRANCH_GAP : parallelOffset(index, count);
}

function parallelRouteKey(source: string, target: string): string {
  return JSON.stringify([source, target]);
}

function parallelLaneOffsets(parallelRoute: ParallelRoute): number[] {
  const initial = parallelOffset(parallelRoute.index, parallelRoute.count);
  const direction = initial === 0
    ? (parallelRoute.index % 2 === 0 ? -1 : 1)
    : Math.sign(initial);
  return Array.from({ length: 16 }, (_, attempt) => (
    initial + direction * attempt * PARALLEL_ROUTE_GAP
  ));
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

function hasLongFallbackOverlap(points: Point[], reservations: Point[][]): boolean {
  return reservations.some((reserved) => points.slice(1).some((end, index) => (
    reserved.slice(1).some((reservedEnd, reservedIndex) => (
      collinearOverlapLength(
        points[index]!,
        end,
        reserved[reservedIndex]!,
        reservedEnd,
      ) > PORT_ESCAPE
    ))
  )));
}

function selfLoopGeometry(
  edge: ClassifiedWorkflowEdge,
  nodesById: Map<string, FlowGraphNode>,
  direction: EdgeDirection,
  parallelRoute: ParallelRoute,
): { geometry?: RoutedEdgeGeometry; sourceHandle: string; targetHandle: string } {
  const node = nodesById.get(edge.source);
  if (!node) {
    return { sourceHandle: 'loop-source', targetHandle: 'loop-target' };
  }
  const bounds = getNodeBounds(node);
  const nodes = [...nodesById.values()];
  const graphBounds = calculateGraphBounds(nodes);
  const isSafe = (points: Point[]): boolean => (
    !routeIntersectsNodes(points, nodes, new Set([edge.source]), ROUTE_NODE_CLEARANCE)
    && !routeIntersectsNodes(points, nodes, new Set(), 0)
  );
  const visibilityLoop = (
    source: Point,
    sourceEscape: Point,
    sourceOuter: Point,
    targetOuter: Point,
    targetEscape: Point,
    target: Point,
    labelPosition: Point,
  ): RoutedEdgeGeometry | undefined => {
    const padding = 96 + parallelRoute.index * PARALLEL_ROUTE_GAP;
    const sourceConnector = findOrthogonalRoute(
      sourceEscape,
      sourceOuter,
      nodes,
      new Set(),
      ROUTE_NODE_CLEARANCE,
      padding,
    );
    const targetConnector = findOrthogonalRoute(
      targetOuter,
      targetEscape,
      nodes,
      new Set(),
      ROUTE_NODE_CLEARANCE,
      padding,
    );
    if (!sourceConnector || !targetConnector) {
      return undefined;
    }
    const points = simplifyOrthogonalPoints([
      source,
      ...sourceConnector,
      targetOuter,
      ...targetConnector.slice(1),
      target,
    ]);
    return isSafe(points) ? { points, labelPosition } : undefined;
  };

  if (direction === 'LR') {
    const source: Point = { x: bounds.x + bounds.width * 0.62, y: bounds.y };
    const target: Point = { x: bounds.x + bounds.width * 0.38, y: bounds.y };
    const initialOutset = 64 + parallelRoute.index * PARALLEL_ROUTE_GAP;
    const maxOutset = Math.max(initialOutset, bounds.y - graphBounds.minY + ROUTE_NODE_CLEARANCE);
    const attempts = Math.ceil((maxOutset - initialOutset) / PARALLEL_ROUTE_GAP) + 1;
    const leftEscapeX = graphBounds.minX - PORT_ESCAPE;
    const rightEscapeX = graphBounds.maxX + PORT_ESCAPE;
    for (let attempt = 0; attempt < attempts; attempt += 1) {
      const outerY = bounds.y - initialOutset - attempt * PARALLEL_ROUTE_GAP;
      const direct = simplifyOrthogonalPoints([
        source,
        { x: source.x, y: outerY },
        { x: target.x, y: outerY },
        target,
      ]);
      if (isSafe(direct)) {
        return {
          geometry: {
            points: direct,
            labelPosition: { x: (source.x + target.x) / 2, y: outerY - 14 },
          },
          sourceHandle: 'loop-source',
          targetHandle: 'loop-target',
        };
      }
      for (const [sourceEscapeX, targetEscapeX] of [
        [leftEscapeX, rightEscapeX],
        [rightEscapeX, leftEscapeX],
      ] as const) {
        const detour = simplifyOrthogonalPoints([
          source,
          { x: sourceEscapeX, y: source.y },
          { x: sourceEscapeX, y: outerY },
          { x: targetEscapeX, y: outerY },
          { x: targetEscapeX, y: target.y },
          target,
        ]);
        if (isSafe(detour)) {
          return {
            geometry: {
              points: detour,
              labelPosition: { x: (sourceEscapeX + targetEscapeX) / 2, y: outerY - 14 },
            },
            sourceHandle: 'loop-source',
            targetHandle: 'loop-target',
          };
        }
      }
    }
    const outerY = graphBounds.minY
      - ROUTE_NODE_CLEARANCE
      - 96
      - parallelRoute.index * PARALLEL_ROUTE_GAP;
    const sourceEscape = { x: source.x, y: source.y - ROUTE_NODE_CLEARANCE };
    const targetEscape = { x: target.x, y: target.y - ROUTE_NODE_CLEARANCE };
    return {
      geometry: visibilityLoop(
        source,
        sourceEscape,
        { x: sourceEscape.x, y: outerY },
        { x: targetEscape.x, y: outerY },
        targetEscape,
        target,
        { x: (source.x + target.x) / 2, y: outerY - 14 },
      ),
      sourceHandle: 'loop-source',
      targetHandle: 'loop-target',
    };
  }

  const source: Point = { x: bounds.x + bounds.width, y: bounds.y + bounds.height * 0.62 };
  const target: Point = { x: bounds.x + bounds.width, y: bounds.y + bounds.height * 0.38 };
  const initialOutset = 64 + parallelRoute.index * PARALLEL_ROUTE_GAP;
  const maxOutset = Math.max(
    initialOutset,
    graphBounds.maxX - (bounds.x + bounds.width) + ROUTE_NODE_CLEARANCE,
  );
  const attempts = Math.ceil((maxOutset - initialOutset) / PARALLEL_ROUTE_GAP) + 1;
  const topEscapeY = graphBounds.minY - PORT_ESCAPE;
  const bottomEscapeY = graphBounds.maxY + PORT_ESCAPE;
  for (let attempt = 0; attempt < attempts; attempt += 1) {
    const outerX = bounds.x + bounds.width + initialOutset + attempt * PARALLEL_ROUTE_GAP;
    const direct = simplifyOrthogonalPoints([
      source,
      { x: outerX, y: source.y },
      { x: outerX, y: target.y },
      target,
    ]);
    if (isSafe(direct)) {
      return {
        geometry: {
          points: direct,
          labelPosition: { x: outerX + 14, y: (source.y + target.y) / 2 },
        },
        sourceHandle: 'loop-source',
        targetHandle: 'loop-target',
      };
    }
    for (const [sourceEscapeY, targetEscapeY] of [
      [topEscapeY, bottomEscapeY],
      [bottomEscapeY, topEscapeY],
    ] as const) {
      const detour = simplifyOrthogonalPoints([
        source,
        { x: source.x, y: sourceEscapeY },
        { x: outerX, y: sourceEscapeY },
        { x: outerX, y: targetEscapeY },
        { x: target.x, y: targetEscapeY },
        target,
      ]);
      if (isSafe(detour)) {
        return {
          geometry: {
            points: detour,
            labelPosition: { x: outerX + 14, y: (sourceEscapeY + targetEscapeY) / 2 },
          },
          sourceHandle: 'loop-source',
          targetHandle: 'loop-target',
        };
      }
    }
  }
  const outerX = graphBounds.maxX
    + ROUTE_NODE_CLEARANCE
    + 96
    + parallelRoute.index * PARALLEL_ROUTE_GAP;
  const sourceEscape = { x: source.x + ROUTE_NODE_CLEARANCE, y: source.y };
  const targetEscape = { x: target.x + ROUTE_NODE_CLEARANCE, y: target.y };
  return {
    geometry: visibilityLoop(
      source,
      sourceEscape,
      { x: outerX, y: sourceEscape.y },
      { x: outerX, y: targetEscape.y },
      targetEscape,
      target,
      { x: outerX + 14, y: (source.y + target.y) / 2 },
    ),
    sourceHandle: 'loop-source',
    targetHandle: 'loop-target',
  };
}

function forwardGeometry(
  edge: ClassifiedWorkflowEdge,
  nodesById: Map<string, FlowGraphNode>,
  direction: EdgeDirection,
  parallelRoute: ParallelRoute,
  reservedParallelLanes: Set<number> | undefined,
  fallbackRouteReservations: Point[][],
  endpointFanout: ForwardEndpointFanout,
): RoutedEdgeGeometry | undefined {
  const sourceNode = nodesById.get(edge.source);
  const targetNode = nodesById.get(edge.target);
  if (!sourceNode || !targetNode) {
    return undefined;
  }
  const source = getNodeBounds(sourceNode);
  const target = getNodeBounds(targetNode);
  const excludedNodeIds = new Set([edge.source, edge.target]);
  const nodes = [...nodesById.values()];
  const isSafe = (points: Point[]): boolean => (
    !routeIntersectsNodes(points, nodes, excludedNodeIds, ROUTE_NODE_CLEARANCE)
    && !routeIntersectsNodes(points, [sourceNode, targetNode], new Set(), 0)
  );
  const endpointEscape = (index: number, count: number): number => (
    count > 1
      ? ROUTE_NODE_CLEARANCE
        + (index + 1) / (count + 1)
          * (PORT_ESCAPE - ROUTE_NODE_CLEARANCE)
      : ROUTE_NODE_CLEARANCE
  );
  const sourceEscapeDistance = endpointFanout.sourceDiverges
    ? PORT_ESCAPE
    : endpointEscape(parallelRoute.index, parallelRoute.count);
  const targetEscapeDistance = endpointFanout.targetConverges
    ? PORT_ESCAPE
    : endpointEscape(parallelRoute.index, parallelRoute.count);
  const detour = (start: Point, end: Point): RoutedEdgeGeometry | undefined => {
    const sourceEscape = direction === 'LR'
      ? { x: start.x + sourceEscapeDistance, y: start.y }
      : { x: start.x, y: start.y + sourceEscapeDistance };
    const targetEscape = direction === 'LR'
      ? { x: end.x - targetEscapeDistance, y: end.y }
      : { x: end.x, y: end.y - targetEscapeDistance };
    const padding = 96 + parallelRoute.index * PARALLEL_ROUTE_GAP;
    const accept = (points: Point[] | undefined): RoutedEdgeGeometry | undefined => {
      if (!points || !isSafe(points) || hasLongFallbackOverlap(points, fallbackRouteReservations)) {
        return undefined;
      }
      fallbackRouteReservations.push(points);
      const longest = points.slice(1).map((point, index) => ({
        start: points[index]!,
        end: point,
        length: Math.abs(point.x - points[index]!.x) + Math.abs(point.y - points[index]!.y),
      })).sort((left, right) => right.length - left.length)[0];
      return {
        points,
        labelPosition: longest
          ? longest.start.y === longest.end.y
            ? { x: (longest.start.x + longest.end.x) / 2, y: longest.start.y - 14 }
            : { x: longest.start.x + 14, y: (longest.start.y + longest.end.y) / 2 }
          : undefined,
      };
    };
    const middle = findOrthogonalRoute(
      sourceEscape,
      targetEscape,
      nodes,
      new Set(),
      ROUTE_NODE_CLEARANCE,
      padding,
    );
    const directVisibility = accept(middle
      ? simplifyOrthogonalPoints([start, ...middle, end])
      : undefined);
    if (directVisibility) {
      return directVisibility;
    }

    const graphBounds = calculateGraphBounds(nodes);
    const graphCenterY = (graphBounds.minY + graphBounds.maxY) / 2;
    const spatialLeadingSide = direction === 'LR'
      ? (source.y + source.height / 2 + target.y + target.height / 2) / 2 <= graphCenterY
      : (source.x + source.width / 2 + target.x + target.width / 2) / 2 <= graphBounds.centerX;
    const preferredLeadingSide = parallelRoute.count > 1
      ? parallelRoute.index % 2 === 0
      : spatialLeadingSide;
    for (let attempt = 0; attempt < 64; attempt += 1) {
      const globalLane = fallbackRouteReservations.length + attempt;
      const useLeadingSide = attempt % 2 === 0 ? preferredLeadingSide : !preferredLeadingSide;
      const connectorOffset = ROUTE_NODE_CLEARANCE * (globalLane + 1) / (globalLane + 2);
      let candidate: Point[];
      if (direction === 'LR') {
        const portalY = useLeadingSide
          ? graphBounds.minY - ROUTE_NODE_CLEARANCE - 96 - globalLane * PARALLEL_ROUTE_GAP
          : graphBounds.maxY + ROUTE_NODE_CLEARANCE + 96 + globalLane * PARALLEL_ROUTE_GAP;
        const sourceLaneX = sourceEscape.x + connectorOffset;
        const targetLaneX = targetEscape.x - connectorOffset;
        candidate = simplifyOrthogonalPoints([
          start,
          sourceEscape,
          { x: sourceLaneX, y: sourceEscape.y },
          { x: sourceLaneX, y: portalY },
          { x: targetLaneX, y: portalY },
          { x: targetLaneX, y: targetEscape.y },
          targetEscape,
          end,
        ]);
      } else {
        const portalX = useLeadingSide
          ? graphBounds.minX - ROUTE_NODE_CLEARANCE - 96 - globalLane * PARALLEL_ROUTE_GAP
          : graphBounds.maxX + ROUTE_NODE_CLEARANCE + 96 + globalLane * PARALLEL_ROUTE_GAP;
        const sourceLaneY = sourceEscape.y + connectorOffset;
        const targetLaneY = targetEscape.y - connectorOffset;
        candidate = simplifyOrthogonalPoints([
          start,
          sourceEscape,
          { x: sourceEscape.x, y: sourceLaneY },
          { x: portalX, y: sourceLaneY },
          { x: portalX, y: targetLaneY },
          { x: targetEscape.x, y: targetLaneY },
          targetEscape,
          end,
        ]);
      }
      const routed = accept(candidate);
      if (routed) {
        return routed;
      }
    }

    // When endpoints sit beside one another in a TB layout (or above/below
    // one another in LR), both conventional side corridors can be occluded
    // by endpoint-sized neighbours. Keep the endpoint escape direction, then
    // join an outside corridor beyond the complete graph bounds. Varying both
    // outside coordinates gives parallel transitions distinct main segments.
    for (let attempt = 0; attempt < 64; attempt += 1) {
      const globalLane = fallbackRouteReservations.length + attempt;
      // Exhaust deterministic lanes on the shorter side before paying the
      // cost of crossing to the opposite outer area. A rejected lane often
      // means it is already reserved, not that the whole side is blocked.
      const useLeadingSide = attempt < 32 ? spatialLeadingSide : !spatialLeadingSide;
      const fanoutOffset = parallelLaneOffsets(parallelRoute)[attempt % 16]!;
      let candidate: Point[];
      if (direction === 'LR') {
        const sourceOuterX = graphBounds.maxX
          + ROUTE_NODE_CLEARANCE
          + (globalLane + 1) * PARALLEL_ROUTE_GAP;
        const targetOuterX = graphBounds.minX
          - ROUTE_NODE_CLEARANCE
          - (globalLane + 1) * PARALLEL_ROUTE_GAP;
        const portalY = useLeadingSide
          ? graphBounds.minY - ROUTE_NODE_CLEARANCE - 96 - globalLane * PARALLEL_ROUTE_GAP
          : graphBounds.maxY + ROUTE_NODE_CLEARANCE + 96 + globalLane * PARALLEL_ROUTE_GAP;
        candidate = simplifyOrthogonalPoints([
          start,
          sourceEscape,
          { x: sourceEscape.x, y: start.y + fanoutOffset },
          { x: sourceOuterX, y: start.y + fanoutOffset },
          { x: sourceOuterX, y: portalY },
          { x: targetOuterX, y: portalY },
          { x: targetOuterX, y: end.y + fanoutOffset },
          { x: targetEscape.x, y: end.y + fanoutOffset },
          targetEscape,
          end,
        ]);
      } else {
        const sourceOuterY = graphBounds.maxY
          + ROUTE_NODE_CLEARANCE
          + (globalLane + 1) * PARALLEL_ROUTE_GAP;
        const targetOuterY = graphBounds.minY
          - ROUTE_NODE_CLEARANCE
          - (globalLane + 1) * PARALLEL_ROUTE_GAP;
        const portalX = useLeadingSide
          ? graphBounds.minX - ROUTE_NODE_CLEARANCE - 96 - globalLane * PARALLEL_ROUTE_GAP
          : graphBounds.maxX + ROUTE_NODE_CLEARANCE + 96 + globalLane * PARALLEL_ROUTE_GAP;
        candidate = simplifyOrthogonalPoints([
          start,
          sourceEscape,
          { x: start.x + fanoutOffset, y: sourceEscape.y },
          { x: start.x + fanoutOffset, y: sourceOuterY },
          { x: portalX, y: sourceOuterY },
          { x: portalX, y: targetOuterY },
          { x: end.x + fanoutOffset, y: targetOuterY },
          { x: end.x + fanoutOffset, y: targetEscape.y },
          targetEscape,
          end,
        ]);
      }
      const routed = accept(candidate);
      if (routed) {
        return routed;
      }
    }
    return undefined;
  };

  if (direction === 'LR') {
    const sourcePoint = { x: source.x + source.width, y: source.y + source.height / 2 };
    const targetPoint = { x: target.x, y: target.y + target.height / 2 };
    if (targetPoint.x <= sourcePoint.x) {
      return detour(sourcePoint, targetPoint);
    }
    if (endpointFanout.sourceCount > 1 || endpointFanout.targetCount > 1) {
      const sourceEscapeX = sourcePoint.x + sourceEscapeDistance;
      const targetEscapeX = targetPoint.x - targetEscapeDistance;
      const baseLaneY = parallelRoute.count > 1
        ? sourcePoint.y + forwardParallelOffset(parallelRoute.index, parallelRoute.count)
        : endpointFanout.sourceCount > 1 && endpointFanout.targetCount === 1
          ? targetPoint.y
          : sourcePoint.y;
      for (let attempt = 0; attempt < 16; attempt += 1) {
        const laneY = baseLaneY + (attempt === 0
          ? 0
          : (attempt % 2 === 1 ? 1 : -1) * Math.ceil(attempt / 2) * PARALLEL_ROUTE_GAP);
        const points = simplifyOrthogonalPoints([
          sourcePoint,
          { x: sourceEscapeX, y: sourcePoint.y },
          { x: sourceEscapeX, y: laneY },
          { x: targetEscapeX, y: laneY },
          { x: targetEscapeX, y: targetPoint.y },
          targetPoint,
        ]);
        if (isSafe(points) && !hasLongFallbackOverlap(points, fallbackRouteReservations)) {
          fallbackRouteReservations.push(points);
          return {
            points,
            labelPosition: { x: (sourceEscapeX + targetEscapeX) / 2, y: laneY - 14 },
          };
        }
      }
      return detour(sourcePoint, targetPoint);
    }
    const middleX = (sourcePoint.x + targetPoint.x) / 2;
    if (parallelRoute.count > 1) {
      const portEscape = Math.min(PORT_ESCAPE, (targetPoint.x - sourcePoint.x) / 3);
      const sourceEscapeX = sourcePoint.x + portEscape;
      const targetEscapeX = targetPoint.x - portEscape;
      for (const offset of parallelLaneOffsets(parallelRoute)) {
        const laneY = sourcePoint.y + offset;
        if (reservedParallelLanes?.has(laneY)) {
          continue;
        }
        const points = simplifyOrthogonalPoints([
          sourcePoint,
          { x: sourceEscapeX, y: sourcePoint.y },
          { x: sourceEscapeX, y: laneY },
          { x: targetEscapeX, y: laneY },
          { x: targetEscapeX, y: targetPoint.y },
          targetPoint,
        ]);
        if (isSafe(points) && !hasLongFallbackOverlap(points, fallbackRouteReservations)) {
          reservedParallelLanes?.add(laneY);
          fallbackRouteReservations.push(points);
          return {
            points,
            labelPosition: { x: (sourceEscapeX + targetEscapeX) / 2, y: laneY - 14 },
          };
        }
      }
      return detour(sourcePoint, targetPoint);
    }
    const offset = parallelRoute.count > 1 ? parallelOffset(parallelRoute.index, parallelRoute.count) : 0;
    const laneY = sourcePoint.y + offset;
    const points = simplifyOrthogonalPoints(offset === 0
      ? [
        sourcePoint,
        { x: middleX, y: sourcePoint.y },
        { x: middleX, y: targetPoint.y },
        targetPoint,
      ]
      : [
        sourcePoint,
        { x: middleX, y: sourcePoint.y },
        { x: middleX, y: laneY },
        { x: targetPoint.x, y: laneY },
        targetPoint,
      ]);
    if (!isSafe(points)) {
      return detour(sourcePoint, targetPoint);
    }
    return {
      points,
      labelPosition: points.length === 2
        ? { x: middleX, y: sourcePoint.y - 14 }
        : { x: middleX + 14, y: (sourcePoint.y + targetPoint.y) / 2 },
    };
  }

  const sourcePoint = { x: source.x + source.width / 2, y: source.y + source.height };
  const targetPoint = { x: target.x + target.width / 2, y: target.y };
  if (targetPoint.y <= sourcePoint.y) {
    return detour(sourcePoint, targetPoint);
  }
  if (endpointFanout.sourceCount > 1 || endpointFanout.targetCount > 1) {
    const sourceEscapeY = sourcePoint.y + sourceEscapeDistance;
    const targetEscapeY = targetPoint.y - targetEscapeDistance;
    const baseLaneX = parallelRoute.count > 1
      ? sourcePoint.x + forwardParallelOffset(parallelRoute.index, parallelRoute.count)
      : endpointFanout.sourceCount > 1 && endpointFanout.targetCount === 1
        ? targetPoint.x
        : sourcePoint.x;
    for (let attempt = 0; attempt < 16; attempt += 1) {
      const laneX = baseLaneX + (attempt === 0
        ? 0
        : (attempt % 2 === 1 ? 1 : -1) * Math.ceil(attempt / 2) * PARALLEL_ROUTE_GAP);
      const points = simplifyOrthogonalPoints([
        sourcePoint,
        { x: sourcePoint.x, y: sourceEscapeY },
        { x: laneX, y: sourceEscapeY },
        { x: laneX, y: targetEscapeY },
        { x: targetPoint.x, y: targetEscapeY },
        targetPoint,
      ]);
      if (isSafe(points) && !hasLongFallbackOverlap(points, fallbackRouteReservations)) {
        fallbackRouteReservations.push(points);
        return {
          points,
          labelPosition: { x: laneX + 14, y: (sourceEscapeY + targetEscapeY) / 2 },
        };
      }
    }
    return detour(sourcePoint, targetPoint);
  }
  const middleY = (sourcePoint.y + targetPoint.y) / 2;
  if (parallelRoute.count > 1) {
    const portEscape = Math.min(PORT_ESCAPE, (targetPoint.y - sourcePoint.y) / 3);
    const sourceEscapeY = sourcePoint.y + portEscape;
    const targetEscapeY = targetPoint.y - portEscape;
    for (const offset of parallelLaneOffsets(parallelRoute)) {
      const laneX = sourcePoint.x + offset;
      if (reservedParallelLanes?.has(laneX)) {
        continue;
      }
      const points = simplifyOrthogonalPoints([
        sourcePoint,
        { x: sourcePoint.x, y: sourceEscapeY },
        { x: laneX, y: sourceEscapeY },
        { x: laneX, y: targetEscapeY },
        { x: targetPoint.x, y: targetEscapeY },
        targetPoint,
      ]);
      if (isSafe(points) && !hasLongFallbackOverlap(points, fallbackRouteReservations)) {
        reservedParallelLanes?.add(laneX);
        fallbackRouteReservations.push(points);
        return {
          points,
          labelPosition: { x: laneX + 14, y: (sourceEscapeY + targetEscapeY) / 2 },
        };
      }
    }
    return detour(sourcePoint, targetPoint);
  }
  const offset = parallelRoute.count > 1 ? parallelOffset(parallelRoute.index, parallelRoute.count) : 0;
  const laneX = sourcePoint.x + offset;
  const points = simplifyOrthogonalPoints(offset === 0
    ? [
      sourcePoint,
      { x: sourcePoint.x, y: middleY },
      { x: targetPoint.x, y: middleY },
      targetPoint,
    ]
    : [
      sourcePoint,
      { x: sourcePoint.x, y: middleY },
      { x: laneX, y: middleY },
      { x: laneX, y: targetPoint.y },
      targetPoint,
    ]);
  if (!isSafe(points)) {
    return detour(sourcePoint, targetPoint);
  }
  return {
    points,
    labelPosition: points.length === 2
      ? { x: sourcePoint.x + 14, y: middleY }
      : { x: (sourcePoint.x + targetPoint.x) / 2, y: middleY - 14 },
  };
}

function feedbackHandles(side: FeedbackSide | undefined, direction: EdgeDirection): {
  sourceHandle: string;
  targetHandle: string;
} {
  if (direction === 'LR') {
    return side === 'top'
      ? { sourceHandle: 'loop-source', targetHandle: 'loop-target' }
      : { sourceHandle: 'rework-source', targetHandle: 'rework-target' };
  }
  return side === 'right'
    ? { sourceHandle: 'loop-source', targetHandle: 'loop-target' }
    : { sourceHandle: 'rework-source', targetHandle: 'rework-target' };
}

function routeHandles(
  edge: ClassifiedWorkflowEdge,
  geometry: RoutedEdgeGeometry | undefined,
  nodesById: Map<string, FlowGraphNode>,
  direction: EdgeDirection,
  parallelRoute: ParallelRoute,
  reservedParallelLanes: Set<number> | undefined,
  fallbackRouteReservations: Point[][],
  endpointFanout: ForwardEndpointFanout,
): { geometry?: RoutedEdgeGeometry; sourceHandle: string; targetHandle: string } {
  if (edge.source === edge.target) {
    return selfLoopGeometry(edge, nodesById, direction, parallelRoute);
  }
  if (edge.routingKind === 'feedback-local' || edge.routingKind === 'feedback-global') {
    return { geometry, ...feedbackHandles(geometry?.side, direction) };
  }
  if (edge.routingKind === 'lateral') {
    return lateralGeometry(edge, nodesById, [...nodesById.values()], direction);
  }
  if (edge.routingKind === 'forward') {
    return {
      geometry: forwardGeometry(
        edge,
        nodesById,
        direction,
        parallelRoute,
        reservedParallelLanes,
        fallbackRouteReservations,
        endpointFanout,
      ),
      sourceHandle: 'main-source',
      targetHandle: 'main-target',
    };
  }
  return { sourceHandle: 'main-source', targetHandle: 'main-target' };
}

function parallelRoutes(edges: ClassifiedWorkflowEdge[]): Map<string, ParallelRoute> {
  const groups = new Map<string, FlowGraphEdge[]>();
  edges.forEach((edge) => {
    const key = parallelRouteKey(edge.source, edge.target);
    const group = groups.get(key) ?? [];
    group.push(edge);
    groups.set(key, group);
  });
  const routes = new Map<string, ParallelRoute>();
  groups.forEach((group) => {
    group.forEach((edge, index) => {
      routes.set(edge.id, { index, count: group.length });
    });
  });
  return routes;
}

function forwardEndpointFanouts(
  edges: ClassifiedWorkflowEdge[],
): Map<string, ForwardEndpointFanout> {
  const forward = edges.filter((edge) => edge.routingKind === 'forward' && edge.source !== edge.target);
  const bySource = new Map<string, ClassifiedWorkflowEdge[]>();
  const byTarget = new Map<string, ClassifiedWorkflowEdge[]>();
  forward.forEach((edge) => {
    bySource.set(edge.source, [...(bySource.get(edge.source) ?? []), edge]);
    byTarget.set(edge.target, [...(byTarget.get(edge.target) ?? []), edge]);
  });
  const result = new Map<string, ForwardEndpointFanout>();
  forward.forEach((edge) => {
    const sourceEdges = bySource.get(edge.source) ?? [edge];
    const targetEdges = byTarget.get(edge.target) ?? [edge];
    result.set(edge.id, {
      sourceIndex: sourceEdges.findIndex((candidate) => candidate.id === edge.id),
      sourceCount: sourceEdges.length,
      sourceDiverges: new Set(sourceEdges.map((candidate) => candidate.target)).size > 1,
      targetIndex: targetEdges.findIndex((candidate) => candidate.id === edge.id),
      targetCount: targetEdges.length,
      targetConverges: new Set(targetEdges.map((candidate) => candidate.source)).size > 1,
    });
  });
  return result;
}

export function routeWorkflowGraph(
  nodes: FlowGraphNode[],
  options: { config?: Partial<RoutingConfig>; semanticEdges?: SemanticEdge[] } = {},
): RoutedWorkflowGraph {
  const config = normalizeRoutingConfig(options.config);
  const graph = classifyWorkflowGraph(
    nodes,
    options.semanticEdges,
    config.localFeedbackRankThreshold,
  );
  const direction = directionOf(nodes);
  const routedNodes = nodes.map((node) => ({
    ...node,
    position: {
      x: normalizeCoordinate(node.position?.x),
      y: normalizeCoordinate(node.position?.y),
    },
    data: {
      ...((node.data ?? {}) as FlowNodeData),
      workflowRank: graph.ranks.get(node.id) ?? 0,
    },
  }));
  const nodesById = new Map(routedNodes.map((node) => [node.id, node]));
  const parallelRoutesByEdgeId = parallelRoutes(graph.edges);
  const endpointFanoutsByEdgeId = forwardEndpointFanouts(graph.edges);
  const reservedParallelLanesByRoute = new Map<string, Set<number>>();
  const fallbackRouteReservations: Point[][] = [];
  const precomputedHandles = new Map<string, ReturnType<typeof routeHandles>>();
  graph.edges.forEach((edge) => {
    if (edge.routingKind === 'feedback-local' || edge.routingKind === 'feedback-global') {
      return;
    }
    const parallelRoute = parallelRoutesByEdgeId.get(edge.id) ?? { index: 0, count: 1 };
    const routeKey = parallelRouteKey(edge.source, edge.target);
    const reservedParallelLanes = parallelRoute.count > 1
      ? (reservedParallelLanesByRoute.get(routeKey) ?? new Set<number>())
      : undefined;
    if (reservedParallelLanes) {
      reservedParallelLanesByRoute.set(routeKey, reservedParallelLanes);
    }
    precomputedHandles.set(edge.id, routeHandles(
      edge,
      undefined,
      nodesById,
      direction,
      parallelRoute,
      reservedParallelLanes,
      fallbackRouteReservations,
      endpointFanoutsByEdgeId.get(edge.id) ?? {
        sourceIndex: 0,
        sourceCount: 1,
        sourceDiverges: false,
        targetIndex: 0,
        targetCount: 1,
        targetConverges: false,
      },
    ));
  });
  const protectedForwardRoutes = graph.edges
    .filter((edge) => edge.routingKind === 'forward')
    .map((edge) => precomputedHandles.get(edge.id)?.geometry?.points)
    .filter((points): points is Point[] => Boolean(points));
  const feedbackGeometry = routeFeedbackEdges(
    routedNodes,
    graph.edges,
    config,
    direction,
    protectedForwardRoutes,
  );
  let feedbackIndex = 0;
  const edges: FlowGraphEdge[] = graph.edges.map((edge) => {
    const routedGeometry = feedbackGeometry.get(edge.id);
    const parallelRoute = parallelRoutesByEdgeId.get(edge.id) ?? { index: 0, count: 1 };
    const routeKey = parallelRouteKey(edge.source, edge.target);
    const reservedParallelLanes = parallelRoute.count > 1
      ? (reservedParallelLanesByRoute.get(routeKey) ?? new Set<number>())
      : undefined;
    if (reservedParallelLanes) {
      reservedParallelLanesByRoute.set(routeKey, reservedParallelLanes);
    }
    const handles = precomputedHandles.get(edge.id) ?? routeHandles(
      edge,
      routedGeometry,
      nodesById,
      direction,
      parallelRoute,
      reservedParallelLanes,
      fallbackRouteReservations,
      endpointFanoutsByEdgeId.get(edge.id) ?? {
        sourceIndex: 0,
        sourceCount: 1,
        sourceDiverges: false,
        targetIndex: 0,
        targetCount: 1,
        targetConverges: false,
      },
    );
    const isFeedback = edge.routingKind === 'feedback-local' || edge.routingKind === 'feedback-global';
    const loopBackEdgeIndex = isFeedback ? feedbackIndex++ : undefined;
    return {
      id: edge.id,
      source: edge.source,
      target: edge.target,
      label: edge.label,
      sourceHandle: handles.sourceHandle,
      targetHandle: handles.targetHandle,
      type: 'flowEdge',
      markerEnd: EDGE_MARKERS[edge.visualRouteType],
      className: `edge-${edge.visualRouteType}`,
      data: {
        label: edge.label,
        semantic: edge.semantic,
        routeType: edge.visualRouteType,
        layoutKind: edge.layoutKind,
        routingKind: handles.geometry?.routingKind ?? edge.routingKind,
        classifiedRoutingKind: edge.routingKind,
        sourceRank: edge.sourceRank,
        targetRank: edge.targetRank,
        geometry: handles.geometry,
        feedbackSide: handles.geometry?.side,
        feedbackLane: handles.geometry?.lane,
        reworkLaneIndex: handles.geometry?.lane,
        loopBackEdgeIndex,
        parallelEdgeIndex: parallelRoute.index,
        parallelEdgeCount: parallelRoute.count,
        edgeDirection: direction,
        isBackward: edge.targetRank < edge.sourceRank,
      },
    };
  });
  const edgesWithLabels = positionRoutedEdgeLabels(edges, routedNodes);

  return {
    nodes: routedNodes,
    edges: edgesWithLabels,
    ranks: graph.ranks,
    layoutSignature: layoutSignatureFromGraph(routedNodes, graph),
    routingSignature: buildWorkflowRoutingSignature(routedNodes, graph.edges),
  };
}
