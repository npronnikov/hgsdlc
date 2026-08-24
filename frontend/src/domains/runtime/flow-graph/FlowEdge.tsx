/**
 * ReactFlow-edge для flow-графа: smoothstep + петли для backward-рёбер.
 * Порт 1:1 из frontend/src/components/flow/FlowEdge.jsx + edgeTypes + buildLoopBackPath.
 */

import {
  BaseEdge,
  EdgeLabelRenderer,
  getSmoothStepPath,
  Position,
  type EdgeProps,
} from 'reactflow';

interface BuildLoopBackPathArgs {
  sourceX: number;
  sourceY: number;
  targetX: number;
  targetY: number;
  isVerticalFlow: boolean;
  parallelEdgeIndex?: number;
}

interface NodeBounds {
  x: number;
  y: number;
  width: number;
  height: number;
}

interface BuildReworkAvoidancePathArgs extends BuildLoopBackPathArgs {
  nodeBounds?: NodeBounds[];
  reworkSide?: 'left' | 'right' | 'top' | 'bottom';
}

const LOOP_SPAN_MIN = 88;
const LOOP_SPAN_MAX = 164;
const LOOP_DISTANCE_FACTOR = 0.18;
const LOOP_APPROACH_OFFSET = 28;
const LOOP_PARALLEL_GAP = 32;
const VERTICAL_LOOP_EXTRA_OUTSET = 72;
const REWORK_CORRIDOR_GAP = 64;
const REWORK_LANE_PARALLEL_GAP = 36;

function toMarkerId(edgeId: string): string {
  return `flow-edge-marker-${edgeId.replace(/[^a-zA-Z0-9_-]/g, '-')}`;
}

function getGraphBounds(nodeBounds: NodeBounds[] | undefined): {
  minX: number;
  minY: number;
  maxX: number;
  maxY: number;
} | null {
  if (!nodeBounds || nodeBounds.length === 0) {
    return null;
  }

  return nodeBounds.reduce(
    (acc, node) => ({
      minX: Math.min(acc.minX, node.x),
      minY: Math.min(acc.minY, node.y),
      maxX: Math.max(acc.maxX, node.x + node.width),
      maxY: Math.max(acc.maxY, node.y + node.height),
    }),
    {
      minX: Number.POSITIVE_INFINITY,
      minY: Number.POSITIVE_INFINITY,
      maxX: Number.NEGATIVE_INFINITY,
      maxY: Number.NEGATIVE_INFINITY,
    },
  );
}

function rangesIntersect(aStart: number, aEnd: number, bStart: number, bEnd: number): boolean {
  return aStart <= bEnd && bStart <= aEnd;
}

function getVerticalCorridorLeftBound(
  nodeBounds: NodeBounds[],
  sourceY: number,
  targetY: number,
  fallbackLeft: number,
): number {
  const minY = Math.min(sourceY, targetY) - LOOP_APPROACH_OFFSET;
  const maxY = Math.max(sourceY, targetY) + LOOP_APPROACH_OFFSET;
  const relevantBounds = nodeBounds.filter((node) => rangesIntersect(node.y, node.y + node.height, minY, maxY));
  if (relevantBounds.length === 0) {
    return fallbackLeft;
  }
  return Math.min(...relevantBounds.map((node) => node.x));
}

function getVerticalCorridorRightBound(
  nodeBounds: NodeBounds[],
  sourceY: number,
  targetY: number,
  fallbackRight: number,
): number {
  const minY = Math.min(sourceY, targetY) - LOOP_APPROACH_OFFSET;
  const maxY = Math.max(sourceY, targetY) + LOOP_APPROACH_OFFSET;
  const relevantBounds = nodeBounds.filter((node) => rangesIntersect(node.y, node.y + node.height, minY, maxY));
  if (relevantBounds.length === 0) {
    return fallbackRight;
  }
  return Math.max(...relevantBounds.map((node) => node.x + node.width));
}

function getHorizontalCorridorTopBound(
  nodeBounds: NodeBounds[],
  sourceX: number,
  targetX: number,
  fallbackTop: number,
): number {
  const minX = Math.min(sourceX, targetX) - LOOP_APPROACH_OFFSET;
  const maxX = Math.max(sourceX, targetX) + LOOP_APPROACH_OFFSET;
  const relevantBounds = nodeBounds.filter((node) => rangesIntersect(node.x, node.x + node.width, minX, maxX));
  if (relevantBounds.length === 0) {
    return fallbackTop;
  }
  return Math.min(...relevantBounds.map((node) => node.y));
}

function getHorizontalCorridorBottomBound(
  nodeBounds: NodeBounds[],
  sourceX: number,
  targetX: number,
  fallbackBottom: number,
): number {
  const minX = Math.min(sourceX, targetX) - LOOP_APPROACH_OFFSET;
  const maxX = Math.max(sourceX, targetX) + LOOP_APPROACH_OFFSET;
  const relevantBounds = nodeBounds.filter((node) => rangesIntersect(node.x, node.x + node.width, minX, maxX));
  if (relevantBounds.length === 0) {
    return fallbackBottom;
  }
  return Math.max(...relevantBounds.map((node) => node.y + node.height));
}

export function buildLoopBackPath({
  sourceX,
  sourceY,
  targetX,
  targetY,
  isVerticalFlow,
  parallelEdgeIndex = 0,
}: BuildLoopBackPathArgs): { path: string; labelX: number; labelY: number } {
  const parallelOffset = Math.max(0, parallelEdgeIndex) * LOOP_PARALLEL_GAP;

  if (isVerticalFlow) {
    const loopSpan = Math.min(
      LOOP_SPAN_MAX,
      Math.max(LOOP_SPAN_MIN, Math.abs(sourceY - targetY) * LOOP_DISTANCE_FACTOR),
    );
    const outerX = Math.max(sourceX, targetX) + loopSpan + VERTICAL_LOOP_EXTRA_OUTSET + parallelOffset;
    const approachY = targetY - LOOP_APPROACH_OFFSET;
    return {
      path: `M ${sourceX},${sourceY} L ${outerX},${sourceY} L ${outerX},${approachY} L ${targetX},${approachY} L ${targetX},${targetY}`,
      labelX: outerX + 14,
      labelY: (sourceY + approachY) / 2,
    };
  }

  const loopSpan = Math.min(
    LOOP_SPAN_MAX,
    Math.max(LOOP_SPAN_MIN, Math.abs(sourceX - targetX) * LOOP_DISTANCE_FACTOR),
  );
  const outerY = Math.max(sourceY, targetY) + loopSpan + parallelOffset;
  const approachX = targetX - LOOP_APPROACH_OFFSET;
  return {
    path: `M ${sourceX},${sourceY} L ${sourceX},${outerY} L ${approachX},${outerY} L ${approachX},${targetY} L ${targetX},${targetY}`,
    labelX: (sourceX + approachX) / 2,
    labelY: outerY,
  };
}

export function buildReworkAvoidancePath({
  sourceX,
  sourceY,
  targetX,
  targetY,
  isVerticalFlow,
  parallelEdgeIndex = 0,
  nodeBounds,
  reworkSide,
}: BuildReworkAvoidancePathArgs): { path: string; labelX: number; labelY: number } {
  const bounds = getGraphBounds(nodeBounds);
  if (!bounds) {
    return buildLoopBackPath({
      sourceX,
      sourceY,
      targetX,
      targetY,
      isVerticalFlow,
      parallelEdgeIndex,
    });
  }

  const parallelOffset = Math.max(0, parallelEdgeIndex) * REWORK_LANE_PARALLEL_GAP;

  if (isVerticalFlow) {
    const side = reworkSide === 'right' ? 'right' : 'left';
    const corridorEdge = side === 'right'
      ? getVerticalCorridorRightBound(nodeBounds ?? [], sourceY, targetY, Math.max(sourceX, targetX))
      : getVerticalCorridorLeftBound(nodeBounds ?? [], sourceY, targetY, Math.min(sourceX, targetX));
    const outerX = side === 'right'
      ? corridorEdge + REWORK_CORRIDOR_GAP + parallelOffset
      : corridorEdge - REWORK_CORRIDOR_GAP - parallelOffset;
    return {
      path: `M ${sourceX},${sourceY} L ${outerX},${sourceY} L ${outerX},${targetY} L ${targetX},${targetY}`,
      labelX: side === 'right' ? outerX + 14 : outerX - 14,
      labelY: (sourceY + targetY) / 2,
    };
  }

  const side = reworkSide === 'top' ? 'top' : 'bottom';
  const corridorEdge = side === 'top'
    ? getHorizontalCorridorTopBound(nodeBounds ?? [], sourceX, targetX, bounds.minY)
    : getHorizontalCorridorBottomBound(nodeBounds ?? [], sourceX, targetX, bounds.maxY);
  const outerY = side === 'top'
    ? corridorEdge - REWORK_CORRIDOR_GAP - parallelOffset
    : corridorEdge + REWORK_CORRIDOR_GAP + parallelOffset;
  return {
    path: `M ${sourceX},${sourceY} L ${sourceX},${outerY} L ${targetX},${outerY} L ${targetX},${targetY}`,
    labelX: (sourceX + targetX) / 2,
    labelY: outerY,
  };
}

export function FlowEdge({
  data,
  id,
  label,
  markerEnd,
  sourcePosition,
  sourceX,
  sourceY,
  style,
  targetPosition,
  targetX,
  targetY,
}: EdgeProps): JSX.Element {
  const edgeData = (data ?? {}) as {
    avoidNodeOverlap?: boolean;
    existingConnectionTooltip?: string;
    label?: string;
    loopBackEdgeIndex?: number;
    nodeBounds?: NodeBounds[];
    parallelEdgeIndex?: number;
    reworkLaneIndex?: number;
    routeType?: string;
  };
  const shouldAvoidReworkNodes = (
    edgeData.routeType === 'rework'
    || edgeData.routeType === 'custom'
  ) && edgeData.avoidNodeOverlap;
  const isReworkEdge = edgeData.routeType === 'rework';
  const isVerticalFlow = shouldAvoidReworkNodes
    ? (
      (sourcePosition === Position.Right && targetPosition === Position.Right)
      || (sourcePosition === Position.Left && targetPosition === Position.Left)
    )
    : sourcePosition === Position.Bottom && targetPosition === Position.Top;
  const isBackwardEdge = isVerticalFlow ? sourceY > targetY : sourceX > targetX;
  const loopBackEdgeIndex = edgeData.loopBackEdgeIndex ?? edgeData.parallelEdgeIndex;
  const reworkLaneIndex = edgeData.reworkLaneIndex ?? edgeData.parallelEdgeIndex;
  const reworkSide = isVerticalFlow
    ? (sourcePosition === Position.Right && targetPosition === Position.Right ? 'right' : 'left')
    : (sourcePosition === Position.Top && targetPosition === Position.Top ? 'top' : 'bottom');
  const edgeGeometry = shouldAvoidReworkNodes
    ? buildReworkAvoidancePath({
      sourceX,
      sourceY,
      targetX,
      targetY,
      isVerticalFlow,
      parallelEdgeIndex: reworkLaneIndex,
      nodeBounds: edgeData.nodeBounds,
      reworkSide,
    })
    : isBackwardEdge
    ? buildLoopBackPath({
      sourceX,
      sourceY,
      targetX,
      targetY,
      isVerticalFlow,
      parallelEdgeIndex: loopBackEdgeIndex,
    })
    : (() => {
      const [path, labelPosX, labelPosY] = getSmoothStepPath({
        sourceX,
        sourceY,
        sourcePosition,
        targetX,
        targetY,
        targetPosition,
        borderRadius: 0,
        offset: 24,
      });
      return { path, labelX: labelPosX, labelY: labelPosY };
    })();
  const edgeLabel = edgeData.label ?? label ?? '';
  const existingConnectionTooltip = typeof edgeData.existingConnectionTooltip === 'string'
    ? edgeData.existingConnectionTooltip
    : undefined;
  const reworkMarkerId = toMarkerId(id);
  const resolvedMarkerEnd = isReworkEdge ? `url(#${reworkMarkerId})` : markerEnd;

  return (
    <>
      {isReworkEdge ? (
        <defs>
          <marker
            id={reworkMarkerId}
            data-testid={reworkMarkerId}
            markerHeight="8"
            markerUnits="userSpaceOnUse"
            markerWidth="8"
            orient="auto"
            refX="7"
            refY="4"
            viewBox="0 0 8 8"
          >
            <path
              d="M 0 0 L 8 4 L 0 8 z"
              style={{ fill: 'var(--danger)', stroke: 'var(--danger)', strokeDasharray: 'none' }}
            />
          </marker>
        </defs>
      ) : null}
      {existingConnectionTooltip ? <title>{existingConnectionTooltip}</title> : null}
      <BaseEdge id={id} markerEnd={resolvedMarkerEnd} path={edgeGeometry.path} style={style} />
      {edgeLabel ? (
        <EdgeLabelRenderer>
          <div
            className="nodrag nopan flow-edge-label"
            title={existingConnectionTooltip}
            style={{
              position: 'absolute',
              transform: `translate(-50%, -50%) translate(${edgeGeometry.labelX}px, ${edgeGeometry.labelY}px)`,
            }}
          >
            {edgeLabel}
          </div>
        </EdgeLabelRenderer>
      ) : null}
    </>
  );
}

export const edgeTypes = { flowEdge: FlowEdge };
