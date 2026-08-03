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

type RawNode = Record<string, unknown>;
type NodeWithPos = { id: string; position: { x: number; y: number }; data: FlowNodeData };

function alignNodesOnAxis<T extends NodeWithPos>(nodes: T[], direction: EdgeDirection): T[] {
  if (nodes.length === 0) {
    return nodes;
  }

  if (direction === 'LR') {
    const baselineY = nodes[0]!.position.y;
    return nodes.map((node) => ({
      ...node,
      position: {
        ...node.position,
        y: baselineY,
      },
    }));
  }

  const baselineX = nodes[0]!.position.x;
  return nodes.map((node) => ({
    ...node,
    position: {
      ...node.position,
      x: baselineX,
    },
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

export function buildEdges(nodes: FlowGraphNode[]): FlowGraphEdge[] {
  const edges: FlowGraphEdge[] = [];
  const nodeIds = new Set(nodes.map((node) => node.id));
  const addEdge = (
    source: string,
    target: string | undefined,
    label: string,
    routeType: string,
  ) => {
    if (!source || !target || !nodeIds.has(target)) {
      return;
    }
    edges.push({
      id: `${source}-${target}-${label}`,
      source,
      target,
      label,
      type: 'flowEdge',
      markerEnd: { type: MarkerType.ArrowClosed },
      className: `edge-${routeType}`,
      data: { label, routeType },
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

  return addLoopBackEdgeMetadata(addParallelEdgeMetadata(edges), nodes);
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

  return alignNodesOnAxis(laidOutNodes, direction);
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
