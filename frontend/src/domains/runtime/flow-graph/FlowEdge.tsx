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

import { pointsToSvgPath, simplifyOrthogonalPoints } from '../lib/workflow-layout/geometry';
import type { Point, RoutedEdgeGeometry } from '../lib/workflow-layout/types';

interface BuildLoopBackPathArgs {
  sourceX: number;
  sourceY: number;
  targetX: number;
  targetY: number;
  isVerticalFlow: boolean;
  parallelEdgeIndex?: number;
}

const LOOP_SPAN_MIN = 88;
const LOOP_SPAN_MAX = 164;
const LOOP_DISTANCE_FACTOR = 0.18;
const LOOP_APPROACH_OFFSET = 28;
const LOOP_PARALLEL_GAP = 32;
const VERTICAL_LOOP_EXTRA_OUTSET = 72;
const FIXED_HANDLE_RADIUS = 4;

function toMarkerId(edgeId: string): string {
  return `flow-edge-marker-${edgeId.replace(/[^a-zA-Z0-9_-]/g, '-')}`;
}

function snapGeometryToHandles(
  points: Point[],
  source: Point,
  target: Point,
  sourcePosition: Position,
  targetPosition: Position,
): Point[] {
  if (points.length < 2) {
    return points;
  }
  if (points.length === 2) {
    const vertical = sourcePosition === Position.Top || sourcePosition === Position.Bottom;
    const middle = vertical
      ? (source.y + target.y) / 2
      : (source.x + target.x) / 2;
    return simplifyOrthogonalPoints(vertical
      ? [source, { x: source.x, y: middle }, { x: target.x, y: middle }, target]
      : [source, { x: middle, y: source.y }, { x: middle, y: target.y }, target]);
  }

  const snapped = points.map((point) => ({ ...point }));
  snapped[0] = source;
  snapped[snapped.length - 1] = target;
  const second = snapped[1]!;
  snapped[1] = sourcePosition === Position.Top || sourcePosition === Position.Bottom
    ? { ...second, x: source.x }
    : { ...second, y: source.y };
  const penultimateIndex = snapped.length - 2;
  const penultimate = snapped[penultimateIndex]!;
  snapped[penultimateIndex] = targetPosition === Position.Top || targetPosition === Position.Bottom
    ? { ...penultimate, x: target.x }
    : { ...penultimate, y: target.y };
  return simplifyOrthogonalPoints(snapped);
}

function geometryLabelPosition(points: Point[]): Point | undefined {
  const segments = points.slice(1).map((end, index) => {
    const start = points[index]!;
    return {
      start,
      end,
      horizontal: start.y === end.y,
      length: Math.abs(end.x - start.x) + Math.abs(end.y - start.y),
      order: index,
    };
  });
  const segment = segments.sort((left, right) => (
    Number(right.horizontal) - Number(left.horizontal)
    || right.length - left.length
    || left.order - right.order
  ))[0];
  if (!segment) {
    return undefined;
  }
  return segment.horizontal
    ? { x: (segment.start.x + segment.end.x) / 2, y: segment.start.y - 14 }
    : { x: segment.start.x + 14, y: (segment.start.y + segment.end.y) / 2 };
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
    existingConnectionTooltip?: string;
    edgeDirection?: 'LR' | 'TB';
    geometry?: RoutedEdgeGeometry;
    isBackward?: boolean;
    label?: string;
    loopBackEdgeIndex?: number;
    parallelEdgeIndex?: number;
    routeType?: string;
    routingKind?: string;
  };
  const isReworkEdge = edgeData.routeType === 'rework';
  const usesSameVerticalSide = (
    (sourcePosition === Position.Right && targetPosition === Position.Right)
    || (sourcePosition === Position.Left && targetPosition === Position.Left)
  );
  const usesSameHorizontalSide = (
    (sourcePosition === Position.Top && targetPosition === Position.Top)
    || (sourcePosition === Position.Bottom && targetPosition === Position.Bottom)
  );
  const isVerticalFlow = edgeData.edgeDirection
    ? edgeData.edgeDirection !== 'LR'
    : usesSameVerticalSide
      ? true
      : usesSameHorizontalSide
        ? false
        : sourcePosition === Position.Bottom && targetPosition === Position.Top;
  const isBackwardEdge = edgeData.isBackward
    ?? (isVerticalFlow ? sourceY > targetY : sourceX > targetX);
  const loopBackEdgeIndex = edgeData.loopBackEdgeIndex ?? edgeData.parallelEdgeIndex;
  const firstGeometryPoint = edgeData.geometry?.points[0];
  const secondGeometryPoint = edgeData.geometry?.points[1];
  const lastGeometryPoint = edgeData.geometry?.points.at(-1);
  const geometryWithinEndpointTolerance = firstGeometryPoint && lastGeometryPoint
    && Math.abs(firstGeometryPoint.x - sourceX) <= FIXED_HANDLE_RADIUS
    && Math.abs(firstGeometryPoint.y - sourceY) <= FIXED_HANDLE_RADIUS
    && Math.abs(lastGeometryPoint.x - targetX) <= FIXED_HANDLE_RADIUS
    && Math.abs(lastGeometryPoint.y - targetY) <= FIXED_HANDLE_RADIUS;
  const snappedGeometryPoints = firstGeometryPoint && secondGeometryPoint
    && lastGeometryPoint
    ? snapGeometryToHandles(
        edgeData.geometry!.points,
        { x: sourceX, y: sourceY },
        { x: targetX, y: targetY },
        sourcePosition,
        targetPosition,
      )
    : undefined;
  const renderedGeometryPoints = snappedGeometryPoints;
  const snappedLabelPosition = snappedGeometryPoints
    ? geometryLabelPosition(snappedGeometryPoints)
    : undefined;
  const precomputedGeometry = renderedGeometryPoints && renderedGeometryPoints.length >= 2
    ? {
      path: pointsToSvgPath(renderedGeometryPoints),
      labelX: (geometryWithinEndpointTolerance
        ? edgeData.geometry?.labelPosition?.x
        : snappedLabelPosition?.x)
        ?? (renderedGeometryPoints[0]!.x + renderedGeometryPoints[1]!.x) / 2,
      labelY: (geometryWithinEndpointTolerance
        ? edgeData.geometry?.labelPosition?.y
        : snappedLabelPosition?.y)
        ?? (renderedGeometryPoints[0]!.y + renderedGeometryPoints[1]!.y) / 2,
    }
    : null;
  const edgeGeometry = precomputedGeometry ?? (isBackwardEdge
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
      })());
  const edgeLabel = edgeData.label ?? label ?? '';
  const isTimeoutEdge = edgeData.routeType === 'custom' && edgeLabel === 'on_timeout';
  const existingConnectionTooltip = typeof edgeData.existingConnectionTooltip === 'string'
    ? edgeData.existingConnectionTooltip
    : undefined;
  const fixedMarkerId = toMarkerId(id);
  const fixedMarkerColor = isReworkEdge
    ? 'var(--danger)'
    : isTimeoutEdge ? 'var(--text-muted)' : null;
  const resolvedMarkerEnd = fixedMarkerColor ? `url(#${fixedMarkerId})` : markerEnd;

  return (
    <>
      {fixedMarkerColor ? (
        <defs>
          <marker
            id={fixedMarkerId}
            data-testid={fixedMarkerId}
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
              style={{
                fill: fixedMarkerColor,
                stroke: fixedMarkerColor,
                strokeDasharray: 'none',
                strokeWidth: 2.5,
              }}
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
              pointerEvents: existingConnectionTooltip ? 'all' : undefined,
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
