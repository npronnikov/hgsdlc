/**
 * Валидация flow-графа (nodes + meta) перед сохранением.
 * Порт 1:1 из frontend/src/utils/flowValidator.js (770 строк) с TS-типами.
 */

import { buildEdges } from './flowSerializer';
import {
  buildHumanInputArtifactContracts,
  normalizeArtifactPath,
  normalizeArtifactScope,
  normalizeNodeKind,
  toDeclaredArtifactCountMap,
  toDeclaredArtifactKeySet,
} from './humanInputArtifacts';
import type {
  FlowGraphNode,
  FlowMetadata,
  FlowNodeData,
  ValidationIssue,
  CatalogItem,
} from './types';

export const EXECUTION_CONTEXT_TYPES = [
  { value: 'artifact_ref', label: 'Artifact' },
] as const;

export const AI_DYNAMIC_RESERVED_HANDLERS = new Set([
  'on_success',
  'on_failure',
  'on_submit',
  'on_approve',
  'on_rework',
]);

export const RESERVED_REPOSITORY_ALIASES = new Set([
  '.',
  '..',
  '.git',
  '.hgsdlc',
  '.codex',
  '.opencode',
  '.claude',
  '.qwen',
  '.gigacode',
]);

type DataLike = FlowNodeData;

function hasGlobPattern(path: unknown): boolean {
  return typeof path === 'string' && path.includes('*');
}

function validateRepositoryAlias(alias: unknown, errors: ValidationIssue[]): void {
  const normalized = String(alias ?? '').trim();
  if (!normalized) {
    errors.push('repository alias is required');
    return;
  }
  if (!/^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$/.test(normalized)) {
    errors.push(`repository alias must be a safe folder name: ${normalized}`);
    return;
  }
  if (RESERVED_REPOSITORY_ALIASES.has(normalized.toLowerCase())) {
    errors.push(`repository alias is reserved: ${normalized}`);
  }
}

function validateRelativeProjectPath(
  path: unknown,
  original: unknown,
  errors: ValidationIssue[],
): void {
  const normalized = String(path ?? '').trim();
  if (!normalized) {
    errors.push(`project path is required: ${String(original ?? '')}`);
    return;
  }
  if (normalized.startsWith('/') || normalized.includes('..')) {
    errors.push(`project path must be relative and stay inside repository: ${String(original ?? '')}`);
  }
}

function validateProjectPathForMultirepoMode(
  multirepo: boolean,
  nodeId: string,
  path: unknown,
  errors: ValidationIssue[],
): void {
  const normalized = String(path ?? '').trim();
  if (!normalized) return;
  const colon = normalized.indexOf(':');
  const hasAliasColon = colon > 0 && colon < normalized.length - 1;
  if (multirepo && !hasAliasColon) {
    errors.push(`multirepository project path must use alias:path: ${nodeId} -> ${normalized}`);
    return;
  }
  if (!multirepo && hasAliasColon) {
    errors.push(`single-repository project path must not use alias:path: ${nodeId} -> ${normalized}`);
    return;
  }
  if (multirepo) {
    validateRepositoryAlias(normalized.slice(0, colon), errors);
    validateRelativeProjectPath(normalized.slice(colon + 1), normalized, errors);
  } else {
    validateRelativeProjectPath(normalized, normalized, errors);
  }
}

interface HandlerEntry {
  node: { id?: string; data: DataLike };
  label: string;
  target: string;
  maxLoopCount?: number | null;
}

function collectHandlerEntries(node: { id?: string; data: DataLike }): HandlerEntry[] {
  const data = node.data;
  const entries: HandlerEntry[] = [];
  if (data.onSuccess) {
    entries.push({
      node,
      label: 'on_success',
      target: data.onSuccess,
      maxLoopCount: data.onSuccessMaxLoopCount,
    });
  }
  if (data.onFailure) entries.push({ node, label: 'on_failure', target: data.onFailure });
  if (data.onSubmit) entries.push({ node, label: 'on_submit', target: data.onSubmit });
  if (data.onApprove) entries.push({ node, label: 'on_approve', target: data.onApprove });
  if (data.onRework?.transition) {
    entries.push({
      node,
      label: 'on_rework',
      target: data.onRework.transition,
      maxLoopCount: data.onRework.maxLoopCount,
    });
  }
  (data.customHandlers ?? []).forEach((handler) => {
    const name = String(handler?.name ?? '').trim();
    const target = String(handler?.transition ?? '').trim();
    if (name && target) {
      entries.push({
        node,
        label: name,
        target,
        maxLoopCount: handler?.maxLoopCount,
      });
    }
  });
  return entries;
}

function computeCyclicExecutorEdges(
  nodes: ReadonlyArray<{ id?: string; data: DataLike }>,
  startNodeId: string,
): Set<string> {
  const nodesById = new Map(nodes.map((node) => [node.id, node]));
  const cyclicEdges = new Set<string>();
  if (!startNodeId || !nodesById.has(startNodeId)) {
    return cyclicEdges;
  }
  const visited = new Set<string>();
  const stack = new Set<string>();
  const dfs = (nodeId: string) => {
    const node = nodesById.get(nodeId);
    if (!node) return;
    visited.add(nodeId);
    stack.add(nodeId);
    collectHandlerEntries(node).forEach((entry) => {
      const target = entry.target;
      if (!target || !nodesById.has(target)) return;
      if (stack.has(target)) {
        cyclicEdges.add(`${node.id}::${entry.label}`);
        return;
      }
      if (!visited.has(target)) {
        dfs(target);
      }
    });
    stack.delete(nodeId);
  };
  dfs(startNodeId);
  return cyclicEdges;
}

export function validateFlow(
  nodes: ReadonlyArray<FlowGraphNode>,
  meta: FlowMetadata,
  skillsCatalog: ReadonlyArray<CatalogItem> | null | undefined,
  subagentsCatalog: ReadonlyArray<CatalogItem> | null | undefined,
): ValidationIssue[] {
  const errors: ValidationIssue[] = [];
  const nodeIds = nodes.map((node) => node.id);
  const uniqueIds = new Set(nodeIds);
  const nodesById = new Map(nodes.map((node) => [node.id, node]));
  const cyclicExecutorEdges = computeCyclicExecutorEdges(nodes, meta.startNodeId);
  if (nodes.length === 0) {
    errors.push('Flow has no nodes.');
  }
  if (!meta.startNodeId) {
    errors.push('start_node_id is not set.');
  } else if (!uniqueIds.has(meta.startNodeId)) {
    errors.push(`start_node_id not found: ${meta.startNodeId}`);
  }
  if (!meta.failureNodeId) {
    errors.push('failure_node_id is not set.');
  } else if (!uniqueIds.has(meta.failureNodeId)) {
    errors.push(`failure_node_id not found: ${meta.failureNodeId}`);
  } else {
    const failureNode = nodesById.get(meta.failureNodeId);
    const failureKind = normalizeNodeKind(failureNode?.data ?? {});
    if (failureKind !== 'terminal') {
      errors.push(`failure_node_id must reference terminal node: ${meta.failureNodeId}`);
    }
  }
  if (!meta.codingAgent) {
    errors.push('coding_agent is not set.');
  }
  if (uniqueIds.size !== nodeIds.length) {
    const seen = new Set<string>();
    nodeIds.forEach((id) => {
      if (seen.has(id)) {
        errors.push(`Duplicate node ID: ${id}`);
      }
      seen.add(id);
    });
  }

  const skillsByCanonical = new Map<string, CatalogItem>(
    (skillsCatalog ?? []).map((skill) => [skill.canonical, skill]),
  );
  const subagentsByCanonical = new Map<string, CatalogItem>(
    (subagentsCatalog ?? []).map((subagent) => [subagent.canonical, subagent]),
  );

  nodes.forEach((node) => {
    const data = (node.data ?? {}) as FlowNodeData;
    const kind = normalizeNodeKind(data);
    const routingType = String(data.routingType ?? '').trim().toLowerCase();
    if (!kind) {
      errors.push(`type is not set: ${node.id}`);
    }
    if (data.skillRefs && data.skillRefs.length > 0 && kind !== 'ai') {
      errors.push(`skill_refs are allowed only for AI nodes: ${node.id}`);
    }
    if (data.subagentRefs && data.subagentRefs.length > 0 && kind !== 'ai') {
      errors.push(`subagent_refs are allowed only for AI nodes: ${node.id}`);
    }
    if (data.mcpRefs && data.mcpRefs.length > 0 && kind !== 'ai') {
      errors.push(`mcp_refs are allowed only for AI nodes: ${node.id}`);
    }
    if (data.skillRefs && skillsByCanonical.size > 0) {
      data.skillRefs.forEach((ref) => {
        const skill = skillsByCanonical.get(ref);
        if (!skill) {
          errors.push(`Skill ref not found: ${ref}`);
          return;
        }
        if (skill.status !== 'published') {
          errors.push(`Skill ref not published: ${ref}`);
        }
        if (meta.codingAgent && skill.codingAgent !== meta.codingAgent) {
          errors.push(`Skill ref does not match coding_agent: ${ref}`);
        }
      });
    }
    if (data.subagentRefs && subagentsByCanonical.size > 0) {
      data.subagentRefs.forEach((ref) => {
        const subagent = subagentsByCanonical.get(ref);
        if (!subagent) {
          errors.push(`Subagent ref not found: ${ref}`);
          return;
        }
        if (subagent.status !== 'published') {
          errors.push(`Subagent ref not published: ${ref}`);
        }
        if (meta.codingAgent && subagent.codingAgent !== meta.codingAgent) {
          errors.push(`Subagent ref does not match coding_agent: ${ref}`);
        }
      });
    }

    if (kind !== 'command') {
      if (!Array.isArray(data.executionContext)) {
        errors.push(`execution_context is not set: ${node.id}`);
      } else {
        data.executionContext.forEach((entry) => {
          if (!entry?.type) {
            errors.push(`execution_context type is not set: ${node.id}`);
            return;
          }
          if (!EXECUTION_CONTEXT_TYPES.some((item) => item.value === entry.type)) {
            errors.push(`execution_context type is not supported: ${node.id}`);
          }
          if (entry.required === undefined || entry.required === null) {
            errors.push(`execution_context required is not set: ${node.id}`);
          }
          if (kind === 'human_input' && (entry.modifiable === undefined || entry.modifiable === null)) {
            errors.push(`human_input execution_context modifiable flag is missing: ${node.id}`);
          }
          if (entry.type === 'artifact_ref') {
            if (!entry.path) {
              errors.push(`execution_context path is not set: ${node.id}`);
            }
            if (!entry.scope) {
              errors.push(`execution_context scope is not set: ${node.id}`);
            }
            if (entry.scope === 'project') {
              validateProjectPathForMultirepoMode(Boolean(meta.multirepository), node.id, entry.path, errors);
            }
            if (entry.transfer_mode && !['by_ref', 'by_value'].includes(entry.transfer_mode)) {
              errors.push(`execution_context transfer_mode is not supported: ${node.id}`);
            }
            if ((entry.transfer_mode || 'by_ref') === 'by_value' && kind !== 'ai') {
              errors.push(`execution_context transfer_mode=by_value is supported only for ai nodes: ${node.id}`);
            }
            if (entry.scope === 'run' && !entry.node_id) {
              errors.push(`execution_context node_id is not set for run-scope artifact: ${node.id}`);
            }
          }
        });
      }
    }

    const checkPathList = (
      items: ReadonlyArray<Record<string, unknown>> | undefined,
      label: string,
    ) => {
      if (!Array.isArray(items)) return;
      items.forEach((item) => {
        if (!item) {
          errors.push(`${label} entry is not set: ${node.id}`);
          return;
        }
        if (item.required === undefined || item.required === null) {
          errors.push(`${label} required is not set: ${node.id}`);
        }
        if (!item.path) {
          errors.push(`${label} path is not set: ${node.id}`);
        }
        if (!item.scope) {
          errors.push(`${label} scope is not set: ${node.id}`);
        }
        if (item.scope === 'project') {
          validateProjectPathForMultirepoMode(Boolean(meta.multirepository), node.id, item.path, errors);
        }
        if (label === 'produced_artifacts' && (kind === 'ai' || kind === 'command') && item.modifiable === true) {
          errors.push(`produced_artifacts modifiable=true is not supported for ai/command nodes: ${node.id}`);
        }
        if (label === 'expected_mutations' && item.scope && item.scope !== 'project') {
          errors.push(`expected_mutations only supports project scope: ${node.id}`);
        }
        if (label === 'expected_mutations' && item.node_id && !hasGlobPattern(item.path)) {
          errors.push(`expected_mutations node_id is only allowed for glob paths: ${node.id}`);
        }
      });
    };
    checkPathList(data.producedArtifacts as Array<Record<string, unknown>> | undefined, 'produced_artifacts');
    checkPathList(data.expectedMutations as Array<Record<string, unknown>> | undefined, 'expected_mutations');

    if (kind === 'human_input') {
      if (!String(data.instruction ?? '').trim()) {
        errors.push(`human_input requires instruction: ${node.id}`);
      }
      if (!Array.isArray(data.executionContext) || data.executionContext.length === 0) {
        errors.push(`human_input requires execution_context artifact_ref entries: ${node.id}`);
      } else {
        data.executionContext.forEach((entry) => {
          if ((entry?.type ?? '') !== 'artifact_ref') {
            errors.push(`human_input supports only artifact_ref execution_context: ${node.id}`);
          }
          if ((entry?.transfer_mode ?? 'by_ref') !== 'by_ref') {
            errors.push(`human_input execution_context supports only transfer_mode=by_ref: ${node.id}`);
          }
          if ((entry?.scope ?? 'run') !== 'run') {
            errors.push(`human_input execution_context supports only scope=run: ${node.id}`);
          }
          if (!entry?.node_id) {
            errors.push(`human_input run-scoped artifact_ref requires node_id: ${node.id}`);
          }
        });
      }
    }

    const transitions: Array<[string, string]> = [];
    const customHandlers = Array.isArray(data.customHandlers) ? data.customHandlers : [];
    if (data.onSuccess) transitions.push(['on_success', data.onSuccess]);
    if (data.onFailure) transitions.push(['on_failure', data.onFailure]);
    if (data.onSubmit) transitions.push(['on_submit', data.onSubmit]);
    if (data.onApprove) transitions.push(['on_approve', data.onApprove]);
    if (data.onRework?.transition) {
      transitions.push(['on_rework', data.onRework.transition]);
    }
    customHandlers.forEach((handler) => {
      const name = String(handler?.name ?? '').trim();
      const transition = String(handler?.transition ?? '').trim();
      if (!name.startsWith('on_')) {
        errors.push(`AI custom handler name must start with on_: ${node.id}`);
        return;
      }
      if (AI_DYNAMIC_RESERVED_HANDLERS.has(name)) {
        errors.push(`AI dynamic node forbids system handler name in custom handlers: ${node.id} -> ${name}`);
      }
      if (transition) {
        transitions.push([name, transition]);
      }
      const maxLoopCount = handler?.maxLoopCount;
      if (maxLoopCount !== null && maxLoopCount !== undefined) {
        if (!Number.isInteger(maxLoopCount) || maxLoopCount < 1) {
          errors.push(`AI custom handler max_loop_count must be integer >= 1: ${node.id} -> ${name}`);
        }
      }
      const sessionPolicy = String(handler?.sessionPolicy ?? '').trim();
      if (sessionPolicy && !['new_session', 'resume_previous_session'].includes(sessionPolicy)) {
        errors.push(`AI custom handler session_policy must be new_session|resume_previous_session: ${node.id} -> ${name}`);
      }
    });
    transitions.forEach(([label, target]) => {
      if (target && !uniqueIds.has(target)) {
        errors.push(`Invalid transition ${label} from ${node.id} -> ${target}`);
      }
    });
    if (data.onRework?.transition && !['ai', 'command', 'human_input', 'human_approval'].includes(kind)) {
      errors.push(`on_rework is allowed only for ai, command, human_input and human_approval nodes: ${node.id}`);
    }

    if (kind === 'terminal') {
      if (transitions.length > 0) {
        errors.push(`Terminal node cannot have transitions: ${node.id}`);
      }
      return;
    }

    if (kind === 'ai' || kind === 'command') {
      if (data.onFailure) {
        errors.push(`Executor node forbids on_failure: ${node.id}`);
      }
      if (kind === 'command' && !data.onSuccess) {
        errors.push(`Executor node requires on_success: ${node.id}`);
      }
      if (data.onRework?.transition) {
        if (data.onRework.keepChanges === undefined || data.onRework.keepChanges === null) {
          errors.push(`keep_changes is required for on_rework handler on node: ${node.id}`);
        }
        const sessionPolicy = String(data.onRework.sessionPolicy ?? '').trim();
        if (!sessionPolicy) {
          errors.push(`session_policy is required for on_rework handler on node: ${node.id}`);
        } else if (!['new_session', 'resume_previous_session'].includes(sessionPolicy)) {
          errors.push(`session_policy must be new_session or resume_previous_session for handler on_rework on node: ${node.id}`);
        }
      }
      collectHandlerEntries({ id: node.id, data }).forEach((entry) => {
        if (cyclicExecutorEdges.has(`${node.id}::${entry.label}`)
          && (entry.maxLoopCount === null || entry.maxLoopCount === undefined)) {
          errors.push(`max_loop_count is required for cyclic transition ${entry.label} on node: ${node.id}`);
        }
      });
      if (kind === 'ai') {
        if (!routingType) {
          errors.push(`AI node requires routing_type: ${node.id}`);
        } else if (!['static', 'dynamic'].includes(routingType)) {
          errors.push(`AI node routing_type must be static|dynamic: ${node.id}`);
        } else if (routingType === 'static') {
          if (!data.onSuccess) {
            errors.push(`AI static node requires on_success: ${node.id}`);
          }
        } else if (routingType === 'dynamic') {
          const hasCustomDynamicHandler = customHandlers.some((handler) => {
            const name = String(handler?.name ?? '').trim();
            return name.startsWith('on_') && !AI_DYNAMIC_RESERVED_HANDLERS.has(name);
          });
          const hasSystemDynamicHandler = !!data.onSuccess || !!data.onRework?.transition;
          if (!hasCustomDynamicHandler && !hasSystemDynamicHandler) {
            errors.push(`AI dynamic node requires at least one route handler (on_success, on_rework or custom on_*): ${node.id}`);
          }
        }
      }
    }
    if (data.retryPolicy !== undefined && data.retryPolicy !== null) {
      if (kind !== 'ai') {
        errors.push(`retry_policy is allowed only for AI nodes: ${node.id}`);
      } else if (typeof data.retryPolicy !== 'object' || Array.isArray(data.retryPolicy)) {
        errors.push(`retry_policy must be object for AI node: ${node.id}`);
      } else {
        const attempts = Number.parseInt(String(data.retryPolicy.attempts), 10);
        const onErrors = Array.isArray(data.retryPolicy.onErrors) ? data.retryPolicy.onErrors : [];
        if (!Number.isInteger(attempts) || attempts < 1) {
          errors.push(`retry_policy.attempts must be >= 1 for AI node: ${node.id}`);
        }
        if (onErrors.length === 0 || onErrors.some((item) => !String(item ?? '').trim())) {
          errors.push(`retry_policy.on_errors must be a non-empty string array for AI node: ${node.id}`);
        }
      }
    }
    if (kind === 'ai' && node.id === meta.startNodeId && !String(data.instruction ?? '').trim()) {
      errors.push(`Start AI node requires instruction: ${node.id}`);
    }

    if (kind === 'human_input') {
      if (!data.onSubmit) {
        errors.push(`human_input requires on_submit: ${node.id}`);
      }
      if (!data.onRework?.transition) {
        errors.push(`human_input requires on_rework: ${node.id}`);
      }
    }

    if (kind === 'human_approval') {
      if (!data.onApprove) {
        errors.push(`human_approval requires on_approve: ${node.id}`);
      }
      if (!data.onRework?.transition) {
        errors.push(`human_approval requires on_rework: ${node.id}`);
      }
    }
  });

  if (meta.startNodeId && uniqueIds.has(meta.startNodeId)) {
    const edges = buildEdges([...nodes]);
    const adjacency = new Map<string, string[]>();
    edges.forEach((edge) => {
      if (!adjacency.has(edge.source)) adjacency.set(edge.source, []);
      adjacency.get(edge.source)!.push(edge.target);
    });
    const visited = new Set<string>([meta.startNodeId]);
    const queue = [meta.startNodeId];
    while (queue.length) {
      const current = queue.shift()!;
      const nextNodes = adjacency.get(current) || [];
      nextNodes.forEach((next) => {
        if (!visited.has(next)) {
          visited.add(next);
          queue.push(next);
        }
      });
    }
    nodeIds.forEach((id) => {
      if (!visited.has(id)) {
        errors.push(`Unreachable node: ${id}`);
      }
    });
  }

  const contractsByNode = buildHumanInputArtifactContracts(nodes);

  nodes.forEach((node) => {
    const data = (node.data ?? {}) as FlowNodeData;
    const kind = normalizeNodeKind(data);
    if (kind !== 'human_input') return;
    const contract = contractsByNode.get(node.id) ?? {
      predecessorIds: [] as string[],
      expectedArtifacts: [] as Array<Record<string, unknown>>,
      expectedKeys: new Set<string>(),
      collisions: new Map<string, string[]>(),
    };
    if (contract.predecessorIds.length > 0 && contract.expectedKeys.size === 0) {
      errors.push(`human_input requires at least one execution_context artifact_ref with modifiable=true from predecessor nodes: ${node.id} <- [${contract.predecessorIds.join(', ') || 'unknown'}]`);
    }
    (data.executionContext ?? []).forEach((entry) => {
      if ((entry?.type ?? '') !== 'artifact_ref') {
        return;
      }
      if ((entry?.scope ?? 'run') !== 'run') {
        return;
      }
      const source = nodesById.get(entry.node_id ?? '');
      if (!source) {
        errors.push(`human_input execution_context source node not found: ${node.id} -> ${entry.node_id ?? ''}`);
        return;
      }
      const sourceKind = normalizeNodeKind(source.data ?? {});
      if (!['ai', 'command'].includes(sourceKind)) {
        errors.push(`human_input execution_context source node must be ai/command: ${node.id} -> ${entry.node_id ?? ''}`);
      }
      const sourceHasMatch = ((source.data as FlowNodeData)?.producedArtifacts ?? []).some((artifact) =>
        normalizeArtifactPath(artifact?.path) === normalizeArtifactPath(entry?.path)
        && normalizeArtifactScope(artifact?.scope) === normalizeArtifactScope(entry?.scope));
      if (!sourceHasMatch) {
        errors.push(`human_input execution_context must reference produced_artifacts: ${node.id} -> ${entry.node_id ?? ''}:${entry?.path ?? ''}`);
      }
    });
    contract.collisions.forEach((sources, key) => {
      errors.push(`human_input produced_artifacts collision in execution_context modifiable artifacts: ${node.id} -> ${key} <- [${sources.join(', ')}]`);
    });

    const declaredOutputCounts = toDeclaredArtifactCountMap(data.producedArtifacts);
    const declaredOutputs = toDeclaredArtifactKeySet(data.producedArtifacts);
    contract.expectedKeys.forEach((expected) => {
      if (!declaredOutputs.has(expected)) {
        errors.push(`human_input produced_artifacts missing required artifact from execution_context modifiable set: ${node.id} -> ${expected}`);
      }
    });
    declaredOutputCounts.forEach((count, declared) => {
      if (!contract.expectedKeys.has(declared)) {
        errors.push(`human_input produced_artifacts extra artifact not found in execution_context modifiable set: ${node.id} -> ${declared}`);
        return;
      }
      if (count > 1) {
        errors.push(`human_input produced_artifacts extra artifact not found in execution_context modifiable set: ${node.id} -> ${declared} (duplicate x${count})`);
      }
    });
  });

  return errors;
}
