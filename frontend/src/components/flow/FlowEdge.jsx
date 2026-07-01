import {
  BaseEdge,
  EdgeLabelRenderer,
  getBezierPath,
  Position,
} from 'reactflow';

function cubicBezierPoint(p0, p1, p2, p3, t) {
  const mt = 1 - t;
  const mt2 = mt * mt;
  const t2 = t * t;
  return (mt2 * mt * p0)
    + (3 * mt2 * t * p1)
    + (3 * mt * t2 * p2)
    + (t2 * t * p3);
}

function buildLoopBackPath({
  sourceX,
  sourceY,
  targetX,
  targetY,
  isVerticalFlow,
}) {
  if (isVerticalFlow) {
    const controlX = Math.max(sourceX, targetX) + Math.max(96, Math.abs(sourceY - targetY) * 0.4);
    const t = 0.42;
    return {
      path: `M ${sourceX},${sourceY} C ${controlX},${sourceY} ${controlX},${targetY} ${targetX},${targetY}`,
      labelX: cubicBezierPoint(sourceX, controlX, controlX, targetX, t),
      labelY: (sourceY + targetY) / 2,
    };
  }

  const controlY = Math.max(sourceY, targetY) + Math.max(88, Math.abs(sourceX - targetX) * 0.35);
  const t = 0.42;
  return {
    path: `M ${sourceX},${sourceY} C ${sourceX},${controlY} ${targetX},${controlY} ${targetX},${targetY}`,
    labelX: (sourceX + targetX) / 2,
    labelY: cubicBezierPoint(sourceY, controlY, controlY, targetY, t),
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
}) {
  const isVerticalFlow = sourcePosition === Position.Bottom && targetPosition === Position.Top;
  const isBackwardEdge = isVerticalFlow ? sourceY > targetY : sourceX > targetX;
  const edgeGeometry = isBackwardEdge
    ? buildLoopBackPath({
      sourceX,
      sourceY,
      targetX,
      targetY,
      isVerticalFlow,
    })
    : (() => {
      const [path, labelPosX, labelPosY] = getBezierPath({
        sourceX,
        sourceY,
        sourcePosition,
        targetX,
        targetY,
        targetPosition,
      });
      return { path, labelX: labelPosX, labelY: labelPosY };
    })();
  const edgeLabel = data?.label ?? label ?? '';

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
