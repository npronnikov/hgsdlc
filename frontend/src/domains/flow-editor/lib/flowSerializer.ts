/**
 * Сериализация/парсинг flow-YAML и layout ReactFlow-нод (dagre).
 * Порт 1:1 из frontend/src/utils/flowSerializer.js (365 строк) + TS-типы.
 */

import { MarkerType } from 'reactflow';
import { parse as parseYaml, parseDocument, isMap, isSeq, isScalar } from 'yaml';
import dagre from 'dagre';

import type {
  FlowGraphNode,
  FlowNodeData,
  FlowGraphEdge,
  EdgeDirection,
  FlowHandleRouteType,
  FlowHandleRouteTypes,
  ExecutionContextEntry,
  ArtifactEntry,
  ReworkHandler,
  RetryPolicy,
  CustomHandler,
  AiRoutingType,
} from './types';

export const DEFAULT_REWORK: ReworkHandler = {
  transition: '',
  maxLoopCount: null,
  keepChanges: null,
  sessionPolicy: '',
};
export const DEFAULT_AI_ROUTING_TYPE: AiRoutingType = 'static';
const EDITOR_NODE_WIDTH = 300;
const EDITOR_NODE_HEIGHT = 104;
type EdgeMarker = { type: MarkerType.ArrowClosed; color: string };
const MAIN_EDGE_MARKER: EdgeMarker = { type: MarkerType.ArrowClosed, color: 'var(--primary)' };
const OUTCOME_EDGE_MARKER: EdgeMarker = { type: MarkerType.ArrowClosed, color: 'var(--warning)' };
const REWORK_EDGE_MARKER: EdgeMarker = { type: MarkerType.ArrowClosed, color: 'var(--danger)' };
const CUSTOM_EDGE_MARKER: EdgeMarker = { type: MarkerType.ArrowClosed, color: 'var(--text-muted)' };
const SIDE_ROUTE_APPROACH_OFFSET = 28;

type RawNode = Record<string, unknown>;
type NodeBounds = { x: number; y: number; width: number; height: number };
type ReworkSide = 'left' | 'right' | 'top' | 'bottom';
type FlowHandleId =
  | 'main-source'
  | 'main-target'
  | 'rework-source'
  | 'rework-target'
  | 'loop-source'
  | 'loop-target';
type FlowHandleRouteKey = keyof FlowHandleRouteTypes;
type EdgeMap = Map<string, FlowGraphEdge[]>;

const HANDLE_DATA_KEYS: Record<FlowHandleId, FlowHandleRouteKey> = {
  'main-source': 'mainSource',
  'main-target': 'mainTarget',
  'rework-source': 'reworkSource',
  'rework-target': 'reworkTarget',
  'loop-source': 'loopSource',
  'loop-target': 'loopTarget',
};

const HANDLE_ROUTE_PRIORITY: Record<FlowHandleRouteType, number> = {
  main: 1,
  custom: 2,
  outcome: 2,
  rework: 3,
};

function buildNodeBounds(nodes: FlowGraphNode[]): NodeBounds[] {
  return nodes.map((node) => ({
    x: Number(node.position?.x ?? 0),
    y: Number(node.position?.y ?? 0),
    width: EDITOR_NODE_WIDTH,
    height: EDITOR_NODE_HEIGHT,
  }));
}

export function addParallelEdgeMetadata(edges: FlowGraphEdge[]): FlowGraphEdge[] {
  const groups = new Map<string, FlowGraphEdge[]>();

  edges.forEach((edge) => {
    const key = `${edge.source}::${edge.target}`;
    if (!groups.has(key)) {
      groups.set(key, []);
    }
    groups.get(key)!.push(edge);
  });

  groups.forEach((group) => {
    group.forEach((edge, index) => {
      edge.data = {
        ...edge.data,
        parallelEdgeIndex: index,
        parallelEdgeCount: group.length,
      };
    });
  });

  return edges;
}

function getMainEdges(edges: FlowGraphEdge[]): FlowGraphEdge[] {
  return edges.filter((edge) => edge.data?.routeType === 'main');
}

function getReworkEdges(edges: FlowGraphEdge[]): FlowGraphEdge[] {
  return edges.filter((edge) => edge.data?.routeType === 'rework');
}

function getCustomEdges(edges: FlowGraphEdge[]): FlowGraphEdge[] {
  return edges.filter((edge) => edge.data?.routeType === 'custom');
}

function appendEdge(map: EdgeMap, key: string, edge: FlowGraphEdge): void {
  const existing = map.get(key);
  if (existing) {
    existing.push(edge);
    return;
  }
  map.set(key, [edge]);
}

function getRankAxisValue(
  node: FlowGraphNode | undefined,
  direction: EdgeDirection,
): number {
  if (!node) {
    return Number.NaN;
  }
  return direction === 'LR' ? Number(node.position?.x) : Number(node.position?.y);
}

function isForwardEdge(
  sourceNode: FlowGraphNode | undefined,
  targetNode: FlowGraphNode | undefined,
  direction: EdgeDirection,
): boolean {
  const sourceRankAxis = getRankAxisValue(sourceNode, direction);
  const targetRankAxis = getRankAxisValue(targetNode, direction);
  return Number.isFinite(sourceRankAxis)
    && Number.isFinite(targetRankAxis)
    && targetRankAxis > sourceRankAxis;
}

export function alignMainEdgeContinuations(
  nodes: FlowGraphNode[],
  edges: FlowGraphEdge[],
  direction: EdgeDirection,
): FlowGraphNode[] {
  const nodeById = new Map(nodes.map((node) => [node.id, node]));
  const incoming = new Map<string, FlowGraphEdge[]>();
  const outgoingAny = new Map<string, FlowGraphEdge[]>();
  const outgoing = new Map<string, FlowGraphEdge[]>();
  const outgoingRework = new Map<string, FlowGraphEdge[]>();
  const outgoingCustom = new Map<string, FlowGraphEdge[]>();
  const incomingCustom = new Map<string, FlowGraphEdge[]>();
  const customEdges = getCustomEdges(edges);

  edges.forEach((edge) => {
    appendEdge(outgoingAny, edge.source, edge);
  });
  getMainEdges(edges).forEach((edge) => {
    appendEdge(incoming, edge.target, edge);
    appendEdge(outgoing, edge.source, edge);
  });
  getReworkEdges(edges).forEach((edge) => {
    appendEdge(outgoingRework, edge.source, edge);
  });
  customEdges.forEach((edge) => {
    appendEdge(outgoingCustom, edge.source, edge);
    appendEdge(incomingCustom, edge.target, edge);
  });

  const crossAxis: 'x' | 'y' = direction === 'LR' ? 'y' : 'x';
  const alignedNodes = nodes.map((node) => {
    const incomingMain = incoming.get(node.id) ?? [];
    if (incomingMain.length === 1 && (outgoingAny.get(node.id) ?? []).length === 0) {
      const previousNode = nodeById.get(incomingMain[0]!.source);
      const previousAxis = Number(previousNode?.position?.[crossAxis]);
      if (Number.isFinite(previousAxis)) {
        return {
          ...node,
          position: {
            ...node.position,
            [crossAxis]: previousAxis,
          },
        };
      }
    }

    const outgoingMain = outgoing.get(node.id) ?? [];
    if (incomingMain.length === 1 && outgoingMain.length === 0 && outgoingCustom.has(node.id)) {
      const previousNode = nodeById.get(incomingMain[0]!.source);
      const previousAxis = Number(previousNode?.position?.[crossAxis]);
      if (Number.isFinite(previousAxis)) {
        return {
          ...node,
          position: {
            ...node.position,
            [crossAxis]: previousAxis,
          },
        };
      }
    }

    if (incomingMain.length === 1 && outgoingMain.length === 1) {
      const targetNode = nodeById.get(outgoingMain[0]!.target);
      const isBackwardMain = getRankAxisValue(targetNode, direction) < getRankAxisValue(node, direction);
      if (isBackwardMain) {
        const previousNode = nodeById.get(incomingMain[0]!.source);
        const previousAxis = Number(previousNode?.position?.[crossAxis]);
        if (Number.isFinite(previousAxis)) {
          return {
            ...node,
            position: {
              ...node.position,
              [crossAxis]: previousAxis,
            },
          };
        }
      }
    }

    if (outgoingMain.length !== 1 || !outgoingRework.has(node.id)) {
      return node;
    }

    const nextNode = nodeById.get(outgoingMain[0]!.target);
    const reworkEdges = outgoingRework.get(node.id) ?? [];
    const forwardRework = reworkEdges.find((edge) => {
      const targetNode = nodeById.get(edge.target);
      return isForwardEdge(node, targetNode, direction);
    });
    const backwardRework = reworkEdges.find((edge) => {
      const targetNode = nodeById.get(edge.target);
      return getRankAxisValue(targetNode, direction) < getRankAxisValue(node, direction);
    });
    const alignmentNode = forwardRework ? nextNode : (backwardRework ? nodeById.get(backwardRework.target) : null);
    if (!alignmentNode) {
      return node;
    }

    const nextAxis = Number(alignmentNode.position?.[crossAxis]);
    if (!Number.isFinite(nextAxis)) {
      return node;
    }

    return {
      ...node,
      position: {
        ...node.position,
        [crossAxis]: nextAxis,
      },
    };
  });

  const firstAlignedNodeById = new Map(alignedNodes.map((node) => [node.id, node]));
  const mainPathAlignedNodes = alignedNodes.map((node) => {
    const incomingMain = incoming.get(node.id) ?? [];
    const outgoingMain = outgoing.get(node.id) ?? [];
    if (incomingMain.length !== 1 || outgoingMain.length !== 1) {
      return node;
    }

    const previousNode = firstAlignedNodeById.get(incomingMain[0]!.source);
    const nextNode = firstAlignedNodeById.get(outgoingMain[0]!.target);
    const previousAxis = Number(previousNode?.position?.[crossAxis]);
    const nextAxis = Number(nextNode?.position?.[crossAxis]);
    if (!Number.isFinite(previousAxis) || previousAxis !== nextAxis) {
      return node;
    }

    return {
      ...node,
      position: {
        ...node.position,
        [crossAxis]: previousAxis,
      },
    };
  });

  const mainPathAlignedNodeById = new Map(mainPathAlignedNodes.map((node) => [node.id, node]));
  const forwardCustomEdgesBySource = new Map<string, FlowGraphEdge[]>();
  customEdges.forEach((edge) => {
    if ((outgoing.get(edge.source) ?? []).length > 0) {
      return;
    }
    const sourceNode = mainPathAlignedNodeById.get(edge.source);
    const targetNode = mainPathAlignedNodeById.get(edge.target);
    if (isForwardEdge(sourceNode, targetNode, direction)) {
      appendEdge(forwardCustomEdgesBySource, edge.source, edge);
    }
  });
  const mainAndCustomPathAlignedNodes = mainPathAlignedNodes.map((node) => {
    const customIncoming = incomingCustom.get(node.id) ?? [];
    if (customIncoming.length !== 1) {
      return node;
    }

    const forwardCustomEdges = forwardCustomEdgesBySource.get(customIncoming[0]!.source) ?? [];
    if (forwardCustomEdges.length !== 1 || forwardCustomEdges[0] !== customIncoming[0]) {
      return node;
    }

    const sourceNode = mainPathAlignedNodeById.get(customIncoming[0]!.source);
    const sourceAxis = Number(sourceNode?.position?.[crossAxis]);
    if (!Number.isFinite(sourceAxis)) {
      return node;
    }

    return {
      ...node,
      position: {
        ...node.position,
        [crossAxis]: sourceAxis,
      },
    };
  });

  const alignedNodeById = new Map(mainAndCustomPathAlignedNodes.map((node) => [node.id, node]));
  return mainAndCustomPathAlignedNodes.map((node) => {
    const incomingMain = incoming.get(node.id) ?? [];
    if (incomingMain.length !== 1 || (outgoingAny.get(node.id) ?? []).length !== 0) {
      return node;
    }

    const previousNode = alignedNodeById.get(incomingMain[0]!.source);
    const previousAxis = Number(previousNode?.position?.[crossAxis]);
    if (!Number.isFinite(previousAxis)) {
      return node;
    }

    return {
      ...node,
      position: {
        ...node.position,
        [crossAxis]: previousAxis,
      },
    };
  });
}

function getEdgeDirection(nodes: ReadonlyArray<{ data?: { edgeDirection?: EdgeDirection } }>): EdgeDirection {
  const found = nodes.find((node) => node?.data?.edgeDirection);
  return (found?.data?.edgeDirection as EdgeDirection) || 'TB';
}

function buildNodeRankMap<T extends { id: string; position: { x?: number; y?: number } }>(
  nodes: T[],
  direction: EdgeDirection,
): Map<string, number> {
  const axis: 'x' | 'y' = direction === 'LR' ? 'x' : 'y';
  const axisValues = nodes.map((node) => Number(node?.position?.[axis]));
  const hasDistinctAxisValues = new Set(axisValues.filter(Number.isFinite)).size > 1;
  const ranks = new Map<string, number>();

  nodes.forEach((node, index) => {
    const axisValue = axisValues[index] ?? Number.NaN;
    ranks.set(node.id, hasDistinctAxisValues && Number.isFinite(axisValue) ? axisValue : index);
  });

  return ranks;
}

export function addLoopBackEdgeMetadata(edges: FlowGraphEdge[], nodes: FlowGraphNode[]): FlowGraphEdge[] {
  const direction = getEdgeDirection(nodes);
  const ranks = buildNodeRankMap(nodes, direction);
  const loopBackEdges = edges.filter((edge) => {
    const sourceRank = ranks.get(edge.source);
    const targetRank = ranks.get(edge.target);
    return Number.isFinite(sourceRank) && Number.isFinite(targetRank) && sourceRank! > targetRank!;
  });

  loopBackEdges.forEach((edge, index) => {
    edge.data = {
      ...edge.data,
      loopBackEdgeIndex: index,
      loopBackEdgeCount: loopBackEdges.length,
    };
  });

  return edges;
}

function rangesIntersect(aStart: number, aEnd: number, bStart: number, bEnd: number): boolean {
  return aStart <= bEnd && bStart <= aEnd;
}

function getGraphBounds(nodeBounds: NodeBounds[]): { minX: number; minY: number; maxX: number; maxY: number } | null {
  if (nodeBounds.length === 0) {
    return null;
  }

  return nodeBounds.reduce(
    (acc, bounds) => ({
      minX: Math.min(acc.minX, bounds.x),
      minY: Math.min(acc.minY, bounds.y),
      maxX: Math.max(acc.maxX, bounds.x + bounds.width),
      maxY: Math.max(acc.maxY, bounds.y + bounds.height),
    }),
    {
      minX: Number.POSITIVE_INFINITY,
      minY: Number.POSITIVE_INFINITY,
      maxX: Number.NEGATIVE_INFINITY,
      maxY: Number.NEGATIVE_INFINITY,
    },
  );
}

function getRangeOverlapSize(aStart: number, aEnd: number, bStart: number, bEnd: number): number {
  return Math.max(0, Math.min(aEnd, bEnd) - Math.max(aStart, bStart));
}

function getVerticalSideCost(
  side: 'left' | 'right',
  source: NodeBounds,
  target: NodeBounds,
  nodeBounds: NodeBounds[],
): number {
  const sourceCenterY = source.y + source.height / 2;
  const targetCenterY = target.y + target.height / 2;
  const spanStart = Math.min(sourceCenterY, targetCenterY) - SIDE_ROUTE_APPROACH_OFFSET;
  const spanEnd = Math.max(sourceCenterY, targetCenterY) + SIDE_ROUTE_APPROACH_OFFSET;
  const spanSize = Math.max(1, spanEnd - spanStart);
  const leftThreshold = Math.min(source.x, target.x);
  const rightThreshold = Math.max(source.x + source.width, target.x + target.width);

  return nodeBounds.reduce((cost, bounds) => {
    if (bounds === source || bounds === target) {
      return cost;
    }
    const overlap = getRangeOverlapSize(spanStart, spanEnd, bounds.y, bounds.y + bounds.height);
    if (overlap <= 0) {
      return cost;
    }
    const weight = 1 + overlap / spanSize;

    if (side === 'left') {
      if (bounds.x + bounds.width <= leftThreshold) {
        return cost + weight;
      }
      if (bounds.x < leftThreshold) {
        return cost + weight * 3;
      }
      return cost;
    }

    if (bounds.x >= rightThreshold) {
      return cost + weight;
    }
    if (bounds.x + bounds.width > rightThreshold) {
      return cost + weight * 3;
    }
    return cost;
  }, 0);
}

function getHorizontalSideCost(
  side: 'top' | 'bottom',
  source: NodeBounds,
  target: NodeBounds,
  nodeBounds: NodeBounds[],
): number {
  const sourceCenterX = source.x + source.width / 2;
  const targetCenterX = target.x + target.width / 2;
  const spanStart = Math.min(sourceCenterX, targetCenterX) - SIDE_ROUTE_APPROACH_OFFSET;
  const spanEnd = Math.max(sourceCenterX, targetCenterX) + SIDE_ROUTE_APPROACH_OFFSET;
  const spanSize = Math.max(1, spanEnd - spanStart);
  const topThreshold = Math.min(source.y, target.y);
  const bottomThreshold = Math.max(source.y + source.height, target.y + target.height);

  return nodeBounds.reduce((cost, bounds) => {
    if (bounds === source || bounds === target) {
      return cost;
    }
    const overlap = getRangeOverlapSize(spanStart, spanEnd, bounds.x, bounds.x + bounds.width);
    if (overlap <= 0) {
      return cost;
    }
    const weight = 1 + overlap / spanSize;

    if (side === 'top') {
      if (bounds.y + bounds.height <= topThreshold) {
        return cost + weight;
      }
      if (bounds.y < topThreshold) {
        return cost + weight * 3;
      }
      return cost;
    }

    if (bounds.y >= bottomThreshold) {
      return cost + weight;
    }
    if (bounds.y + bounds.height > bottomThreshold) {
      return cost + weight * 3;
    }
    return cost;
  }, 0);
}

function addReworkLaneMetadata(edges: FlowGraphEdge[], nodes: FlowGraphNode[]): FlowGraphEdge[] {
  const direction = getEdgeDirection(nodes);
  const nodeBounds = buildNodeBounds(nodes);
  const graphBounds = getGraphBounds(nodeBounds);
  const boundsByNodeId = new Map(nodes.map((node, index) => [node.id, nodeBounds[index]!]));
  const lanesBySide = new Map<string, Array<{ start: number; end: number }>>();
  const avoidedEdges = edges
    .filter((edge) => edge.data?.routeType === 'rework' || edge.data?.routeType === 'custom')
    .map((edge) => {
      const source = boundsByNodeId.get(edge.source);
      const target = boundsByNodeId.get(edge.target);
      if (!source || !target || !graphBounds) {
        return null;
      }

      if (direction === 'LR') {
        const sourceX = source.x + source.width * 0.62;
        const targetX = target.x + target.width * 0.38;
        return {
          edge,
          side: getReworkSide(direction, source, target, nodeBounds),
          start: Math.min(sourceX, targetX) - SIDE_ROUTE_APPROACH_OFFSET,
          end: Math.max(sourceX, targetX) + SIDE_ROUTE_APPROACH_OFFSET,
        };
      }

      const sourceY = source.y + source.height * 0.62;
      const targetY = target.y + target.height * 0.38;
      return {
        edge,
        side: getReworkSide(direction, source, target, nodeBounds),
        start: Math.min(sourceY, targetY) - SIDE_ROUTE_APPROACH_OFFSET,
        end: Math.max(sourceY, targetY) + SIDE_ROUTE_APPROACH_OFFSET,
      };
    })
    .filter((entry): entry is NonNullable<typeof entry> => entry !== null)
    .sort((a, b) => a.start - b.start || a.end - b.end);

  avoidedEdges.forEach(({ edge, side, start, end }) => {
    const lanes = lanesBySide.get(side) ?? [];
    let laneIndex = lanes.findIndex((lane) => !rangesIntersect(lane.start, lane.end, start, end));
    if (laneIndex === -1) {
      laneIndex = lanes.length;
      lanes.push({ start, end });
    } else {
      lanes[laneIndex] = { start, end };
    }
    lanesBySide.set(side, lanes);
    edge.data = {
      ...edge.data,
      reworkLaneIndex: laneIndex,
    };
  });

  return edges;
}

function isBackwardTransition(
  source: string,
  target: string,
  ranks: Map<string, number>,
): boolean {
  const sourceRank = ranks.get(source);
  const targetRank = ranks.get(target);
  return Number.isFinite(sourceRank) && Number.isFinite(targetRank) && sourceRank! > targetRank!;
}

function getDefaultReworkSide(direction: EdgeDirection, source: NodeBounds, target: NodeBounds): ReworkSide {
  if (direction === 'LR') {
    const sourceCenterY = source.y + source.height / 2;
    const targetCenterY = target.y + target.height / 2;
    return targetCenterY >= sourceCenterY ? 'bottom' : 'top';
  }

  const sourceCenterX = source.x + source.width / 2;
  const targetCenterX = target.x + target.width / 2;
  return targetCenterX >= sourceCenterX ? 'right' : 'left';
}

function getReworkSide(
  direction: EdgeDirection,
  source: NodeBounds,
  target: NodeBounds,
  nodeBounds?: NodeBounds[],
): ReworkSide {
  const fallbackSide = getDefaultReworkSide(direction, source, target);
  if (!nodeBounds || nodeBounds.length <= 2) {
    return fallbackSide;
  }

  if (direction === 'LR') {
    const topCost = getHorizontalSideCost('top', source, target, nodeBounds);
    const bottomCost = getHorizontalSideCost('bottom', source, target, nodeBounds);
    if (topCost < bottomCost) {
      return 'top';
    }
    if (bottomCost < topCost) {
      return 'bottom';
    }
    return fallbackSide;
  }

  const leftCost = getVerticalSideCost('left', source, target, nodeBounds);
  const rightCost = getVerticalSideCost('right', source, target, nodeBounds);
  if (leftCost < rightCost) {
    return 'left';
  }
  if (rightCost < leftCost) {
    return 'right';
  }
  return fallbackSide;
}

function getReworkHandles(side: ReworkSide): { sourceHandle: FlowHandleId; targetHandle: FlowHandleId } {
  if (side === 'right' || side === 'top') {
    return { sourceHandle: 'loop-source', targetHandle: 'loop-target' };
  }
  return { sourceHandle: 'rework-source', targetHandle: 'rework-target' };
}

function getEdgeHandles(
  routeType: string,
  isBackward: boolean,
  direction: EdgeDirection,
  sourceBounds: NodeBounds | undefined,
  targetBounds: NodeBounds | undefined,
  nodeBounds: NodeBounds[],
): { sourceHandle: FlowHandleId; targetHandle: FlowHandleId } {
  if (routeType === 'rework') {
    if (sourceBounds && targetBounds) {
      return getReworkHandles(getReworkSide(direction, sourceBounds, targetBounds, nodeBounds));
    }
    return { sourceHandle: 'rework-source', targetHandle: 'rework-target' };
  }
  if (routeType === 'custom') {
    if (sourceBounds && targetBounds) {
      return getReworkHandles(getReworkSide(direction, sourceBounds, targetBounds, nodeBounds));
    }
    return { sourceHandle: 'loop-source', targetHandle: 'loop-target' };
  }
  if (isBackward) {
    return { sourceHandle: 'loop-source', targetHandle: 'loop-target' };
  }
  return { sourceHandle: 'main-source', targetHandle: 'main-target' };
}

function getEdgeMarker(routeType: string): EdgeMarker {
  if (routeType === 'rework') {
    return REWORK_EDGE_MARKER;
  }
  if (routeType === 'custom') {
    return CUSTOM_EDGE_MARKER;
  }
  if (routeType === 'outcome') {
    return OUTCOME_EDGE_MARKER;
  }
  return MAIN_EDGE_MARKER;
}

function normalizeHandleRouteType(routeType: string | undefined): FlowHandleRouteType {
  if (routeType === 'rework' || routeType === 'outcome' || routeType === 'custom') {
    return routeType;
  }
  return 'main';
}

function setHandleRouteType(
  handleRouteTypes: FlowHandleRouteTypes,
  handleId: string | null | undefined,
  routeType: string | undefined,
): void {
  if (!handleId || !(handleId in HANDLE_DATA_KEYS)) {
    return;
  }
  const key = HANDLE_DATA_KEYS[handleId as FlowHandleId];
  const nextRouteType = normalizeHandleRouteType(routeType);
  const currentRouteType = handleRouteTypes[key];
  if (!currentRouteType || HANDLE_ROUTE_PRIORITY[nextRouteType] > HANDLE_ROUTE_PRIORITY[currentRouteType]) {
    handleRouteTypes[key] = nextRouteType;
  }
}

export function annotateNodeHandleRouteTypes(
  nodes: FlowGraphNode[],
  edges: FlowGraphEdge[],
): FlowGraphNode[] {
  const handleRouteTypesByNodeId = new Map<string, FlowHandleRouteTypes>();

  edges.forEach((edge) => {
    const sourceHandleRouteTypes = handleRouteTypesByNodeId.get(edge.source) ?? {};
    setHandleRouteType(sourceHandleRouteTypes, edge.sourceHandle, edge.data?.routeType);
    handleRouteTypesByNodeId.set(edge.source, sourceHandleRouteTypes);

    const targetHandleRouteTypes = handleRouteTypesByNodeId.get(edge.target) ?? {};
    setHandleRouteType(targetHandleRouteTypes, edge.targetHandle, edge.data?.routeType);
    handleRouteTypesByNodeId.set(edge.target, targetHandleRouteTypes);
  });

  return nodes.map((node) => ({
    ...node,
    data: {
      ...((node.data ?? {}) as FlowNodeData),
      handleRouteTypes: handleRouteTypesByNodeId.get(node.id) ?? {},
    },
  }));
}

export function buildEdges(nodes: FlowGraphNode[]): FlowGraphEdge[] {
  const edges: FlowGraphEdge[] = [];
  const nodeIds = new Set(nodes.map((node) => node.id));
  const nodeBounds = buildNodeBounds(nodes);
  const boundsByNodeId = new Map(nodes.map((node, index) => [node.id, nodeBounds[index]!]));
  const direction = getEdgeDirection(nodes);
  const ranks = buildNodeRankMap(nodes, direction);
  const addEdge = (
    source: string,
    target: string | undefined,
    label: string,
    routeType: string,
  ) => {
    if (!source || !target || !nodeIds.has(target)) {
      return;
    }
    const isBackward = isBackwardTransition(source, target, ranks);
    const handles = getEdgeHandles(
      routeType,
      isBackward,
      direction,
      boundsByNodeId.get(source),
      boundsByNodeId.get(target),
      nodeBounds,
    );
    edges.push({
      id: `${source}-${target}-${label}`,
      source,
      target,
      label,
      ...handles,
      type: 'flowEdge',
      markerEnd: getEdgeMarker(routeType),
      className: `edge-${routeType}`,
      data: {
        label,
        routeType,
        ...(routeType === 'rework' || routeType === 'custom'
          ? { avoidNodeOverlap: true, nodeBounds }
          : {}),
      },
    });
  };

  nodes.forEach((node) => {
    const data = (node.data ?? {}) as FlowNodeData;
    if (data.onSuccess) {
      addEdge(node.id, data.onSuccess, 'on_success', 'main');
    }
    if (data.onFailure) {
      addEdge(node.id, data.onFailure, 'on_failure', 'outcome');
    }
    if (data.onSubmit) {
      addEdge(node.id, data.onSubmit, 'on_submit', 'main');
    }
    if (data.onApprove) {
      addEdge(node.id, data.onApprove, 'on_approve', 'main');
    }
    if (data.onRework && data.onRework.transition) {
      addEdge(node.id, data.onRework.transition, 'on_rework', 'rework');
    }
    if (Array.isArray(data.customHandlers)) {
      data.customHandlers.forEach((handler) => {
        if (!handler?.name || !handler?.transition) return;
        addEdge(node.id, handler.transition, handler.name, 'custom');
      });
    }
  });

  return addReworkLaneMetadata(addLoopBackEdgeMetadata(addParallelEdgeMetadata(edges), nodes), nodes);
}

function extractHandlerTransition(raw: unknown): string {
  if (!raw) return '';
  if (typeof raw === 'string') return raw;
  if (typeof raw === 'object' && !Array.isArray(raw)) {
    return String((raw as { transition?: unknown }).transition ?? '');
  }
  return '';
}

function extractHandlerMaxLoopCount(raw: unknown): number | null {
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) return null;
  const obj = raw as { max_loop_count?: unknown; maxLoopCount?: unknown };
  const rawMlc = obj.max_loop_count ?? obj.maxLoopCount;
  if (rawMlc == null) return null;
  const maxLoopCount = Number(rawMlc);
  return Number.isInteger(maxLoopCount) && maxLoopCount > 0 ? maxLoopCount : null;
}

function normalizeHandlerName(name: unknown): string {
  const raw = String(name ?? '').trim();
  if (!raw) return '';
  return raw.startsWith('on_') ? raw : `on_${raw}`;
}

const RESERVED_HANDLER_NAMES = ['on_success', 'on_failure', 'on_submit', 'on_approve', 'on_rework'];

function extractCustomHandlers(node: RawNode): CustomHandler[] {
  const entries: CustomHandler[] = [];
  if (!node || typeof node !== 'object' || Array.isArray(node)) {
    return entries;
  }
  Object.entries(node).forEach(([key, value]) => {
    if (!key.startsWith('on_')) return;
    if (RESERVED_HANDLER_NAMES.includes(key)) return;
    if (!value || typeof value !== 'object' || Array.isArray(value)) return;
    const v = value as {
      transition?: unknown;
      max_loop_count?: unknown;
      session_policy?: unknown;
      keep_changes?: unknown;
      keepChanges?: unknown;
    };
    entries.push({
      name: normalizeHandlerName(key),
      transition: String(v.transition ?? ''),
      maxLoopCount: Number.isInteger(v.max_loop_count as number) ? (v.max_loop_count as number) : null,
      sessionPolicy: ((v.session_policy as string) || '') as CustomHandler['sessionPolicy'],
      keepChanges: typeof (v.keep_changes ?? v.keepChanges) === 'boolean'
        ? ((v.keep_changes ?? v.keepChanges) as boolean)
        : null,
    });
  });
  return entries.sort((a, b) => a.name.localeCompare(b.name));
}

export function toNodeData(node: RawNode, isStart: boolean): FlowNodeData {
  const kind = (node.node_kind ?? node.nodeKind ?? node.type ?? '') as string;
  const rawProducedArtifacts = (node.produced_artifacts ?? node.producedArtifacts ?? []) as ArtifactEntry[];
  const producedArtifacts: ArtifactEntry[] = rawProducedArtifacts.map((artifact) => ({
    ...artifact,
    modifiable: false,
  }));
  const rawRework = (node.on_rework ?? node.onRework ?? null) as Record<string, unknown> | null;
  let onRework: ReworkHandler | null = null;
  if (rawRework && typeof rawRework === 'object' && !Array.isArray(rawRework)) {
    const transition = (rawRework.transition ?? rawRework.next_node ?? rawRework.nextNode ?? '') as string;
    const rawMlc = rawRework.max_loop_count ?? rawRework.maxLoopCount;
    const maxLoopCountRaw = rawMlc != null ? Number(rawMlc) : null;
    onRework = {
      transition: String(transition ?? ''),
      maxLoopCount: maxLoopCountRaw !== null && Number.isInteger(maxLoopCountRaw) && maxLoopCountRaw > 0 ? maxLoopCountRaw : null,
      keepChanges: typeof (rawRework.keep_changes ?? rawRework.keepChanges) === 'boolean'
        ? ((rawRework.keep_changes ?? rawRework.keepChanges) as boolean)
        : null,
      sessionPolicy: ((rawRework.session_policy ?? rawRework.sessionPolicy ?? '') as string) as ReworkHandler['sessionPolicy'],
    };
  }
  const rawRetryPolicy = (node.retry_policy ?? node.retryPolicy ?? null) as Record<string, unknown> | null;
  const retryPolicy: RetryPolicy | null = rawRetryPolicy && typeof rawRetryPolicy === 'object' && !Array.isArray(rawRetryPolicy)
    ? {
      attempts: Number.isInteger(rawRetryPolicy.attempts)
        ? (rawRetryPolicy.attempts as number)
        : Number.parseInt(String(rawRetryPolicy.attempts ?? ''), 10),
      onErrors: Array.isArray(rawRetryPolicy.on_errors)
        ? (rawRetryPolicy.on_errors as string[])
        : (Array.isArray(rawRetryPolicy.onErrors) ? (rawRetryPolicy.onErrors as string[]) : []),
    }
    : null;
  const rawRoutingType = String(node.routing_type ?? node.routingType ?? '').trim().toLowerCase();
  const routingType: AiRoutingType | undefined = rawRoutingType === 'dynamic'
    ? 'dynamic'
    : (kind === 'ai' ? DEFAULT_AI_ROUTING_TYPE : undefined);
  const customHandlers = extractCustomHandlers(node);
  const rawCtx = (node.execution_context ?? node.executionContext ?? []) as Array<Record<string, unknown>>;
  const executionContext: ExecutionContextEntry[] = rawCtx.map((entry) => {
    if (!entry || typeof entry !== 'object') {
      return { type: 'artifact_ref', required: true, scope: 'run', path: '', transfer_mode: 'by_ref' };
    }
    return {
      ...entry,
      transfer_mode: (entry.transfer_mode as string) || 'by_ref',
      modifiable: kind === 'human_input'
        ? (typeof entry.modifiable === 'boolean' ? entry.modifiable : true)
        : entry.modifiable as boolean | undefined,
    };
  });
  const rawMutations = (node.expected_mutations ?? node.expectedMutations ?? []) as ArtifactEntry[];
  return {
    id: String(node.id ?? ''),
    title: String(node.title ?? ''),
    description: String(node.description ?? ''),
    nodeKind: kind as FlowNodeData['nodeKind'],
    type: kind as FlowNodeData['type'],
    executionContext,
    instruction: String(node.instruction ?? ''),
    model: (node.model as string | null | undefined) ?? '',
    retryPolicy,
    routingType,
    customHandlers,
    skillRefs: (node.skill_refs ?? node.skillRefs ?? []) as string[],
    subagentRefs: (node.subagent_refs ?? node.subagentRefs ?? []) as string[],
    mcpRefs: (node.mcp_refs ?? node.mcpRefs ?? []) as string[],
    allowedRoles: (node.allowed_roles ?? node.allowedRoles ?? []) as string[],
    responseSchema: node.response_schema ? JSON.stringify(node.response_schema, null, 2) : '',
    producedArtifacts,
    expectedMutations: rawMutations.map((mutation) => ({
      ...mutation,
      node_id: (mutation?.node_id ?? (mutation as Record<string, unknown>).nodeId ?? '') as string,
    })),
    onSuccess: extractHandlerTransition(node.on_success ?? node.onSuccess),
    onSuccessMaxLoopCount: extractHandlerMaxLoopCount(node.on_success ?? node.onSuccess),
    onFailure: extractHandlerTransition(node.on_failure ?? node.onFailure),
    onSubmit: extractHandlerTransition(node.on_submit ?? node.onSubmit),
    onApprove: extractHandlerTransition(node.on_approve ?? node.onApprove),
    onRework: onRework ?? { ...DEFAULT_REWORK },
    isStart: !!isStart,
    isTerminal: kind === 'terminal',
  };
}

function layoutEditorNodes(nodes: FlowGraphNode[], direction: EdgeDirection = 'TB'): FlowGraphNode[] {
  if (nodes.length === 0) {
    return nodes;
  }

  const nodesWithDirection = nodes.map((node) => ({
    ...node,
    data: {
      ...node.data,
      edgeDirection: direction,
    } as FlowNodeData,
  }));
  const edges = buildEdges(nodesWithDirection);
  const graph = new dagre.graphlib.Graph();
  graph.setDefaultEdgeLabel(() => ({}));
  graph.setGraph({ rankdir: direction, nodesep: 80, ranksep: 140 });
  nodesWithDirection.forEach((node) => {
    graph.setNode(node.id, { width: EDITOR_NODE_WIDTH, height: EDITOR_NODE_HEIGHT });
  });
  edges.forEach((edge) => {
    graph.setEdge(edge.source, edge.target);
  });
  dagre.layout(graph);

  const laidOutNodes = nodesWithDirection.map((node) => {
    const layout = graph.node(node.id) as { x: number; y: number };
    return {
      ...node,
      position: {
        x: Number(layout?.x ?? 0) - EDITOR_NODE_WIDTH / 2,
        y: Number(layout?.y ?? 0) - EDITOR_NODE_HEIGHT / 2,
      },
    };
  });

  return alignMainEdgeContinuations(laidOutNodes, edges, direction);
}

function layoutNodes(rawNodes: RawNode[], startNodeId: string, direction: EdgeDirection = 'TB'): FlowGraphNode[] {
  const nodes: FlowGraphNode[] = rawNodes.map((node, index) => ({
    id: String(node.id ?? `node-${index + 1}`),
    type: 'flowNode',
    position: { x: index * 220, y: 0 },
    data: {
      ...toNodeData(node, String(node.id ?? '') === startNodeId),
      edgeDirection: direction,
    },
  }));
  return layoutEditorNodes(nodes, direction);
}

export function relayoutEditorNodes(nodes: FlowGraphNode[], direction: EdgeDirection = 'TB'): FlowGraphNode[] {
  return layoutEditorNodes(nodes, direction);
}

export function parseFlowYaml(
  flowYaml: string | null | undefined,
  startNodeId: string,
  direction: EdgeDirection = 'TB',
): FlowGraphNode[] {
  if (!flowYaml) {
    return [];
  }
  try {
    const parsed = parseYaml(flowYaml) as { nodes?: RawNode[] } | null;
    const rawNodes = Array.isArray(parsed?.nodes) ? parsed!.nodes : [];
    return layoutNodes(rawNodes, startNodeId, direction);
  } catch {
    return [];
  }
}

export function parseFlowYamlWithMeta(
  yamlString: string,
  direction: EdgeDirection = 'TB',
): { meta: Record<string, unknown>; nodes: FlowGraphNode[] } | null {
  const parsed = parseYaml(yamlString) as Record<string, unknown> | null;
  if (!parsed || typeof parsed !== 'object') {
    return null;
  }
  const rawNodes = Array.isArray(parsed.nodes) ? (parsed.nodes as RawNode[]) : [];
  const startNodeId = (parsed.start_node_id ?? '') as string;
  return {
    meta: parsed,
    nodes: layoutNodes(rawNodes, startNodeId, direction),
  };
}

// --- YAML offset → node id: для click-in-YAML → выделение ноды на графе ---
// Порт 1:1 из frontend/src/utils/flowSerializer.js:355-399. Используется
// handleYamlEditorMount в FlowEditorPage для onDidChangeCursorPosition.

type YamlRange = readonly [number, number, number] | readonly [number, number] | number[] | null;

function getYamlRange(node: unknown): YamlRange {
  if (node && typeof node === 'object' && 'range' in node) {
    const raw = (node as { range: unknown }).range;
    return (Array.isArray(raw) ? raw : null) as YamlRange;
  }
  return null;
}

function includesYamlOffset(range: YamlRange, offset: number): boolean {
  if (!Array.isArray(range) || !Number.isInteger(offset)) {
    return false;
  }
  const start = range[0];
  const end = range[2] ?? range[1];
  return (
    typeof start === 'number'
    && Number.isInteger(start)
    && typeof end === 'number'
    && Number.isInteger(end)
    && offset >= start
    && offset < end
  );
}

function getMapScalarValue(mapNode: unknown, keyName: string): string | null {
  if (!isMap(mapNode)) {
    return null;
  }
  const pair = mapNode.items.find((item) => (item as { key?: { value?: unknown } })?.key?.value === keyName);
  const value = (pair as { value?: unknown } | undefined)?.value;
  if (!isScalar(value)) {
    return null;
  }
  const scalarValue = (value as { value?: unknown }).value;
  return scalarValue == null ? null : String(scalarValue);
}

/**
 * По смещению (offset) в YAML-тексте возвращает id ноды, в которой находится курсор.
 * Используется для click-in-YAML-editor → select-node-on-graph.
 * Возвращает null, если offset вне блоков nodes или YAML некорректен.
 */
export function findFlowYamlNodeIdAtOffset(yamlString: string, offset: number): string | null {
  if (!yamlString || !Number.isInteger(offset) || offset < 0) {
    return null;
  }
  let doc;
  try {
    doc = parseDocument(yamlString, { keepSourceTokens: true });
  } catch {
    return null;
  }
  if (doc.errors.length > 0 || !isMap(doc.contents)) {
    return null;
  }

  const nodesPair = doc.contents.items.find((item) => (item as { key?: { value?: unknown } })?.key?.value === 'nodes');
  const nodesSeq = (nodesPair as { value?: unknown } | undefined)?.value;
  if (!isSeq(nodesSeq) || !includesYamlOffset(getYamlRange(nodesSeq), offset)) {
    return null;
  }

  const nodeItem = nodesSeq.items.find((item) => isMap(item) && includesYamlOffset(getYamlRange(item), offset));
  return getMapScalarValue(nodeItem, 'id');
}
