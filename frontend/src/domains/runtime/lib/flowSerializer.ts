/**
 * Сериализация/парсинг flow-YAML и seed ReactFlow-нод.
 * Порт 1:1 из frontend/src/utils/flowSerializer.js (365 строк) + TS-типы.
 */

import { parse as parseYaml, parseDocument, isMap, isSeq, isScalar } from 'yaml';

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
import { normalizeNodeKind } from './humanInputArtifacts';
import { routeWorkflowGraph } from './workflow-layout/routeWorkflowEdges';

export const DEFAULT_REWORK: ReworkHandler = {
  transition: '',
  maxLoopCount: null,
  keepChanges: null,
  sessionPolicy: '',
};
export const DEFAULT_AI_ROUTING_TYPE: AiRoutingType = 'static';
type RawNode = Record<string, unknown>;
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
  return routeWorkflowGraph(nodes).edges;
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

/** Assignments are opaque server data, including invalid imported values. */
export function roleAssignmentsFromData(data: FlowNodeData): Record<string, unknown> {
  const assignments: Record<string, unknown> = {};
  for (const field of ['allowed_roles', 'allowedRoles', 'assignee', 'reviewers']) {
    if (data.rawNode && Object.hasOwn(data.rawNode, field)) assignments[field] = data.rawNode[field];
  }
  for (const field of ['assignee', 'reviewers'] as const) {
    if (Object.hasOwn(data, field)) {
      if (data[field] === undefined) delete assignments[field];
      else assignments[field] = data[field];
    }
  }
  if (data.allowedRoles !== undefined) assignments.allowed_roles = data.allowedRoles;
  return assignments;
}

export function toNodeData(node: RawNode, isStart: boolean): FlowNodeData {
  const kind = normalizeNodeKind(node);
  const rawClarification = node.clarification;
  const clarification = kind === 'ai' && rawClarification && typeof rawClarification === 'object'
    && !Array.isArray(rawClarification)
    && Object.keys(rawClarification).every((key) => key === 'enabled' || key === 'assignee')
    && 'enabled' in rawClarification && typeof rawClarification.enabled === 'boolean'
    && (!('assignee' in rawClarification) || typeof rawClarification.assignee === 'string')
    ? rawClarification as FlowNodeData['clarification'] : undefined;
  const approvalAssignments = kind === 'human_approval' ? {
    ...(Object.hasOwn(node, 'assignee') ? { assignee: node.assignee as string } : {}),
    ...(Object.hasOwn(node, 'reviewers') ? { reviewers: node.reviewers as string[] } : {}),
  } : {};
  const rawProducedArtifacts = (node.produced_artifacts ?? node.producedArtifacts ?? []) as ArtifactEntry[];
  const producedArtifacts: ArtifactEntry[] = rawProducedArtifacts.map((artifact) => ({
    ...artifact,
    modifiable: false,
  }));
  const rawAdapter = (node.adapter ?? null) as Record<string, unknown> | null;
  const adapterType = rawAdapter && typeof rawAdapter === 'object' && typeof rawAdapter.type === 'string'
    ? rawAdapter.type
    : '';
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
    groupId: typeof node.group_id === 'string' ? node.group_id : undefined,
    title: String(node.title ?? ''),
    description: String(node.description ?? ''),
    nodeKind: kind as FlowNodeData['nodeKind'],
    type: kind as FlowNodeData['type'],
    // Сырой узел для passthrough при save (см. комментарий в types.ts).
    rawNode: (node && typeof node === 'object' && !Array.isArray(node))
      ? (node as Record<string, unknown>)
      : undefined,
    executionContext,
    instruction: String(node.instruction ?? ''),
    model: (node.model as string | null | undefined) ?? '',
    retryPolicy,
    routingType,
    customHandlers,
    adapterType,
    skillRefs: (node.skill_refs ?? node.skillRefs ?? []) as string[],
    subagentRefs: (node.subagent_refs ?? node.subagentRefs ?? []) as string[],
    mcpRefs: (node.mcp_refs ?? node.mcpRefs ?? []) as string[],
    clarification,
    allowedRoles: kind === 'human_input'
      ? (Object.hasOwn(node, 'allowed_roles') ? node.allowed_roles : node.allowedRoles) as string[] | undefined
      : undefined,
    ...approvalAssignments,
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

function layoutNodes(rawNodes: RawNode[], startNodeId: string, direction: EdgeDirection = 'TB'): FlowGraphNode[] {
  return rawNodes.map((node, index) => ({
    id: String(node.id ?? `node-${index + 1}`),
    type: 'flowNode',
    position: direction === 'LR'
      ? { x: index * 360, y: 0 }
      : { x: 0, y: index * 164 },
    data: {
      ...toNodeData(node, String(node.id ?? '') === startNodeId),
      edgeDirection: direction,
    },
  }));
}

export function isClearedResourceRef(value: unknown): boolean {
  return value == null || value === '';
}

export function parseFlowYaml(
  flowYaml: string | null | undefined,
  startNodeId: string,
  direction: EdgeDirection = 'TB',
): FlowGraphNode[] {
  if (!flowYaml) {
    return [];
  }
  let parsed: { nodes?: RawNode[] } | null;
  try {
    parsed = parseYaml(flowYaml) as { nodes?: RawNode[] } | null;
  } catch {
    return [];
  }
  const rawNodes = Array.isArray(parsed?.nodes) ? parsed!.nodes : [];
  return layoutNodes(rawNodes, startNodeId, direction);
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
