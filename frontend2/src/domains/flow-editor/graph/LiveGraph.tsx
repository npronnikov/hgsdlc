/**
 * LiveGraph — flow-graph рендерер активного run (ReactFlow + graph-компоненты flow-editor).
 * Порт 1:1 из frontend/src/components/run/LiveGraph.jsx (156 строк). Перенесён из
 * runtime/run-detail в flow-editor/graph (LiveGraph — это flow-graph компонент).
 *
 * Отображает flow_snapshot активного run с обновлением статусов узлов на основе
 * nodeExecutions. Авто-fit + авто-центрирование на активной ноде.
 *
 * graph-компоненты (FlowNode/FlowEdge/FlowDirectionToggle) — intra-graph (./);
 * lib/buildFlowLayout — через витрину @domains/flow-editor/lib. DOM/className контракт 1:1 с v1.
 *
 * LiveGraph — flow-graph рендерер, лежит в flow-editor/graph; потребители
 * (benchmark/lab, runtime/run-launch, flow-editor/debug) тянут его через витрину
 * @domains/flow-editor/graph.
 *
 * Props (LiveGraphProps) определены структурно — без ссылки на runtime-типы
 * (AnyRecord/NodeExecutionLike), чтобы flow-editor/graph не заводил ребро в runtime.
 * nodeExecutions используется ровно по 4 полям (node_id/started_at/status/error_code),
 * что отражено во внутреннем NodeExecutionLikeInternal.
 */

import { memo, useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Background, Controls, ReactFlow, ReactFlowProvider, useReactFlow } from 'reactflow';
import 'reactflow/dist/style.css';

import { FlowDirectionToggle } from './FlowDirectionToggle';
import { nodeTypes } from './FlowNode';
import { edgeTypes } from './FlowEdge';
import {
  buildFlowLayout,
  type FlowGraphNode,
  type FlowSnapshot,
} from '@domains/flow-editor/lib';

/** Props LiveGraph — структурно, без зависимости от runtime-типов (см. шапочный комментарий). */
export interface LiveGraphProps {
  flowSnapshot: Record<string, unknown> | null | undefined;
  nodeExecutions?: ReadonlyArray<{
    node_id: string;
    started_at: string;
    status?: string | null;
    error_code?: string | null;
  }> | null;
  activeNodeId?: string | null;
  isActive?: boolean;
  onNodeClick?: (node: { id: string; data?: Record<string, unknown> }) => void;
  initialDirection?: 'LR' | 'TB';
  allowDirectionToggle?: boolean;
}

interface NodeExecutionLikeInternal {
  node_id: string;
  started_at: string;
  status?: string | null;
  error_code?: string | null;
}

function buildLatestStatusByNodeId(
  nodeExecutions: NodeExecutionLikeInternal[] | null | undefined,
): Record<string, NodeExecutionLikeInternal> {
  const latestByNodeId: Record<string, NodeExecutionLikeInternal> = {};
  for (const exec of nodeExecutions || []) {
    const prev = latestByNodeId[exec.node_id];
    if (!prev || new Date(exec.started_at) > new Date(prev.started_at)) {
      latestByNodeId[exec.node_id] = exec;
    }
  }
  return latestByNodeId;
}

function enrichNodesWithStatus(
  rfNodes: FlowGraphNode[],
  latestByNodeId: Record<string, NodeExecutionLikeInternal>,
): FlowGraphNode[] {
  if (!latestByNodeId || Object.keys(latestByNodeId).length === 0) return rfNodes;

  return rfNodes.map((node) => {
    const exec = latestByNodeId[node.id];
    return {
      ...node,
      data: {
        ...node.data,
        runStatus: (exec?.status ?? undefined) as never,
        errorCode: (exec?.error_code ?? undefined) as never,
      },
    };
  });
}

type LiveGraphDirection = 'LR' | 'TB';

function LiveGraphCanvas({
  flowSnapshot,
  nodeExecutions,
  activeNodeId,
  isActive,
  onNodeClick,
  direction,
}: LiveGraphProps & { direction: LiveGraphDirection }): JSX.Element {
  const { fitView, setCenter } = useReactFlow();
  const prevActiveRef = useRef<string | null>(null);

  const { nodes: baseNodes, edges } = useMemo(
    () => buildFlowLayout(flowSnapshot as FlowSnapshot | null | undefined, direction),
    [flowSnapshot, direction],
  );

  const latestStatusByNodeId = useMemo(
    () => buildLatestStatusByNodeId(nodeExecutions as NodeExecutionLikeInternal[] | null | undefined),
    [nodeExecutions],
  );

  // Stable signature so `nodes` keeps the same identity across polls when no
  // node status/error actually changed -> ReactFlow skips a full re-render.
  const statusSignature = useMemo(
    () =>
      Object.entries(latestStatusByNodeId)
        .map(([id, exec]) => `${id}:${exec?.status ?? ''}:${exec?.error_code ?? ''}`)
        .sort()
        .join('|'),
    [latestStatusByNodeId],
  );

  const nodes = useMemo<FlowGraphNode[]>(
    () => enrichNodesWithStatus(baseNodes, latestStatusByNodeId),
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [baseNodes, statusSignature],
  );

  useEffect(() => {
    if (activeNodeId && activeNodeId !== prevActiveRef.current) {
      prevActiveRef.current = activeNodeId;
      const node = nodes.find((n) => n.id === activeNodeId);
      if (node) {
        const timer = setTimeout(() => {
          setCenter(node.position.x + 110, node.position.y + 45, { zoom: 1.2, duration: 400 });
        }, 50);
        return () => clearTimeout(timer);
      }
    }
    return undefined;
  }, [activeNodeId, nodes, setCenter]);

  useEffect(() => {
    if (!isActive && nodes.length > 0) {
      const timer = setTimeout(() => fitView({ duration: 400, padding: 0.15 }), 100);
      return () => clearTimeout(timer);
    }
    return undefined;
  }, [isActive, fitView, nodes.length]);

  const handleNodeClick = useCallback(
    (_event: unknown, node: { id: string; data?: Record<string, unknown> }) => {
      if (onNodeClick) onNodeClick(node);
    },
    [onNodeClick],
  );

  return (
    <ReactFlow
      nodes={nodes}
      edges={edges}
      edgeTypes={edgeTypes}
      nodeTypes={nodeTypes}
      onNodeClick={handleNodeClick}
      fitView
      fitViewOptions={{ padding: 0.15 }}
      nodesDraggable={false}
      nodesConnectable={false}
      elementsSelectable
    >
      <Background />
      <Controls showInteractive={false} />
    </ReactFlow>
  );
}

function LiveGraphImpl({
  flowSnapshot,
  nodeExecutions,
  activeNodeId,
  isActive,
  onNodeClick,
  initialDirection = 'LR',
  allowDirectionToggle = true,
}: LiveGraphProps): JSX.Element {
  const [direction, setDirection] = useState<LiveGraphDirection>(initialDirection ?? 'LR');

  useEffect(() => {
    setDirection(initialDirection ?? 'LR');
  }, [initialDirection]);

  return (
    <div style={{ position: 'relative', width: '100%', height: '100%' }}>
      {allowDirectionToggle && (
        <div style={{ position: 'absolute', top: 8, right: 8, zIndex: 10 }}>
          <FlowDirectionToggle direction={direction} onChange={setDirection} />
        </div>
      )}
      <ReactFlowProvider>
        <LiveGraphCanvas
          flowSnapshot={flowSnapshot}
          nodeExecutions={nodeExecutions}
          activeNodeId={activeNodeId}
          isActive={isActive}
          onNodeClick={onNodeClick}
          direction={direction}
        />
      </ReactFlowProvider>
    </div>
  );
}

// memo: при ре-рендере RunDetailView по другим причинам (resize info-панели,
// выбор ноды, fullscreen) тяжёлый ReactFlow-граф не перерисовывается, если
// пропсы (flowSnapshot/nodeExecutions — стабильны после skip-unchanged поллинга,
// onNodeClick — useCallback) не изменились.
export const LiveGraph = memo(LiveGraphImpl);
