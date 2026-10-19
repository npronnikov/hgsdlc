/**
 * Синхронизация execution_context / produced_artifacts для human_input нод.
 * Порт 1:1 из frontend/src/utils/humanInputArtifacts.js (390 строк) с TS-типами.
 */

import type {
  FlowGraphNode,
  FlowNodeData,
  ExecutionContextEntry,
  ArtifactEntry,
} from './types';

const HUMAN_INPUT_KIND = 'human_input';
const UPSTREAM_SOURCE_KINDS = new Set(['ai', 'command']);

type DataLike = Record<string, unknown> | null | undefined;
type NodeLike = { id?: string; data?: DataLike } | null | undefined;
type NodesLike = ReadonlyArray<NodeLike> | null | undefined;

const normalizeText = (value: unknown): string => String(value ?? '')
  .trim()
  .toLowerCase()
  .replaceAll('-', '_')
  .replaceAll(' ', '_');

export function normalizeNodeKind(data: DataLike = {}): string {
  const record = (data ?? {}) as Record<string, unknown>;
  const type = normalizeText(record.type);
  let kind = normalizeText(record.node_kind ?? record.nodeKind);
  // Backend expands legacy wrapper types before validating the effective kind.
  if (!kind && type === 'gate') {
    kind = normalizeText(record.gate_kind ?? record.gateKind);
  }
  if (!kind && type === 'executor') {
    kind = normalizeText(record.executor_kind ?? record.executorKind);
  }
  return kind || type;
}

export function normalizeArtifactScope(scope: unknown): string | null {
  const normalized = normalizeText(scope);
  return normalized || null;
}

export function normalizeArtifactPath(path: unknown): string {
  return String(path ?? '').trim();
}

export function artifactIdentityKey(scope: unknown, path: unknown): string {
  return `${normalizeArtifactScope(scope)}::${normalizeArtifactPath(path)}`;
}

function executionContextIdentityKey(nodeId: unknown, scope: unknown, path: unknown): string {
  return `${String(nodeId ?? '').trim()}::${artifactIdentityKey(scope, path)}`;
}

function collectNodeTargets(data: DataLike = {}): unknown[] {
  const record = (data ?? {}) as Record<string, unknown>;
  const onRework = record.onRework as { transition?: unknown } | undefined;
  // Кастомные on_*-маршруты ИИ-ноды — тоже рёбра графа (см. extractSemanticEdges):
  // predecessor-поиск обязан их видеть, иначе sync молча стирает execution_context
  // у human_input, в которую зашли своим маршрутом, а не on_success.
  const customHandlers = Array.isArray(record.customHandlers)
    ? (record.customHandlers as Array<{ transition?: unknown }>)
    : [];
  return [
    record.onSuccess,
    record.onFailure,
    record.onSubmit,
    record.onApprove,
    onRework?.transition,
    ...customHandlers.map((handler) => handler?.transition),
  ].filter(Boolean);
}

export function buildPredecessorMap(nodes: NodesLike): Map<string, NodeLike[]> {
  const predecessorMap = new Map<string, NodeLike[]>();
  (nodes ?? []).forEach((node) => {
    const targets = collectNodeTargets(node?.data);
    targets.forEach((target) => {
      const key = String(target);
      if (!predecessorMap.has(key)) {
        predecessorMap.set(key, []);
      }
      // Одна нода может вести в цель несколькими хендлерами (on_success + on_clarify):
      // предыдущий шаг — она сама, один раз (паритет с бэкендным findImmediatePredecessors).
      const sources = predecessorMap.get(key)!;
      if (!sources.includes(node as NodeLike)) {
        sources.push(node as NodeLike);
      }
    });
  });
  return predecessorMap;
}

function collectUpstreamExecutionContextCandidates(predecessors: NodeLike[]): ExecutionContextEntry[] {
  const candidatesByKey = new Map<string, ExecutionContextEntry>();
  (Array.isArray(predecessors) ? predecessors : []).forEach((predecessor) => {
    const sourceId = String(predecessor?.id ?? '').trim();
    if (!sourceId) {
      return;
    }
    const predecessorData = (predecessor?.data ?? {}) as Record<string, unknown>;
    if (!UPSTREAM_SOURCE_KINDS.has(normalizeNodeKind(predecessorData))) {
      return;
    }
    const produced = Array.isArray(predecessorData.producedArtifacts) ? predecessorData.producedArtifacts : [];
    produced.forEach((artifact) => {
      const path = normalizeArtifactPath((artifact as Record<string, unknown>)?.path);
      if (!path) {
        return;
      }
      const scope = normalizeArtifactScope((artifact as Record<string, unknown>)?.scope);
      if (scope !== 'run') {
        return;
      }
      const key = executionContextIdentityKey(sourceId, scope, path);
      if (candidatesByKey.has(key)) {
        return;
      }
      candidatesByKey.set(key, {
        type: 'artifact_ref',
        required: true,
        scope,
        path,
        node_id: sourceId,
        transfer_mode: 'by_ref',
      });
    });
  });
  return [...candidatesByKey.values()].sort((left, right) => {
    const leftKey = executionContextIdentityKey(left.node_id, left.scope, left.path);
    const rightKey = executionContextIdentityKey(right.node_id, right.scope, right.path);
    return leftKey.localeCompare(rightKey);
  });
}

function toExistingExecutionContextByKey(entries: unknown): Map<string, ExecutionContextEntry> {
  const byKey = new Map<string, ExecutionContextEntry>();
  (Array.isArray(entries) ? entries : []).forEach((rawEntry) => {
    const entry = (rawEntry ?? {}) as Record<string, unknown>;
    if (normalizeText(entry.type) !== 'artifact_ref') {
      return;
    }
    const path = normalizeArtifactPath(entry.path);
    const scope = normalizeArtifactScope(entry.scope);
    const sourceId = String(entry.node_id ?? '').trim();
    if (!path || scope !== 'run' || !sourceId) {
      return;
    }
    const key = executionContextIdentityKey(sourceId, scope, path);
    if (!byKey.has(key)) {
      byKey.set(key, entry as ExecutionContextEntry);
    }
  });
  return byKey;
}

function buildSyncedExecutionContext(
  existingEntries: unknown,
  upstreamCandidates: ExecutionContextEntry[],
): ExecutionContextEntry[] {
  const existingByKey = toExistingExecutionContextByKey(existingEntries);
  return (Array.isArray(upstreamCandidates) ? upstreamCandidates : []).map((candidate) => {
    const key = executionContextIdentityKey(candidate.node_id, candidate.scope, candidate.path);
    const existing = existingByKey.get(key);
    return {
      ...candidate,
      required: existing?.required === true,
      modifiable: existing?.modifiable === true,
      transfer_mode: 'by_ref',
    };
  });
}

interface ExpectedArtifactsResult {
  expectedArtifacts: ArtifactEntry[];
  expectedKeys: Set<string>;
  collisions: Map<string, string[]>;
}

function buildExpectedProducedArtifactsFromExecutionContext(entries: unknown): ExpectedArtifactsResult {
  const artifactsByKey = new Map<string, ArtifactEntry>();
  const sourcesByKey = new Map<string, Set<string>>();
  (Array.isArray(entries) ? entries : []).forEach((rawEntry) => {
    const entry = (rawEntry ?? {}) as Record<string, unknown>;
    if (normalizeText(entry.type) !== 'artifact_ref') {
      return;
    }
    if (entry.modifiable !== true) {
      return;
    }
    const path = normalizeArtifactPath(entry.path);
    const scope = normalizeArtifactScope(entry.scope);
    if (!path || !scope) {
      return;
    }
    const key = artifactIdentityKey(scope, path);
    if (!artifactsByKey.has(key)) {
      artifactsByKey.set(key, {
        path,
        scope,
        required: true,
        modifiable: false,
      });
    }
    if (!sourcesByKey.has(key)) {
      sourcesByKey.set(key, new Set());
    }
    const sourceNodeId = String(entry.node_id ?? '').trim();
    if (sourceNodeId) {
      sourcesByKey.get(key)!.add(sourceNodeId);
    }
  });

  const sortedKeys = [...artifactsByKey.keys()].sort();
  const collisions = new Map<string, string[]>();
  sortedKeys.forEach((key) => {
    const sources = [...(sourcesByKey.get(key) ?? [])].sort();
    if (sources.length > 1) {
      collisions.set(key, sources);
    }
  });

  return {
    expectedArtifacts: sortedKeys.map((key) => artifactsByKey.get(key)!),
    expectedKeys: new Set(sortedKeys),
    collisions,
  };
}

function isProducedArtifactDeclared(
  sourceNode: NodeLike,
  path: unknown,
  scope: unknown,
): boolean {
  const sourceData = (sourceNode?.data ?? {}) as Record<string, unknown>;
  const normalizedPath = normalizeArtifactPath(path);
  const normalizedScope = normalizeArtifactScope(scope);
  if (!normalizedPath || !normalizedScope) {
    return false;
  }
  const produced = Array.isArray(sourceData.producedArtifacts) ? sourceData.producedArtifacts : [];
  return produced.some((artifact) => {
    const a = (artifact ?? {}) as Record<string, unknown>;
    return normalizeArtifactPath(a.path) === normalizedPath
      && normalizeArtifactScope(a.scope) === normalizedScope;
  });
}

export interface ExecutionContextSyncContract {
  predecessorIds: string[];
  syncedExecutionContext: ExecutionContextEntry[];
  expectedArtifacts: ArtifactEntry[];
  expectedKeys: Set<string>;
  collisions: Map<string, string[]>;
}

export function buildHumanInputExecutionContextSyncContracts(
  nodes: NodesLike,
): Map<string, ExecutionContextSyncContract> {
  const contracts = new Map<string, ExecutionContextSyncContract>();
  const predecessorMap = buildPredecessorMap(nodes);

  (nodes ?? []).forEach((node) => {
    const nodeData = (node?.data ?? {}) as Record<string, unknown>;
    const nodeId = String(node?.id ?? '');
    if (normalizeNodeKind(nodeData) !== HUMAN_INPUT_KIND) {
      return;
    }
    const predecessors = predecessorMap.get(nodeId) ?? [];
    const predecessorIds = predecessors
      .map((candidate) => String(candidate?.id ?? '').trim())
      .filter(Boolean)
      .sort();
    const upstreamCandidates = collectUpstreamExecutionContextCandidates(predecessors);
    const syncedExecutionContext = buildSyncedExecutionContext(
      nodeData.executionContext,
      upstreamCandidates,
    );
    const { expectedArtifacts, expectedKeys, collisions } = buildExpectedProducedArtifactsFromExecutionContext(syncedExecutionContext);
    contracts.set(nodeId, {
      predecessorIds,
      syncedExecutionContext,
      expectedArtifacts,
      expectedKeys,
      collisions,
    });
  });

  return contracts;
}

export interface HumanInputArtifactContract {
  predecessorIds: string[];
  expectedArtifacts: ArtifactEntry[];
  expectedKeys: Set<string>;
  collisions: Map<string, string[]>;
}

export function buildHumanInputArtifactContracts(
  nodes: NodesLike,
): Map<string, HumanInputArtifactContract> {
  const contracts = new Map<string, HumanInputArtifactContract>();
  const predecessorMap = buildPredecessorMap(nodes);
  const nodesById = new Map<string, NodeLike>();
  (nodes ?? []).forEach((node) => {
    const id = String(node?.id ?? '');
    if (id) {
      nodesById.set(id, node);
    }
  });

  (nodes ?? []).forEach((node) => {
    const nodeData = (node?.data ?? {}) as Record<string, unknown>;
    const nodeId = String(node?.id ?? '');
    if (normalizeNodeKind(nodeData) !== HUMAN_INPUT_KIND) {
      return;
    }
    const predecessors = predecessorMap.get(nodeId) ?? [];
    const predecessorIds = predecessors
      .map((candidate) => String(candidate?.id ?? '').trim())
      .filter(Boolean)
      .sort();
    const predecessorIdSet = new Set(predecessorIds);

    const filteredEntries: ExecutionContextEntry[] = [];
    const ctx = Array.isArray(nodeData.executionContext) ? nodeData.executionContext : [];
    ctx.forEach((rawEntry) => {
      const entry = (rawEntry ?? {}) as Record<string, unknown>;
      if (normalizeText(entry.type) !== 'artifact_ref') {
        return;
      }
      const path = normalizeArtifactPath(entry.path);
      const scope = normalizeArtifactScope(entry.scope);
      const sourceNodeId = String(entry.node_id ?? '').trim();
      if (!path || scope !== 'run' || !sourceNodeId) {
        return;
      }
      if (entry.modifiable !== true) {
        return;
      }
      if (!predecessorIdSet.has(sourceNodeId)) {
        return;
      }
      const sourceNode = nodesById.get(sourceNodeId);
      if (!sourceNode) {
        return;
      }
      if (!isProducedArtifactDeclared(sourceNode, path, scope)) {
        return;
      }
      filteredEntries.push({
        type: 'artifact_ref',
        path,
        scope,
        node_id: sourceNodeId,
        modifiable: true,
      });
    });

    const { expectedArtifacts, expectedKeys, collisions } = buildExpectedProducedArtifactsFromExecutionContext(filteredEntries);
    contracts.set(nodeId, {
      predecessorIds,
      expectedArtifacts,
      expectedKeys,
      collisions,
    });
  });

  return contracts;
}

export function toDeclaredArtifactCountMap(artifacts: unknown): Map<string, number> {
  const keys = new Map<string, number>();
  (Array.isArray(artifacts) ? artifacts : []).forEach((rawArtifact) => {
    const artifact = (rawArtifact ?? {}) as Record<string, unknown>;
    const path = normalizeArtifactPath(artifact.path);
    if (!path) {
      return;
    }
    const scope = normalizeArtifactScope(artifact.scope);
    if (!scope) {
      return;
    }
    const key = artifactIdentityKey(scope, path);
    keys.set(key, (keys.get(key) ?? 0) + 1);
  });
  return keys;
}

export function toDeclaredArtifactKeySet(artifacts: unknown): Set<string> {
  return new Set(toDeclaredArtifactCountMap(artifacts).keys());
}

function toManagedComparableList(artifacts: unknown): string[] {
  return (Array.isArray(artifacts) ? artifacts : [])
    .map((rawArtifact, index) => {
      const artifact = (rawArtifact ?? {}) as Record<string, unknown>;
      const path = normalizeArtifactPath(artifact.path);
      const scope = normalizeArtifactScope(artifact.scope);
      const pathToken = path || `__missing_path__#${index}`;
      const scopeToken = scope || `__missing_scope__#${index}`;
      const required = artifact.required !== false;
      const modifiable = artifact.modifiable === true;
      return `${artifactIdentityKey(scopeToken, pathToken)}::${required ? '1' : '0'}::${modifiable ? '1' : '0'}`;
    })
    .sort();
}

export function isManagedArtifactListEqual(
  currentArtifacts: unknown,
  expectedArtifacts: unknown,
): boolean {
  const currentComparable = toManagedComparableList(currentArtifacts);
  const expectedComparable = toManagedComparableList(expectedArtifacts);
  if (currentComparable.length !== expectedComparable.length) {
    return false;
  }
  return currentComparable.every((value, index) => value === expectedComparable[index]);
}

function toExecutionContextComparableList(entries: unknown): string[] {
  return (Array.isArray(entries) ? entries : [])
    .map((rawEntry, index) => {
      const entry = (rawEntry ?? {}) as Record<string, unknown>;
      const type = normalizeText(entry.type) || `__missing_type__#${index}`;
      const nodeId = String(entry.node_id ?? '').trim() || `__missing_node_id__#${index}`;
      const scope = normalizeArtifactScope(entry.scope) || `__missing_scope__#${index}`;
      const path = normalizeArtifactPath(entry.path) || `__missing_path__#${index}`;
      const required = entry.required === false ? '0' : '1';
      const modifiable = entry.modifiable === true ? '1' : '0';
      return `${type}::${nodeId}::${artifactIdentityKey(scope, path)}::${required}::${modifiable}`;
    })
    .sort();
}

export function isExecutionContextListEqual(
  currentEntries: unknown,
  expectedEntries: unknown,
): boolean {
  const currentComparable = toExecutionContextComparableList(currentEntries);
  const expectedComparable = toExecutionContextComparableList(expectedEntries);
  if (currentComparable.length !== expectedComparable.length) {
    return false;
  }
  return currentComparable.every((value, index) => value === expectedComparable[index]);
}

/** Утилита: синк managed-outputs в data flow-ноды (использовалась в useFlowEditor). */
export function syncHumanInputManagedOutputs<T extends FlowGraphNode>(nodes: T[]): T[] {
  const contractsByNode = buildHumanInputExecutionContextSyncContracts(nodes);
  let hasChanges = false;
  const nextNodes = nodes.map((node) => {
    const data = ((node.data ?? {}) as FlowNodeData);
    if (normalizeNodeKind(data) !== 'human_input') {
      return node;
    }
    const contract = contractsByNode.get(node.id) ?? {
      syncedExecutionContext: [],
      expectedArtifacts: [],
    };
    const expectedExecutionContext = contract.syncedExecutionContext || [];
    const expectedArtifacts = contract.expectedArtifacts || [];
    const currentExecutionContext = data.executionContext || [];
    const currentArtifacts = data.producedArtifacts || [];
    const executionContextMatches = isExecutionContextListEqual(currentExecutionContext, expectedExecutionContext);
    const outputsMatch = isManagedArtifactListEqual(currentArtifacts, expectedArtifacts);
    if (executionContextMatches && outputsMatch) {
      return node;
    }
    hasChanges = true;
    return {
      ...node,
      data: {
        ...data,
        executionContext: expectedExecutionContext,
        producedArtifacts: expectedArtifacts,
      },
    };
  });
  return hasChanges ? nextNodes : nodes;
}
