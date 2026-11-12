import { useEffect, useMemo, useRef } from 'react';
import { Background, Controls, ReactFlow, useReactFlow, useStore, useUpdateNodeInternals } from 'reactflow';
import { buildFlowGraphSeed } from '../lib/flowLayout';
import { annotateNodeHandleRouteTypes, buildEdges } from '../lib/flowSerializer';
import { classifyWorkflowGraph } from '../lib/workflow-layout';
import { currentGroupExecution } from '../lib/flowGroups';
import type { EdgeDirection, FlowSnapshot } from '../lib/types';
import { nodeTypes } from './FlowNode';
import { edgeTypes } from './FlowEdge';
import { useFlowGroupExpansion, useGroupedFlowGraph } from './useFlowGroups';
import type { LiveGraphProps } from './LiveGraph';

export function GroupedLiveGraph({ flowSnapshot, nodeExecutions, activeNodeId, runStatus, selectedNodeId,
  focusRequest, isActive, onNodeClick, direction, graphIdentity }: LiveGraphProps & { direction: EdgeDirection }): JSX.Element {
  const { fitView, setCenter } = useReactFlow();
  const updateInternals = useUpdateNodeInternals();
  const snapshotKey = JSON.stringify(flowSnapshot);
  const base = useMemo(() => {
    const seed = buildFlowGraphSeed(flowSnapshot as FlowSnapshot, direction);
    const { ranks } = classifyWorkflowGraph(seed);
    const lanes = new Map<number, number>();
    const positioned = seed.map((node) => {
      const rank = ranks.get(node.id) ?? 0;
      const lane = lanes.get(rank) ?? 0;
      lanes.set(rank, lane + 1);
      return { ...node, position: direction === 'LR' ? { x: rank * 440, y: lane * 240 } : { x: lane * 400, y: rank * 240 } };
    });
    const edges = buildEdges(positioned);
    return { nodes: annotateNodeHandleRouteTypes(positioned, edges), edges };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [snapshotKey, direction]);
  const identity = graphIdentity ?? String(flowSnapshot?.canonical_name ?? flowSnapshot?.id ?? snapshotKey);
  const expansion = useFlowGroupExpansion(identity);
  const latest = new Map<string, NonNullable<LiveGraphProps['nodeExecutions']>[number]>();
  for (const execution of nodeExecutions ?? []) {
    const previous = latest.get(execution.node_id);
    if (!previous || Date.parse(execution.started_at) >= Date.parse(previous.started_at)) latest.set(execution.node_id, execution);
  }
  const nodes = base.nodes.map((node) => ({ ...node, selected: node.id === selectedNodeId, data: {
    ...node.data, runStatus: latest.get(node.id)?.status?.toLowerCase() ?? undefined,
    errorCode: latest.get(node.id)?.error_code ?? undefined,
  } }));
  const graph = useGroupedFlowGraph({ nodes, edges: base.edges, groups: flowSnapshot?.groups,
    expanded: expansion.expanded, toggle: expansion.toggle, direction,
    execution: currentGroupExecution(nodeExecutions ?? [], activeNodeId, runStatus,
      new Set(base.nodes.filter((node) => node.data.isTerminal).map((node) => node.id))),
  });
  const manual = useRef<{ requestId: number; nodeId: string; activeNodeId?: string | null; handled: boolean; revision?: string; released?: boolean }>();
  const automaticKey = useRef('');
  const fittedKey = useRef('');
  const manualTarget = focusRequest && graph.nodes.find((node) => node.id === focusRequest.nodeId);
  const ready = useStore((state) => {
    const target = manualTarget && state.nodeInternals.get(manualTarget.id);
    return !!(target?.width && target.height && target.position.x === manualTarget?.position.x && target.position.y === manualTarget?.position.y);
  });
  useEffect(() => {
    if (!focusRequest) return;
    expansion.expand(nodes.find((node) => node.id === focusRequest.nodeId)?.data.groupId);
    // Expand only for an explicit selection, not polling or automatic following.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [focusRequest?.requestId, focusRequest?.nodeId, identity]);
  useEffect(() => { updateInternals(graph.nodes.map((node) => node.id)); }, [graph.revision, direction, updateInternals]);
  useEffect(() => {
    if (focusRequest && (manual.current?.requestId !== focusRequest.requestId || manual.current.nodeId !== focusRequest.nodeId)) {
      manual.current = { ...focusRequest, activeNodeId, handled: false };
    }
    if (!focusRequest && manual.current) manual.current.released = true;
    if (manual.current?.handled && manual.current.activeNodeId !== activeNodeId) manual.current.released = true;
    if (graph.pending) return;
    if (manual.current && !manual.current.released) {
      if (manual.current.revision !== graph.revision && ready && manualTarget && fitView({ nodes: [manualTarget], duration: 400, padding: 1.25, maxZoom: 1.2 })) {
        manual.current.handled = true;
        manual.current.revision = graph.revision;
      }
      return;
    }
    const active = activeNodeId && graph.nodes.find((node) => node.id === graph.visibleId(activeNodeId));
    const key = `${identity}:${activeNodeId}:${graph.revision}`;
    if (active && isActive && automaticKey.current !== key) {
      automaticKey.current = key;
      setCenter(active.position.x + (active.width || 300) / 2, active.position.y + (active.height || 104) / 2, { zoom: 1.1, duration: 400 });
    } else if (!isActive && fittedKey.current !== graph.revision) {
      const timer = setTimeout(() => {
        fitView({ duration: 300, padding: 0.15 });
        fittedKey.current = graph.revision;
      }, 50);
      return () => clearTimeout(timer);
    }
  }, [activeNodeId, focusRequest, graph, identity, isActive, manualTarget, ready, fitView, setCenter]);
  return <ReactFlow nodes={graph.nodes} edges={graph.edges} nodeTypes={nodeTypes} edgeTypes={edgeTypes}
    nodesDraggable={false} nodesConnectable={false} minZoom={0.05} fitView={!focusRequest} fitViewOptions={{ padding: 0.15 }}
    onNodeClick={(_, node) => { if (!node.data.groupView) onNodeClick?.(node); }}>
    <Background />
    <Controls showInteractive={false} />
  </ReactFlow>;
}
