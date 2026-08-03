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

const LOOP_SPAN_MIN = 88;
const LOOP_SPAN_MAX = 164;
const LOOP_DISTANCE_FACTOR = 0.18;
const LOOP_APPROACH_OFFSET = 28;
const LOOP_PARALLEL_GAP = 32;
const VERTICAL_LOOP_EXTRA_OUTSET = 72;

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
  const isVerticalFlow = sourcePosition === Position.Bottom && targetPosition === Position.Top;
  const isBackwardEdge = isVerticalFlow ? sourceY > targetY : sourceX > targetX;
  const edgeData = (data ?? {}) as { loopBackEdgeIndex?: number; parallelEdgeIndex?: number; label?: string };
  const loopBackEdgeIndex = edgeData.loopBackEdgeIndex ?? edgeData.parallelEdgeIndex;
  const edgeGeometry = isBackwardEdge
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

  return (
    <>
      <BaseEdge id={id} markerEnd={markerEnd} path={edgeGeometry.path} style={style} />
      {edgeLabel ? (
        <EdgeLabelRenderer>
          <div
            className="nodrag nopan flow-edge-label"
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
