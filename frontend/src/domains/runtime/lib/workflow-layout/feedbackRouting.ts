import type { EdgeDirection, FlowGraphNode } from '../types';
import {
  corridorHasConflict,
  type CorridorReservation,
  type RouteInterval,
} from './allocateLanes';
import {
  calculateGraphBounds,
  findOrthogonalRoute,
  getNodeBounds,
  routeIntersectsNodes,
  simplifyOrthogonalPoints,
  type GraphBounds,
  type NodeBounds,
} from './geometry';
import type {
  ClassifiedWorkflowEdge,
  FeedbackSide,
  Point,
  RoutedEdgeGeometry,
} from './types';

export interface RoutingConfig {
  nodeClearance: number;
  edgeClearance: number;
  portClearance: number;
  localCorridorPadding: number;
  globalCorridorPadding: number;
  laneSpacing: number;
  localFeedbackRankThreshold: number;
  maxLocalLaneAttempts: number;
}

export const DEFAULT_ROUTING_CONFIG: RoutingConfig = {
  nodeClearance: 12,
  edgeClearance: 16,
  portClearance: 24,
  localCorridorPadding: 64,
  globalCorridorPadding: 96,
  laneSpacing: 36,
  localFeedbackRankThreshold: 2,
  maxLocalLaneAttempts: 8,
};

const MAX_ROUTING_DISTANCE = 1_000_000;

function finiteNonNegative(value: number | undefined, fallback: number): number {
  return typeof value === 'number' && Number.isFinite(value)
    ? Math.min(MAX_ROUTING_DISTANCE, Math.max(0, value))
    : fallback;
}

function finitePositive(value: number | undefined, fallback: number): number {
  return typeof value === 'number' && Number.isFinite(value) && value > 0
    ? Math.min(MAX_ROUTING_DISTANCE, value)
    : fallback;
}

export function normalizeRoutingConfig(overrides: Partial<RoutingConfig> = {}): RoutingConfig {
  const nodeClearance = Math.min(
    MAX_ROUTING_DISTANCE - 1,
    finiteNonNegative(overrides.nodeClearance, DEFAULT_ROUTING_CONFIG.nodeClearance),
  );
  return {
    nodeClearance,
    edgeClearance: finiteNonNegative(overrides.edgeClearance, DEFAULT_ROUTING_CONFIG.edgeClearance),
    portClearance: Math.max(
      nodeClearance + 1,
      finitePositive(overrides.portClearance, DEFAULT_ROUTING_CONFIG.portClearance),
    ),
    localCorridorPadding: finiteNonNegative(
      overrides.localCorridorPadding,
      DEFAULT_ROUTING_CONFIG.localCorridorPadding,
    ),
    globalCorridorPadding: finiteNonNegative(
      overrides.globalCorridorPadding,
      DEFAULT_ROUTING_CONFIG.globalCorridorPadding,
    ),
    laneSpacing: finitePositive(overrides.laneSpacing, DEFAULT_ROUTING_CONFIG.laneSpacing),
    localFeedbackRankThreshold: Math.floor(finiteNonNegative(
      overrides.localFeedbackRankThreshold,
      DEFAULT_ROUTING_CONFIG.localFeedbackRankThreshold,
    )),
    maxLocalLaneAttempts: Math.min(64, Math.max(1, Math.floor(finitePositive(
      overrides.maxLocalLaneAttempts,
      DEFAULT_ROUTING_CONFIG.maxLocalLaneAttempts,
    )))),
  };
}

function connectorEscapeDistance(config: RoutingConfig): number {
  return config.portClearance;
}

interface SideCandidate {
  side: VerticalFeedbackSide;
  lane: number;
  laneX: number;
  cost: number;
  sourceConnectorOrdinal: number;
  targetConnectorOrdinal: number;
}

type VerticalFeedbackSide = Extract<FeedbackSide, 'left' | 'right'>;

interface RouteContext {
  bounds: GraphBounds;
  config: RoutingConfig;
  nodes: FlowGraphNode[];
  source: NodeBounds;
  target: NodeBounds;
  interval: RouteInterval;
  reservations: CorridorReservation[];
  scope: 'local' | 'global';
  labelReservations: LabelReservation[];
  sideLoad: number;
  protectedRoutes: Point[][];
  endpointPortUses: Map<string, number>;
  segmentReservations: SegmentReservation[];
}

interface RoutedCandidate {
  geometry: RoutedEdgeGeometry;
  reservation: CorridorReservation;
  protectedCrossings: number;
  routePreference: number;
  cost: number;
}

interface LabelReservation {
  edgeId: string;
  x: number;
  y: number;
  width: number;
  height: number;
}

interface SegmentReservation {
  orientation: 'horizontal' | 'vertical';
  coordinate: number;
  min: number;
  max: number;
}

function endpointPortKey(
  nodeId: string,
  side: VerticalFeedbackSide,
  type: 'source' | 'target',
): string {
  return JSON.stringify([nodeId, side, type]);
}

function connectorOffsetForOrdinal(ordinal: number): number {
  if (ordinal === 0) {
    return 0;
  }
  return Math.ceil(ordinal / 2) * 8 * (ordinal % 2 === 1 ? -1 : 1);
}

function normalizedSegments(points: Point[]): SegmentReservation[] {
  return points.slice(1).flatMap((point, index): SegmentReservation[] => {
    const previous = points[index]!;
    if (point.x === previous.x && point.y !== previous.y) {
      return [{
        orientation: 'vertical',
        coordinate: point.x,
        min: Math.min(previous.y, point.y),
        max: Math.max(previous.y, point.y),
      }];
    }
    if (point.y === previous.y && point.x !== previous.x) {
      return [{
        orientation: 'horizontal',
        coordinate: point.y,
        min: Math.min(previous.x, point.x),
        max: Math.max(previous.x, point.x),
      }];
    }
    return [];
  });
}

function routeOverlapsReservedSegments(
  points: Point[],
  reservations: SegmentReservation[],
  allowedOverlap: number,
): boolean {
  return normalizedSegments(points).some((segment) => reservations.some((reserved) => (
    segment.orientation === reserved.orientation
    && segment.coordinate === reserved.coordinate
    && Math.max(0, Math.min(segment.max, reserved.max) - Math.max(segment.min, reserved.min))
      > allowedOverlap
  )));
}

function portPoint(bounds: NodeBounds, side: VerticalFeedbackSide, type: 'source' | 'target'): Point {
  return {
    x: side === 'left' ? bounds.x : bounds.x + bounds.width,
    y: bounds.y + bounds.height * (type === 'source' ? 0.62 : 0.38),
  };
}

function laneXFor(
  side: VerticalFeedbackSide,
  lane: number,
  context: RouteContext,
): number {
  const { bounds, config, source, target, scope } = context;
  if (scope === 'global') {
    return side === 'left'
      ? bounds.minX - config.globalCorridorPadding - lane * config.laneSpacing
      : bounds.maxX + config.globalCorridorPadding + lane * config.laneSpacing;
  }
  return side === 'left'
    ? Math.min(source.x, target.x) - config.localCorridorPadding - lane * config.laneSpacing
    : Math.max(source.x + source.width, target.x + target.width)
      + config.localCorridorPadding + lane * config.laneSpacing;
}

function sideCost(side: VerticalFeedbackSide, lane: number, laneX: number, context: RouteContext): number {
  const source = portPoint(context.source, side, 'source');
  const target = portPoint(context.target, side, 'target');
  const endpointCenter = (
    context.source.x + context.source.width / 2
    + context.target.x + context.target.width / 2
  ) / 2;
  const branchPenalty = side === 'left'
    ? Math.max(0, endpointCenter - context.bounds.centerX) * 4
    : Math.max(0, context.bounds.centerX - endpointCenter) * 4;
  return Math.abs(source.x - laneX)
    + Math.abs(target.x - laneX)
    + lane * 250
    + branchPenalty
    + context.sideLoad * 32;
}

function labelBounds(edge: ClassifiedWorkflowEdge, position: Point): LabelReservation {
  return {
    edgeId: edge.id,
    x: position.x - Math.max(56, edge.label.length * 7 + 16) / 2,
    y: position.y - 12,
    width: Math.max(56, edge.label.length * 7 + 16),
    height: 24,
  };
}

function rectanglesOverlap(
  left: Pick<LabelReservation, 'x' | 'y' | 'width' | 'height'>,
  right: Pick<LabelReservation, 'x' | 'y' | 'width' | 'height'>,
  clearance = 4,
): boolean {
  return left.x < right.x + right.width + clearance
    && right.x < left.x + left.width + clearance
    && left.y < right.y + right.height + clearance
    && right.y < left.y + left.height + clearance;
}

function chooseLabelPosition(
  edge: ClassifiedWorkflowEdge,
  candidate: SideCandidate,
  context: RouteContext,
  source: Point,
  target: Point,
): Point {
  const candidates: Point[] = [
    { x: (source.x + candidate.laneX) / 2, y: source.y - 16 },
    { x: candidate.laneX, y: source.y - 18 },
    { x: (target.x + candidate.laneX) / 2, y: target.y - 16 },
    { x: candidate.laneX, y: target.y + 18 },
    { x: candidate.laneX + (candidate.side === 'left' ? -48 : 48), y: source.y - 18 },
  ];
  const nodeObstacles = context.nodes.map((node) => getNodeBounds(node));
  return candidates.find((position) => {
    const bounds = labelBounds(edge, position);
    return !nodeObstacles.some((node) => rectanglesOverlap(bounds, node, 6))
      && !context.labelReservations.some((label) => rectanglesOverlap(bounds, label, 4))
      && Math.hypot(position.x - target.x, position.y - target.y) > 28;
  }) ?? candidates.at(-1)!;
}

function buildRoute(
  candidate: SideCandidate,
  context: RouteContext,
  edge: ClassifiedWorkflowEdge,
): RoutedEdgeGeometry {
  const source = portPoint(context.source, candidate.side, 'source');
  const target = portPoint(context.target, candidate.side, 'target');
  const escapeDirection = candidate.side === 'left' ? -1 : 1;
  const escapeDistance = connectorEscapeDistance(context.config);
  const sourceEscapeX = source.x + escapeDirection * escapeDistance;
  const targetEscapeX = target.x + escapeDirection * escapeDistance;
  const sourceConnectorOffset = connectorOffsetForOrdinal(candidate.sourceConnectorOrdinal);
  const targetConnectorOffset = connectorOffsetForOrdinal(candidate.targetConnectorOrdinal);
  const points = simplifyOrthogonalPoints([
    source,
    { x: sourceEscapeX, y: source.y },
    { x: sourceEscapeX, y: source.y + sourceConnectorOffset },
    { x: candidate.laneX, y: source.y + sourceConnectorOffset },
    { x: candidate.laneX, y: target.y - targetConnectorOffset },
    { x: targetEscapeX, y: target.y - targetConnectorOffset },
    { x: targetEscapeX, y: target.y },
    target,
  ]);
  return {
    points,
    labelPosition: chooseLabelPosition(edge, candidate, context, source, target),
    side: candidate.side,
    lane: candidate.lane,
    routingKind: context.scope === 'local' ? 'feedback-local' : 'feedback-global',
  };
}

function endpointEscapeYs(bounds: NodeBounds, targetBounds: NodeBounds, clearance: number): number[] {
  const upward = targetBounds.y + targetBounds.height / 2 < bounds.y + bounds.height / 2;
  const towardTarget = upward
    ? bounds.y - clearance
    : bounds.y + bounds.height + clearance;
  const awayFromTarget = upward
    ? bounds.y + bounds.height + clearance
    : bounds.y - clearance;
  return [towardTarget, awayFromTarget];
}

function moveEscapeAwayFromNode(bounds: NodeBounds, escapeY: number, offset: number): number {
  const centerY = bounds.y + bounds.height / 2;
  return escapeY + (escapeY < centerY ? -offset : offset);
}

function buildEndpointDetourRoutes(
  candidate: SideCandidate,
  context: RouteContext,
  edge: ClassifiedWorkflowEdge,
): RoutedEdgeGeometry[] {
  const source = portPoint(context.source, candidate.side, 'source');
  const target = portPoint(context.target, candidate.side, 'target');
  const escapeDirection = candidate.side === 'left' ? -1 : 1;
  const escapeDistance = connectorEscapeDistance(context.config);
  const sourceEscapeX = source.x + escapeDirection * escapeDistance;
  const targetEscapeX = target.x + escapeDirection * escapeDistance;
  const sourceConnectorMagnitude = Math.abs(
    connectorOffsetForOrdinal(candidate.sourceConnectorOrdinal),
  );
  const targetConnectorMagnitude = Math.abs(
    connectorOffsetForOrdinal(candidate.targetConnectorOrdinal),
  );
  const sourceEscapeYs = endpointEscapeYs(
    context.source,
    context.target,
    context.config.portClearance,
  ).map((value) => moveEscapeAwayFromNode(context.source, value, sourceConnectorMagnitude));
  const targetEscapeYs = endpointEscapeYs(
    context.target,
    context.source,
    context.config.portClearance,
  ).map((value) => moveEscapeAwayFromNode(context.target, value, targetConnectorMagnitude));

  return sourceEscapeYs.flatMap((sourceEscapeY) => targetEscapeYs.map((targetEscapeY) => ({
    points: simplifyOrthogonalPoints([
      source,
      { x: sourceEscapeX, y: source.y },
      { x: sourceEscapeX, y: sourceEscapeY },
      { x: candidate.laneX, y: sourceEscapeY },
      { x: candidate.laneX, y: targetEscapeY },
      { x: targetEscapeX, y: targetEscapeY },
      { x: targetEscapeX, y: target.y },
      target,
    ]),
    labelPosition: chooseLabelPosition(edge, candidate, context, source, target),
    side: candidate.side,
    lane: candidate.lane,
    routingKind: context.scope === 'local' ? 'feedback-local' : 'feedback-global',
  })));
}

function routeCandidateIsSafe(
  geometry: RoutedEdgeGeometry,
  context: RouteContext,
  edge: ClassifiedWorkflowEdge,
): boolean {
  const endpointNodes = context.nodes.filter((node) => (
    node.id === edge.source || node.id === edge.target
  ));
  return !routeIntersectsNodes(
    geometry.points,
    context.nodes,
    new Set([edge.source, edge.target]),
    context.config.nodeClearance,
  ) && !routeIntersectsNodes(geometry.points, endpointNodes, new Set(), 0)
    && !routeOverlapsReservedSegments(
      geometry.points,
      context.segmentReservations,
      context.config.portClearance,
    );
}

function routeLength(points: Point[]): number {
  return points.slice(1).reduce((total, point, index) => (
    total + Math.abs(point.x - points[index]!.x) + Math.abs(point.y - points[index]!.y)
  ), 0);
}

function rangesOverlap(leftStart: number, leftEnd: number, rightStart: number, rightEnd: number): boolean {
  return Math.max(Math.min(leftStart, leftEnd), Math.min(rightStart, rightEnd))
    <= Math.min(Math.max(leftStart, leftEnd), Math.max(rightStart, rightEnd));
}

function segmentsIntersect(leftStart: Point, leftEnd: Point, rightStart: Point, rightEnd: Point): boolean {
  const leftHorizontal = leftStart.y === leftEnd.y;
  const rightHorizontal = rightStart.y === rightEnd.y;
  if (leftHorizontal && rightHorizontal) {
    return leftStart.y === rightStart.y
      && rangesOverlap(leftStart.x, leftEnd.x, rightStart.x, rightEnd.x);
  }
  if (!leftHorizontal && !rightHorizontal) {
    return leftStart.x === rightStart.x
      && rangesOverlap(leftStart.y, leftEnd.y, rightStart.y, rightEnd.y);
  }
  const horizontalStart = leftHorizontal ? leftStart : rightStart;
  const horizontalEnd = leftHorizontal ? leftEnd : rightEnd;
  const verticalStart = leftHorizontal ? rightStart : leftStart;
  const verticalEnd = leftHorizontal ? rightEnd : leftEnd;
  return rangesOverlap(horizontalStart.x, horizontalEnd.x, verticalStart.x, verticalStart.x)
    && rangesOverlap(verticalStart.y, verticalEnd.y, horizontalStart.y, horizontalStart.y);
}

function protectedCrossingCount(points: Point[], protectedRoutes: Point[][]): number {
  return points.slice(1).reduce((count, point, index) => (
    count + protectedRoutes.reduce((routeCount, route) => (
      routeCount + route.slice(1).filter((protectedPoint, protectedIndex) => segmentsIntersect(
        points[index]!,
        point,
        route[protectedIndex]!,
        protectedPoint,
      )).length
    ), 0)
  ), 0);
}

function routedCandidate(
  edge: ClassifiedWorkflowEdge,
  candidate: SideCandidate,
  geometry: RoutedEdgeGeometry,
  context: RouteContext,
  routePreference = 0,
): RoutedCandidate {
  const bends = Math.max(0, geometry.points.length - 2);
  const protectedCrossings = protectedCrossingCount(geometry.points, context.protectedRoutes);
  return {
    geometry,
    reservation: {
      edgeId: edge.id,
      side: candidate.side,
      coordinate: candidate.laneX,
      lane: candidate.lane,
      ...context.interval,
    },
    protectedCrossings,
    routePreference,
    cost: candidate.cost
      + routeLength(geometry.points) * 0.1
      + bends * 8,
  };
}

function safeRoutesForSide(
  edge: ClassifiedWorkflowEdge,
  context: RouteContext,
  side: VerticalFeedbackSide,
): RoutedCandidate[] {
  const routed: RoutedCandidate[] = [];
  for (let lane = 0; lane < context.config.maxLocalLaneAttempts; lane += 1) {
    const laneX = laneXFor(side, lane, context);
    if (corridorHasConflict(
      context.reservations,
      side,
      laneX,
      context.interval,
      context.config.edgeClearance,
    )) {
      continue;
    }
    const candidate = {
      side,
      lane,
      laneX,
      cost: sideCost(side, lane, laneX, context),
      sourceConnectorOrdinal: context.endpointPortUses.get(
        endpointPortKey(edge.source, side, 'source'),
      ) ?? 0,
      targetConnectorOrdinal: context.endpointPortUses.get(
        endpointPortKey(edge.target, side, 'target'),
      ) ?? 0,
    };
    [buildRoute(candidate, context, edge), ...buildEndpointDetourRoutes(candidate, context, edge)]
      .filter((geometry) => routeCandidateIsSafe(geometry, context, edge))
      .forEach((geometry, routeIndex) => routed.push(routedCandidate(
        edge,
        candidate,
        geometry,
        context,
        routeIndex === 0 ? 0 : 1,
      )));
  }
  return routed;
}

function buildEmergencyRoute(
  edge: ClassifiedWorkflowEdge,
  context: RouteContext,
  candidate: SideCandidate,
): RoutedCandidate | null {
  const source = portPoint(context.source, candidate.side, 'source');
  const target = portPoint(context.target, candidate.side, 'target');
  const escapeDirection = candidate.side === 'left' ? -1 : 1;
  const sourceConnectorOffset = connectorOffsetForOrdinal(candidate.sourceConnectorOrdinal);
  const targetConnectorOffset = connectorOffsetForOrdinal(candidate.targetConnectorOrdinal);
  const escapeDistance = connectorEscapeDistance(context.config);
  const sourcePortEscape = {
    x: source.x + escapeDirection * escapeDistance,
    y: source.y,
  };
  const targetPortEscape = {
    x: target.x + escapeDirection * escapeDistance,
    y: target.y,
  };
  const sourceEscape = { x: sourcePortEscape.x, y: source.y + sourceConnectorOffset };
  const targetEscape = { x: targetPortEscape.x, y: target.y - targetConnectorOffset };
  const sourceLanePoint = { x: candidate.laneX, y: sourceEscape.y };
  const targetLanePoint = { x: candidate.laneX, y: targetEscape.y };
  const padding = context.config.globalCorridorPadding
    + (candidate.lane + 2) * context.config.laneSpacing;
  const sourceConnector = findOrthogonalRoute(
    sourceEscape,
    sourceLanePoint,
    context.nodes,
    new Set(),
    context.config.nodeClearance,
    padding,
  );
  const targetConnector = findOrthogonalRoute(
    targetLanePoint,
    targetEscape,
    context.nodes,
    new Set(),
    context.config.nodeClearance,
    padding,
  );
  if (!sourceConnector || !targetConnector) {
    return null;
  }
  const geometry: RoutedEdgeGeometry = {
    points: simplifyOrthogonalPoints([
      source,
      sourcePortEscape,
      ...sourceConnector,
      targetLanePoint,
      ...targetConnector.slice(1),
      targetPortEscape,
      target,
    ]),
    labelPosition: chooseLabelPosition(edge, candidate, context, source, target),
    side: candidate.side,
    lane: candidate.lane,
    routingKind: 'feedback-global',
  };
  return routeCandidateIsSafe(geometry, context, edge)
    ? routedCandidate(edge, candidate, geometry, context, 2)
    : null;
}

function routeOrder(left: ClassifiedWorkflowEdge, right: ClassifiedWorkflowEdge): number {
  const leftMin = Math.min(left.sourceRank, left.targetRank);
  const rightMin = Math.min(right.sourceRank, right.targetRank);
  return leftMin - rightMin
    || Math.max(left.sourceRank, left.targetRank) - Math.max(right.sourceRank, right.targetRank)
    || left.sourceOrder - right.sourceOrder
    || left.edgeOrder - right.edgeOrder
    || left.id.localeCompare(right.id);
}

function routeTopBottomFeedbackEdges(
  nodes: FlowGraphNode[],
  edges: ClassifiedWorkflowEdge[],
  overrides: Partial<RoutingConfig> = {},
  protectedRoutes: Point[][] = [],
): Map<string, RoutedEdgeGeometry> {
  const config = normalizeRoutingConfig(overrides);
  const bounds = calculateGraphBounds(nodes);
  const boundsById = new Map(nodes.map((node) => [node.id, getNodeBounds(node)]));
  const reservations: CorridorReservation[] = [];
  const sideLoads = new Map<string, number>();
  const labelReservations: LabelReservation[] = [];
  const endpointPortUses = new Map<string, number>();
  const segmentReservations: SegmentReservation[] = [];
  const result = new Map<string, RoutedEdgeGeometry>();

  edges
    .filter((edge) => edge.routingKind === 'feedback-local' || edge.routingKind === 'feedback-global')
    .sort(routeOrder)
    .forEach((edge) => {
      const source = boundsById.get(edge.source);
      const target = boundsById.get(edge.target);
      if (!source || !target) {
        return;
      }
      const sourceY = source.y + source.height * 0.62;
      const targetY = target.y + target.height * 0.38;
      const interval = { min: Math.min(sourceY, targetY), max: Math.max(sourceY, targetY) };
      const preferredScope = edge.routingKind === 'feedback-local' ? 'local' : 'global';
      const scopes: Array<'local' | 'global'> = preferredScope === 'local'
        ? ['local', 'global']
        : ['global'];

      for (const scope of scopes) {
        const leftContext: RouteContext = {
          bounds,
          config,
          nodes,
          source,
          target,
          interval,
          reservations,
          scope,
          labelReservations,
          sideLoad: sideLoads.get(`${scope}:left`) ?? 0,
          protectedRoutes,
          endpointPortUses,
          segmentReservations,
        };
        const rightContext = {
          ...leftContext,
          sideLoad: sideLoads.get(`${scope}:right`) ?? 0,
        };
        const routesBySide = [
          { side: 'left' as const, context: leftContext, routes: safeRoutesForSide(edge, leftContext, 'left') },
          { side: 'right' as const, context: rightContext, routes: safeRoutesForSide(edge, rightContext, 'right') },
        ];
        const candidates = routesBySide.flatMap(({ routes }) => routes);
        if (scope === 'global') {
          for (const { side, context, routes } of routesBySide) {
            if (routes.length > 0) {
              continue;
            }
            const maxEmergencyAttempts = config.maxLocalLaneAttempts + reservations.length + 2;
            for (let lane = 0; lane < maxEmergencyAttempts; lane += 1) {
              const laneX = laneXFor(side, lane, context);
              if (corridorHasConflict(
                reservations,
                side,
                laneX,
                interval,
                config.edgeClearance,
              )) {
                continue;
              }
              const candidate = {
                side,
                lane,
                laneX,
                cost: sideCost(side, lane, laneX, context),
                sourceConnectorOrdinal: endpointPortUses.get(
                  endpointPortKey(edge.source, side, 'source'),
                ) ?? 0,
                targetConnectorOrdinal: endpointPortUses.get(
                  endpointPortKey(edge.target, side, 'target'),
                ) ?? 0,
              };
              const emergency = buildEmergencyRoute(edge, context, candidate);
              if (emergency) {
                candidates.push(emergency);
                break;
              }
            }
          }
        }
        candidates.sort((left, right) => (
          left.protectedCrossings - right.protectedCrossings
          || left.routePreference - right.routePreference
          || left.cost - right.cost
          || String(left.geometry.side).localeCompare(String(right.geometry.side))
          || (left.geometry.lane ?? 0) - (right.geometry.lane ?? 0)
          || JSON.stringify(left.geometry.points).localeCompare(JSON.stringify(right.geometry.points))
        ));
        const routed = candidates[0];

        if (routed) {
          reservations.push(routed.reservation);
          segmentReservations.push(...normalizedSegments(routed.geometry.points));
          const routedSide = routed.geometry.side as VerticalFeedbackSide;
          for (const [nodeId, type] of [
            [edge.source, 'source'],
            [edge.target, 'target'],
          ] as const) {
            const key = endpointPortKey(nodeId, routedSide, type);
            endpointPortUses.set(key, (endpointPortUses.get(key) ?? 0) + 1);
          }
          const sideKey = `${scope}:${routed.geometry.side}`;
          sideLoads.set(sideKey, (sideLoads.get(sideKey) ?? 0) + 1);
          if (routed.geometry.labelPosition) {
            labelReservations.push(labelBounds(edge, routed.geometry.labelPosition));
          }
          result.set(edge.id, routed.geometry);
          break;
        }
      }
    });

  return result;
}

function transposeNode(node: FlowGraphNode): FlowGraphNode {
  const bounds = getNodeBounds(node);
  return {
    ...node,
    position: { x: bounds.y, y: bounds.x },
    width: bounds.height,
    height: bounds.width,
  };
}

function transposeGeometry(geometry: RoutedEdgeGeometry): RoutedEdgeGeometry {
  return {
    ...geometry,
    points: geometry.points.map((point) => ({ x: point.y, y: point.x })),
    labelPosition: geometry.labelPosition
      ? { x: geometry.labelPosition.y, y: geometry.labelPosition.x }
      : undefined,
    side: geometry.side === 'left' ? 'top' : 'bottom',
  };
}

export function routeFeedbackEdges(
  nodes: FlowGraphNode[],
  edges: ClassifiedWorkflowEdge[],
  overrides: Partial<RoutingConfig> = {},
  direction: EdgeDirection = 'TB',
  protectedRoutes: Point[][] = [],
): Map<string, RoutedEdgeGeometry> {
  if (direction !== 'LR') {
    return routeTopBottomFeedbackEdges(nodes, edges, overrides, protectedRoutes);
  }
  const transposePoints = (points: Point[]): Point[] => (
    points.map((point) => ({ x: point.y, y: point.x }))
  );
  return new Map(
    [...routeTopBottomFeedbackEdges(
      nodes.map(transposeNode),
      edges,
      overrides,
      protectedRoutes.map(transposePoints),
    )]
      .map(([edgeId, geometry]) => [edgeId, transposeGeometry(geometry)]),
  );
}
