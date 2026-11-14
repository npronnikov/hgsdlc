import type { EdgeDirection, FlowGraphEdge, FlowGraphNode, FlowGroup } from './types';
import { routeWorkflowGraph, type SemanticEdge } from './workflow-layout';
import { annotateNodeHandleRouteTypes } from './flowSerializer';

const WIDTH = 300;
const HEIGHT = 104;
const PAD = 32;
const HEADER = 72;
const PRIMARY = new Set(['on_success', 'on_submit', 'on_approve', 'on_proceed']);

export function readFlowGroups(value: unknown): FlowGroup[] {
  if (!Array.isArray(value)) return [];
  const ids = new Set<string>();
  return value.filter((group): group is FlowGroup => {
    if (!group || typeof group.id !== 'string' || !group.id.trim()
      || typeof group.title !== 'string' || !group.title.trim() || ids.has(group.id)) return false;
    ids.add(group.id);
    return true;
  });
}

export interface GroupProjection {
  blocks: FlowGraphNode[];
  blockEdges: FlowGraphEdge[];
  members: Map<string, FlowGraphNode[]>;
  visibleIds: Map<string, string>;
  edges: FlowGraphEdge[];
}

/** Build disposable display elements. Original nodes, transitions and positions are untouched. */
export function projectFlowGroups(
  nodes: FlowGraphNode[], edges: FlowGraphEdge[], groups: FlowGroup[], expanded: ReadonlySet<string>, direction: EdgeDirection,
): GroupProjection {
  const usedIds = new Set(nodes.map((node) => node.id));
  const blocks: FlowGraphNode[] = [];
  const members = new Map<string, FlowGraphNode[]>();
  const blockIdByNode = new Map<string, string>();
  const visibleIds = new Map(nodes.map((node) => [node.id, node.id]));
  for (const group of groups) {
    const children = nodes.filter((node) => node.data.groupId === group.id);
    if (!children.length) continue;
    let id = `__flow_group__${group.id}`;
    while (usedIds.has(id)) id = `_${id}`;
    usedIds.add(id);
    const collapsed = !expanded.has(group.id);
    const minX = Math.min(...children.map((node) => node.position.x));
    const minY = Math.min(...children.map((node) => node.position.y));
    const width = collapsed ? WIDTH : Math.max(WIDTH, ...children.map((node) => node.position.x - minX + (node.width || WIDTH))) + PAD * 2;
    const height = collapsed ? 64 : Math.max(...children.map((node) => node.position.y - minY + (node.height || HEIGHT))) + HEADER + PAD;
    members.set(id, children.map((node) => ({
      ...node,
      position: { x: node.position.x - minX + PAD, y: node.position.y - minY + HEADER },
    })));
    children.forEach((node) => {
      blockIdByNode.set(node.id, id);
      if (collapsed) visibleIds.set(node.id, id);
    });
    blocks.push({
      id, type: 'flowGroup', position: { x: minX, y: minY }, width, height,
      style: { width, height }, draggable: false, connectable: false, selectable: false, deletable: false,
      zIndex: collapsed ? 0 : -1,
      data: {
        title: group.title, edgeDirection: direction,
        isStart: children.some((node) => node.data.isStart),
        isTerminal: children.some((node) => node.data.isTerminal),
        groupView: { id: group.id, collapsed },
      },
    });
  }
  for (const node of nodes) {
    if (!blockIdByNode.has(node.id)) {
      blocks.push({ ...node });
      blockIdByNode.set(node.id, node.id);
    }
  }
  // Deterministic, readable fallback while ELK runs (or if the worker fails).
  blocks.sort((a, b) => direction === 'LR' ? a.position.x - b.position.x : a.position.y - b.position.y);
  let cursor = 0;
  blocks.forEach((block) => {
    block.position = direction === 'LR' ? { x: cursor, y: 0 } : { x: 0, y: cursor };
    cursor += (direction === 'LR' ? block.width || WIDTH : block.height || HEIGHT) + 140;
  });
  const blockEdges = edges.flatMap((edge) => {
    const source = blockIdByNode.get(edge.source);
    const target = blockIdByNode.get(edge.target);
    if (!source || !target || source === target || !PRIMARY.has(String(edge.label)) || edge.data?.isBackward) return [];
    return [{ ...edge, source, target }];
  });
  const buckets = new Map<string, FlowGraphEdge[]>();
  for (const edge of edges) {
    const source = visibleIds.get(edge.source);
    const target = visibleIds.get(edge.target);
    if (!source || !target || (source === target && source !== edge.source)) continue;
    const projected = source !== edge.source || target !== edge.target;
    const key = projected ? JSON.stringify([source, target, edge.label]) : edge.id;
    buckets.set(key, [...(buckets.get(key) ?? []), edge]);
  }
  const visibleEdges: FlowGraphEdge[] = [];
  const parallel = new Map<string, number>();
  for (const [key, originals] of buckets) {
    const edge = originals[0]!;
    const source = visibleIds.get(edge.source)!;
    const target = visibleIds.get(edge.target)!;
    const projected = source !== edge.source || target !== edge.target;
    const routeKey = JSON.stringify([source, target, edge.sourceHandle, edge.targetHandle]);
    const parallelIndex = parallel.get(routeKey) ?? 0;
    parallel.set(routeKey, parallelIndex + 1);
    visibleEdges.push({
      ...edge, id: projected ? `__flow_group_edge__${key}` : edge.id, source, target,
      ...(projected ? { deletable: false, focusable: false, style: { ...edge.style, pointerEvents: 'none' } } : {}),
      data: {
        ...edge.data, geometry: undefined, edgeDirection: direction,
        parallelEdgeIndex: parallelIndex,
        label: projected ? `${String(edge.label)} ×${originals.length}` : String(edge.label),
        ...(projected ? {
          aggregated: true,
          originalEdgeIds: originals.map((original) => original.id),
          existingConnectionTooltip: originals.map((original) => `${original.source} → ${original.target}: ${String(original.label)}`).join('\n'),
        } : {}),
      },
    });
  }
  return { blocks, blockEdges, members, visibleIds, edges: visibleEdges };
}

export function placeFlowGroupMembers(projection: GroupProjection, blocks = projection.blocks): FlowGraphNode[] {
  return blocks.flatMap((block) => {
    if (!block.data.groupView || block.data.groupView.collapsed) return [block];
    return [block, ...(projection.members.get(block.id) ?? []).map((node) => ({
      ...node,
      position: { x: block.position.x + node.position.x, y: block.position.y + node.position.y },
    }))];
  });
}

/** Route only visible endpoints; expanded frames are decoration, not obstacles. */
export function routeFlowGroupProjection(projection: GroupProjection, nodes: FlowGraphNode[]) {
  const endpoints = nodes.filter((node) => !node.data.groupView || node.data.groupView.collapsed);
  const order = new Map(endpoints.map((node, index) => [node.id, index]));
  const semanticEdges: SemanticEdge[] = projection.edges.map((edge, edgeOrder) => ({
    id: edge.id, source: edge.source, target: edge.target, label: String(edge.label),
    semantic: edge.data?.semantic ?? String(edge.label).replace(/^on_/, ''),
    visualRouteType: (edge.data?.routeType ?? 'main') as SemanticEdge['visualRouteType'],
    sourceOrder: order.get(edge.source) ?? 0, edgeOrder,
    explicitLayoutKind: edge.data?.layoutKind,
  }));
  const routes = new Map(routeWorkflowGraph(endpoints, { semanticEdges }).edges.map((edge) => [edge.id, edge]));
  const edges = projection.edges.map((edge) => {
    const route = routes.get(edge.id);
    return { ...edge, ...route,
      // Preserve edit restrictions and identity/count of the original routes.
      deletable: edge.deletable, focusable: edge.focusable, style: edge.style,
      data: { ...edge.data, ...route?.data, label: edge.data?.label },
    };
  });
  return { nodes: annotateNodeHandleRouteTypes(nodes, edges), edges };
}

export interface GroupExecution {
  node_id: string;
  started_at: string;
  status?: string | null;
  error_code?: string | null;
}

/** A group marks the current execution or the original failure/cancellation, never progress. */
export function currentGroupExecution(
  executions: readonly GroupExecution[], activeNodeId?: string | null, runStatus?: string | null,
  terminalNodeIds: ReadonlySet<string> = new Set(),
): { nodeId: string; status: string } | undefined {
  const status = runStatus?.toLowerCase();
  const ordered = [...executions].sort((a, b) => Date.parse(b.started_at) - Date.parse(a.started_at));
  if (status === 'failed' || status === 'crashed' || status === 'cancelled') {
    const stopped = ordered.find((exec) => status === 'cancelled'
      ? exec.status?.toLowerCase() === 'cancelled'
      : ['failed', 'crashed'].includes(exec.status?.toLowerCase() ?? ''));
    if (stopped) return { nodeId: stopped.node_id, status };
    const current = ordered.find((exec) => exec.node_id === activeNodeId);
    if (status === 'cancelled' && activeNodeId && !terminalNodeIds.has(activeNodeId)
      && (!current || ['created', 'running', 'waiting_gate', 'waiting_external_gate'].includes(current.status?.toLowerCase() ?? ''))) {
      return { nodeId: activeNodeId, status };
    }
    return undefined;
  }
  if (status && !['created', 'running', 'queued', 'waiting_gate', 'waiting_external_gate', 'human_takeover'].includes(status)) return undefined;
  const current = ordered.find((exec) => exec.node_id === activeNodeId);
  const nodeStatus = current?.status?.toLowerCase();
  return activeNodeId && nodeStatus && ['running', 'waiting_gate', 'waiting_external_gate', 'failed', 'crashed', 'cancelled'].includes(nodeStatus)
    ? { nodeId: activeNodeId, status: nodeStatus } : undefined;
}
