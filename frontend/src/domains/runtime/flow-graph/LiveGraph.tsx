/**
 * LiveGraph — flow-graph рендерер активного run (ReactFlow + graph-компоненты flow-graph).
 * Порт 1:1 из frontend/src/components/run/LiveGraph.jsx (156 строк). Перенесён из
 * runtime/run-detail в runtime/flow-graph (LiveGraph — это flow-graph компонент).
 *
 * Отображает flow_snapshot активного run с обновлением статусов узлов на основе
 * nodeExecutions. Авто-fit + авто-центрирование на активной ноде.
 *
 * graph-компоненты (FlowNode/FlowEdge/FlowDirectionToggle) — intra-graph (./);
 * lib/shared ELK layout — через витрину @domains/runtime/lib. DOM/className контракт 1:1 с v1.
 *
 * LiveGraph — flow-graph рендерер, лежит в runtime/flow-graph; потребители
 * (runtime/run-launch, runtime/flow-debug) тянут его через витрину
 * @domains/runtime/flow-graph.
 *
 * Props (LiveGraphProps) определены структурно — без ссылки на типы фич runtime
 * (AnyRecord/NodeExecutionLike), чтобы flow-graph не зависел от run-detail.
 * nodeExecutions используется ровно по 4 полям (node_id/started_at/status/error_code),
 * что отражено во внутреннем NodeExecutionLikeInternal.
 */

import {
  memo,
  useCallback,
  useEffect,
  useLayoutEffect,
  useMemo,
  useRef,
  useState,
} from 'react';
import {
  Background,
  Controls,
  ReactFlow,
  ReactFlowProvider,
  useReactFlow,
  useStore,
  useUpdateNodeInternals,
} from 'reactflow';
import 'reactflow/dist/style.css';

import { GroupedLiveGraph } from './GroupedLiveGraph';
import { readFlowGroups } from '../lib/flowGroups';
import { FlowDirectionToggle } from './FlowDirectionToggle';
import { nodeTypes } from './FlowNode';
import { edgeTypes } from './FlowEdge';
import {
  buildFlowGraphSeed,
  buildFlowLayoutSignature,
  buildFlowStructureSignature,
  finalizeFlowGraphLayout,
  runFlowGraphElkLayout,
  logWorkflowLayoutDebug,
  type FlowGraphEdge,
  type FlowGraphNode,
  type FlowSnapshot,
} from '@domains/runtime/lib';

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
  runStatus?: string | null;
  graphIdentity?: string;
  selectedNodeId?: string | null;
  focusRequest?: { nodeId: string; requestId: number } | null;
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

function mergeSeedDataIntoCompletedLayout(
  seedNodes: FlowGraphNode[],
  completedNodes: FlowGraphNode[],
): FlowGraphNode[] {
  const completedNodesById = new Map(completedNodes.map((node) => [node.id, node]));
  return seedNodes.map((seedNode) => {
    const completedNode = completedNodesById.get(seedNode.id);
    if (!completedNode) {
      return seedNode;
    }
    return {
      ...seedNode,
      position: { ...completedNode.position },
      data: {
        ...seedNode.data,
        edgeDirection: completedNode.data?.edgeDirection ?? seedNode.data?.edgeDirection,
        handleRouteTypes: completedNode.data?.handleRouteTypes ?? seedNode.data?.handleRouteTypes,
        workflowRank: completedNode.data?.workflowRank ?? seedNode.data?.workflowRank,
      },
    };
  });
}

type LiveGraphDirection = 'LR' | 'TB';

function LiveGraphCanvas({
  flowSnapshot,
  nodeExecutions,
  activeNodeId,
  selectedNodeId,
  focusRequest,
  isActive,
  onNodeClick,
  direction,
}: LiveGraphProps & { direction: LiveGraphDirection }): JSX.Element {
  const { fitView, setCenter, viewportInitialized } = useReactFlow();
  const updateNodeInternals = useUpdateNodeInternals();
  const centeredActiveLayoutKeyRef = useRef('');
  const fittedLayoutKeyRef = useRef('');
  const manualFocusRef = useRef<{
    nodeId: string;
    requestId: number;
    activeNodeId: string | null | undefined;
    revision: number;
    released: boolean;
    missing: boolean;
  } | null>(null);
  const layoutRequestRef = useRef(0);
  const currentLayoutKeyRef = useRef('');
  const routingFinalizeTokenRef = useRef('');
  const [layout, setLayout] = useState<{
    nodes: FlowGraphNode[];
    edges: FlowGraphEdge[];
    layoutKey: string;
    routingSignature: string;
    revision: number;
  }>({ nodes: [], edges: [], layoutKey: '', routingSignature: '', revision: 0 });

  const snapshotNodes = useMemo(
    () => buildFlowGraphSeed(flowSnapshot as FlowSnapshot | null | undefined, direction),
    [flowSnapshot, direction],
  );
  const routingSignature = buildFlowStructureSignature(snapshotNodes);
  // A cloned polling payload may contain the same graph. Keep the topology
  // nodes stable so routing and handle annotation do not run again; current
  // presentation data is merged from snapshotNodes below.
  const seedNodesCacheRef = useRef<{
    direction: LiveGraphDirection;
    routingSignature: string;
    nodes: FlowGraphNode[];
  }>();
  const cachedSeed = seedNodesCacheRef.current;
  const seedNodes = cachedSeed?.direction === direction
    && cachedSeed.routingSignature === routingSignature
    ? cachedSeed.nodes
    : snapshotNodes;
  useLayoutEffect(() => {
    seedNodesCacheRef.current = { direction, routingSignature, nodes: seedNodes };
  }, [direction, routingSignature, seedNodes]);
  const layoutKey = useMemo(
    () => `${direction}\u0000${buildFlowLayoutSignature(seedNodes)}`,
    [direction, seedNodes],
  );
  const currentRoutingSeedRef = useRef<{
    layoutKey: string;
    routingSignature: string;
    nodes: FlowGraphNode[];
  }>({ layoutKey, routingSignature, nodes: seedNodes });
  useLayoutEffect(() => {
    currentLayoutKeyRef.current = layoutKey;
    currentRoutingSeedRef.current = { layoutKey, routingSignature, nodes: seedNodes };
  }, [layoutKey, routingSignature, seedNodes]);

  useEffect(() => {
    const requestId = ++layoutRequestRef.current;
    const requestLayoutKey = layoutKey;

    if (seedNodes.length === 0) {
      setLayout((previousLayout) => {
        if (previousLayout.nodes.length === 0 && previousLayout.edges.length === 0) {
          return previousLayout;
        }
        return {
          ...previousLayout,
          nodes: [],
          edges: [],
          layoutKey,
          routingSignature,
        };
      });
      return;
    }

    void runFlowGraphElkLayout(seedNodes, direction)
      .then((rawLayout) => {
        if (requestId !== layoutRequestRef.current || requestLayoutKey !== currentLayoutKeyRef.current) {
          return;
        }
        const latestRoutingSeed = currentRoutingSeedRef.current;
        if (latestRoutingSeed.layoutKey !== requestLayoutKey) {
          return;
        }
        const finalized = finalizeFlowGraphLayout({
          nodes: mergeSeedDataIntoCompletedLayout(latestRoutingSeed.nodes, rawLayout.nodes),
        });
        setLayout((previousLayout) => ({
          nodes: finalized.nodes,
          edges: finalized.edges,
          layoutKey: requestLayoutKey,
          routingSignature: latestRoutingSeed.routingSignature,
          revision: previousLayout.revision + 1,
        }));
      })
      .catch((error: unknown) => {
        if (requestId !== layoutRequestRef.current || requestLayoutKey !== currentLayoutKeyRef.current) {
          return;
        }
        const latestRoutingSeed = currentRoutingSeedRef.current;
        if (latestRoutingSeed.layoutKey !== requestLayoutKey) {
          return;
        }
        const previousById = new Map(layout.nodes.map((node) => [node.id, node]));
        const fallbackNodes = latestRoutingSeed.nodes.map((seedNode) => ({
          ...seedNode,
          position: {
            ...(previousById.get(seedNode.id)?.position ?? seedNode.position),
          },
          data: {
            ...seedNode.data,
            workflowRank: previousById.get(seedNode.id)?.data?.workflowRank,
          },
        }));
        const finalized = finalizeFlowGraphLayout({ nodes: fallbackNodes });
        setLayout((previousLayout) => ({
          nodes: finalized.nodes,
          edges: finalized.edges,
          layoutKey: requestLayoutKey,
          routingSignature: latestRoutingSeed.routingSignature,
          revision: previousLayout.revision + 1,
        }));
        console.error('Failed to arrange flow nodes with ELK', error);
      });
  // layoutKey intentionally excludes status and feedback-only snapshot changes.
  // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [layoutKey]);

  useEffect(() => () => {
    layoutRequestRef.current += 1;
  }, []);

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

  const completedRoutingNodes = useMemo(
    () => mergeSeedDataIntoCompletedLayout(seedNodes, layout.nodes),
    [seedNodes, layout.nodes],
  );

  useEffect(() => {
    if (
      layout.layoutKey !== layoutKey
      || layout.routingSignature === routingSignature
      || completedRoutingNodes.length === 0
    ) {
      return;
    }
    const finalizeToken = `${layout.layoutKey}\u0000${layout.revision}\u0000${routingSignature}`;
    if (routingFinalizeTokenRef.current === finalizeToken) {
      return;
    }
    routingFinalizeTokenRef.current = finalizeToken;
    const finalized = finalizeFlowGraphLayout({ nodes: completedRoutingNodes });
    setLayout((previousLayout) => ({
      nodes: finalized.nodes,
      edges: finalized.edges,
      layoutKey,
      routingSignature,
      revision: previousLayout.revision + 1,
    }));
  }, [completedRoutingNodes, layout.layoutKey, layout.revision, layout.routingSignature,
    layoutKey, routingSignature]);

  const routedGraph = useMemo(() => {
    if (layout.layoutKey !== layoutKey || layout.routingSignature !== routingSignature) {
      return { nodes: completedRoutingNodes, edges: [] as FlowGraphEdge[] };
    }
    return { nodes: layout.nodes, edges: layout.edges };
  }, [completedRoutingNodes, layout, layoutKey, routingSignature]);

  const edges = routedGraph.edges;

  const edgesForCanvas = useMemo<FlowGraphEdge[]>(() => {
    if (!selectedNodeId) {
      return edges;
    }
    return edges.map((edge) => edge.source === selectedNodeId
      ? {
          ...edge,
          className: [edge.className, 'is-existing-connection-highlighted']
            .filter(Boolean)
            .join(' '),
        }
      : edge);
  }, [edges, selectedNodeId]);

  const routedNodes = routedGraph.nodes;

  const currentNodes = useMemo(
    () => mergeSeedDataIntoCompletedLayout(snapshotNodes, routedNodes),
    [snapshotNodes, routedNodes],
  );

  const nodes = useMemo<FlowGraphNode[]>(
    () => enrichNodesWithStatus(currentNodes, latestStatusByNodeId),
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [currentNodes, statusSignature],
  );

  const focusNode = nodes.find((node) => node.id === focusRequest?.nodeId);
  // fitView reads ReactFlow's store, which can still hold the previous layout
  // during this render. Subscribe to the target's measured, committed position.
  const focusNodeReady = useStore((state) => {
    const measured = focusNode && state.nodeInternals.get(focusNode.id);
    return !!(state.width && state.height && measured?.width && measured.height
      && measured.position.x === focusNode?.position.x
      && measured.position.y === focusNode?.position.y);
  });

  useEffect(() => {
    if (
      routedNodes.length > 0
      && routedNodes.every((node) => node.data?.edgeDirection === direction)
    ) {
      updateNodeInternals(routedNodes.map((node) => node.id));
    }
  }, [direction, routedNodes, updateNodeInternals]);

  useEffect(() => {
    logWorkflowLayoutDebug(routedNodes, edges);
  }, [routedNodes, edges]);

  useEffect(() => {
    const activeLayoutKey = `${activeNodeId ?? ''}\u0000${layout.revision}`;
    const fitLayoutKey = `${!!isActive}\u0000${layout.revision}`;
    let manual = manualFocusRef.current;
    if (focusRequest && (manual?.requestId !== focusRequest.requestId || manual.nodeId !== focusRequest.nodeId)) {
      manual = { ...focusRequest, activeNodeId, revision: 0, released: false, missing: false };
      manualFocusRef.current = manual;
    }
    if (manual && !focusRequest) manual.released = true;
    // A new active node can resume following only after the manual request was
    // handled. Polling the same active node must never reclaim the viewport.
    if (manual && manual.revision > 0 && manual.activeNodeId !== activeNodeId) {
      manual.released = true;
    }
    if (manual && !manual.released) {
      centeredActiveLayoutKeyRef.current = activeLayoutKey;
      fittedLayoutKeyRef.current = fitLayoutKey;
      if (layout.layoutKey !== layoutKey || layout.routingSignature !== routingSignature
        || layout.revision === 0 || manual.missing || manual.revision === layout.revision) return;
      if (!focusNode) {
        manual.missing = true;
        manual.revision = layout.revision;
        return;
      }
      if (viewportInitialized && focusNodeReady && fitView({
        nodes: [focusNode], duration: 400, padding: 1.25, maxZoom: 1.2,
      })) {
        manual.revision = layout.revision;
        manual.activeNodeId = activeNodeId;
      }
      return;
    }

    const timers: ReturnType<typeof setTimeout>[] = [];
    const node = nodes.find((n) => n.id === activeNodeId);
    if (node && layout.revision > 0 && activeLayoutKey !== centeredActiveLayoutKeyRef.current) {
      timers.push(setTimeout(() => {
        centeredActiveLayoutKeyRef.current = activeLayoutKey;
        setCenter(node.position.x + 110, node.position.y + 45, { zoom: 1.2, duration: 400 });
      }, 50));
    }
    if (!isActive && layout.revision > 0 && layout.nodes.length > 0 && fitLayoutKey !== fittedLayoutKeyRef.current) {
      timers.push(setTimeout(() => {
        fittedLayoutKeyRef.current = fitLayoutKey;
        fitView({ duration: 400, padding: 0.15 });
      }, 100));
    }
    return () => timers.forEach(clearTimeout);
  }, [activeNodeId, isActive, layout, layoutKey, routingSignature, nodes, setCenter, fitView,
    focusRequest, focusNode, focusNodeReady, viewportInitialized]);

  const handleNodeClick = useCallback(
    (_event: unknown, node: { id: string; data?: Record<string, unknown> }) => {
      if (onNodeClick) onNodeClick(node);
    },
    [onNodeClick],
  );

  return (
    <ReactFlow
      nodes={nodes}
      edges={edgesForCanvas}
      edgeTypes={edgeTypes}
      nodeTypes={nodeTypes}
      onNodeClick={handleNodeClick}
      fitView={!focusRequest && !manualFocusRef.current}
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
  runStatus,
  graphIdentity,
  selectedNodeId,
  focusRequest,
  isActive,
  onNodeClick,
  initialDirection = 'TB',
  allowDirectionToggle = true,
}: LiveGraphProps): JSX.Element {
  const [direction, setDirection] = useState<LiveGraphDirection>(initialDirection ?? 'TB');

  useEffect(() => {
    setDirection(initialDirection ?? 'TB');
  }, [initialDirection]);

  const Canvas = readFlowGroups(flowSnapshot?.groups).length ? GroupedLiveGraph : LiveGraphCanvas;

  return (
    <div style={{ position: 'relative', width: '100%', height: '100%' }}>
      {allowDirectionToggle && (
        <div style={{ position: 'absolute', top: 8, right: 8, zIndex: 10 }}>
          <FlowDirectionToggle direction={direction} onChange={setDirection} />
        </div>
      )}
      <ReactFlowProvider>
        <Canvas
          key={graphIdentity}
          graphIdentity={graphIdentity}
          runStatus={runStatus}
          flowSnapshot={flowSnapshot}
          nodeExecutions={nodeExecutions}
          activeNodeId={activeNodeId}
          selectedNodeId={selectedNodeId}
          focusRequest={focusRequest}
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
