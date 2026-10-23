/**
 * Валидация flow-графа (nodes + meta) перед сохранением.
 * Порт 1:1 из frontend/src/utils/flowValidator.js (770 строк) с TS-типами.
 */

import type { TFunction } from 'i18next';
import { i18n } from '@shared/i18n';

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

// Wire enum — must mirror the backend FlowValidator set (directory_ref | file_ref | artifact_ref).
export const EXECUTION_CONTEXT_TYPES = [
  { value: 'directory_ref', labelKey: 'flowEditor.contextTypeDirectory' },
  { value: 'file_ref', labelKey: 'flowEditor.contextTypeFile' },
  { value: 'artifact_ref', labelKey: 'flowEditor.contextTypeArtifact' },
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

interface ValidationIssueSink {
  push: (message: string) => number;
}

function hasGlobPattern(path: unknown): boolean {
  return typeof path === 'string' && path.includes('*');
}

function validateRepositoryAlias(alias: unknown, errors: ValidationIssueSink, t: TFunction): void {
  const normalized = String(alias ?? '').trim();
  if (!normalized) {
    errors.push(t('flowEditor.valRepoAliasRequired'));
    return;
  }
  if (!/^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$/.test(normalized)) {
    errors.push(t('flowEditor.valRepoAliasUnsafe', { alias: normalized }));
    return;
  }
  if (RESERVED_REPOSITORY_ALIASES.has(normalized.toLowerCase())) {
    errors.push(t('flowEditor.valRepoAliasReserved', { alias: normalized }));
  }
}

function validateRelativeProjectPath(
  path: unknown,
  original: unknown,
  errors: ValidationIssueSink,
  t: TFunction,
): void {
  const normalized = String(path ?? '').trim();
  if (!normalized) {
    errors.push(t('flowEditor.valProjectPathRequired', { path: String(original ?? '') }));
    return;
  }
  if (normalized.startsWith('/') || normalized.includes('..')) {
    errors.push(t('flowEditor.valProjectPathRelative', { path: String(original ?? '') }));
  }
}

function validateProjectPathForMultirepoMode(
  multirepo: boolean,
  nodeId: string,
  path: unknown,
  errors: ValidationIssueSink,
  t: TFunction,
): void {
  const normalized = String(path ?? '').trim();
  if (!normalized) return;
  const colon = normalized.indexOf(':');
  const hasAliasColon = colon > 0 && colon < normalized.length - 1;
  if (multirepo && !hasAliasColon) {
    errors.push(t('flowEditor.valMultiRepoAliasPath', { nodeId, path: normalized }));
    return;
  }
  if (!multirepo && hasAliasColon) {
    errors.push(t('flowEditor.valSingleRepoNoAlias', { nodeId, path: normalized }));
    return;
  }
  if (multirepo) {
    validateRepositoryAlias(normalized.slice(0, colon), errors, t);
    validateRelativeProjectPath(normalized.slice(colon + 1), normalized, errors, t);
  } else {
    validateRelativeProjectPath(normalized, normalized, errors, t);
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

export function validateFlowIssues(
  nodes: ReadonlyArray<FlowGraphNode>,
  meta: FlowMetadata,
  skillsCatalog: ReadonlyArray<CatalogItem> | null | undefined,
  subagentsCatalog: ReadonlyArray<CatalogItem> | null | undefined,
  t: TFunction = i18n.t,
  mcpServersCatalog: ReadonlyArray<CatalogItem> | null | undefined = [],
  mcpServersLoaded = false,
): ValidationIssue[] {
  const issues: ValidationIssue[] = [];
  let activeNodeId: string | undefined;
  const errors: ValidationIssueSink = {
    push: (message) => issues.push({ message, ...(activeNodeId ? { nodeId: activeNodeId } : {}) }),
  };
  const nodeIds = nodes.map((node) => node.id);
  const uniqueIds = new Set(nodeIds);
  const nodesById = new Map(nodes.map((node) => [node.id, node]));
  const cyclicExecutorEdges = computeCyclicExecutorEdges(nodes, meta.startNodeId);
  if (nodes.length === 0) {
    errors.push(t('flowEditor.valNoNodes'));
  }
  if (!meta.startNodeId) {
    errors.push(t('flowEditor.valStartNodeNotSet'));
  } else if (!uniqueIds.has(meta.startNodeId)) {
    errors.push(t('flowEditor.valStartNodeNotFound', { id: meta.startNodeId }));
  }
  if (!meta.failureNodeId) {
    errors.push(t('flowEditor.valFailureNodeNotSet'));
  } else if (!uniqueIds.has(meta.failureNodeId)) {
    errors.push(t('flowEditor.valFailureNodeNotFound', { id: meta.failureNodeId }));
  } else {
    const failureNode = nodesById.get(meta.failureNodeId);
    const failureKind = normalizeNodeKind(failureNode?.data ?? {});
    if (failureKind !== 'terminal') {
      activeNodeId = meta.failureNodeId;
      errors.push(t('flowEditor.valFailureNodeTerminal', { id: meta.failureNodeId }));
      activeNodeId = undefined;
    }
  }
  if (!meta.codingAgent) {
    errors.push(t('flowEditor.valCodingAgentNotSet'));
  }
  if (uniqueIds.size !== nodeIds.length) {
    const seen = new Set<string>();
    nodeIds.forEach((id) => {
      if (seen.has(id)) {
        activeNodeId = id;
        errors.push(t('flowEditor.valDuplicateNodeId', { id }));
        activeNodeId = undefined;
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
  const mcpServersByCanonical = new Map<string, CatalogItem>(
    (mcpServersCatalog ?? []).map((server) => [server.canonical.trim().toLowerCase(), server]),
  );

  nodes.forEach((node) => {
    activeNodeId = node.id;
    const data = (node.data ?? {}) as FlowNodeData;
    const kind = normalizeNodeKind(data);
    const routingType = String(data.routingType ?? '').trim().toLowerCase();
    if (!kind) {
      errors.push(t('flowEditor.valNodeTypeNotSet', { nodeId: node.id }));
    }
    if (kind === 'external_gate') {
      if (!String(data.adapterType ?? '').trim()) {
        errors.push(t('flowEditor.valAdapterTypeRequired', { nodeId: node.id }));
      }
      if (!String(data.onSuccess ?? '').trim()) {
        errors.push(t('flowEditor.valExternalGateHandlerRequired', { nodeId: node.id, handler: 'on_success' }));
      }
      if (!data.onRework || !String(data.onRework.transition ?? '').trim()) {
        errors.push(t('flowEditor.valExternalGateHandlerRequired', { nodeId: node.id, handler: 'on_rework' }));
      } else {
        const reworkLoop = data.onRework.maxLoopCount;
        if (reworkLoop === null || reworkLoop === undefined || reworkLoop < 1) {
          errors.push(t('flowEditor.valExternalGateLoopRequired', { nodeId: node.id }));
        }
        if (typeof data.onRework.keepChanges !== 'boolean') {
          errors.push(t('flowEditor.valExternalGateKeepChangesRequired', { nodeId: node.id }));
        }
        if (!String(data.onRework.sessionPolicy ?? '').trim()) {
          errors.push(t('flowEditor.valExternalGateSessionPolicyRequired', { nodeId: node.id }));
        }
      }
      const hasTimeout = (data.customHandlers ?? []).some(
        (handler) => String(handler?.name ?? '') === 'on_timeout' && String(handler?.transition ?? '').trim(),
      );
      if (!hasTimeout) {
        errors.push(t('flowEditor.valExternalGateHandlerRequired', { nodeId: node.id, handler: 'on_timeout' }));
      }
    }
    if (data.skillRefs && data.skillRefs.length > 0 && kind !== 'ai') {
      errors.push(t('flowEditor.valSkillRefsAiOnly', { nodeId: node.id }));
    }
    if (data.subagentRefs && data.subagentRefs.length > 0 && kind !== 'ai') {
      errors.push(t('flowEditor.valSubagentRefsAiOnly', { nodeId: node.id }));
    }
    if (data.mcpRefs && data.mcpRefs.length > 0 && kind !== 'ai') {
      errors.push(t('flowEditor.valMcpRefsAiOnly', { nodeId: node.id }));
    }
    if (kind === 'ai' && data.mcpRefs && mcpServersLoaded) {
      data.mcpRefs.forEach((ref) => {
        const normalizedRef = String(ref ?? '').trim().toLowerCase();
        if (!normalizedRef) {
          return;
        }
        const server = mcpServersByCanonical.get(normalizedRef);
        if (!server) {
          errors.push(t('flowEditor.valMcpRefNotFound', { ref }));
          return;
        }
        if (server.enabled === false) {
          errors.push(t('flowEditor.valMcpRefDisabled', { ref }));
        }
      });
    }
    if (data.skillRefs && skillsByCanonical.size > 0) {
      data.skillRefs.forEach((ref) => {
        const skill = skillsByCanonical.get(ref);
        if (!skill) {
          errors.push(t('flowEditor.valSkillRefNotFound', { ref }));
          return;
        }
        if (skill.status !== 'published') {
          errors.push(t('flowEditor.valSkillRefNotPublished', { ref }));
        }
        if (meta.codingAgent && skill.codingAgent !== meta.codingAgent) {
          errors.push(t('flowEditor.valSkillRefAgentMismatch', { ref }));
        }
      });
    }
    if (data.subagentRefs && subagentsByCanonical.size > 0) {
      data.subagentRefs.forEach((ref) => {
        const subagent = subagentsByCanonical.get(ref);
        if (!subagent) {
          errors.push(t('flowEditor.valSubagentRefNotFound', { ref }));
          return;
        }
        if (subagent.status !== 'published') {
          errors.push(t('flowEditor.valSubagentRefNotPublished', { ref }));
        }
        if (meta.codingAgent && subagent.codingAgent !== meta.codingAgent) {
          errors.push(t('flowEditor.valSubagentRefAgentMismatch', { ref }));
        }
      });
    }

    if (kind !== 'command') {
      if (!Array.isArray(data.executionContext)) {
        errors.push(t('flowEditor.valExecutionContextNotSet', { nodeId: node.id }));
      } else {
        data.executionContext.forEach((entry) => {
          if (!entry?.type) {
            errors.push(t('flowEditor.valContextTypeNotSet', { nodeId: node.id }));
            return;
          }
          if (!EXECUTION_CONTEXT_TYPES.some((item) => item.value === entry.type)) {
            errors.push(t('flowEditor.valContextTypeUnsupported', { nodeId: node.id }));
          }
          if (entry.required === undefined || entry.required === null) {
            errors.push(t('flowEditor.valContextRequiredNotSet', { nodeId: node.id }));
          }
          if (kind === 'human_input' && (entry.modifiable === undefined || entry.modifiable === null)) {
            errors.push(t('flowEditor.valContextModifiableMissing', { nodeId: node.id }));
          }
          if (entry.type === 'artifact_ref') {
            if (!entry.path) {
              errors.push(t('flowEditor.valContextPathNotSet', { nodeId: node.id }));
            }
            if (!entry.scope) {
              errors.push(t('flowEditor.valContextScopeNotSet', { nodeId: node.id }));
            }
            if (entry.scope === 'project') {
              validateProjectPathForMultirepoMode(Boolean(meta.multirepository), node.id, entry.path, errors, t);
            }
            if (entry.transfer_mode && !['by_ref', 'by_value'].includes(entry.transfer_mode)) {
              errors.push(t('flowEditor.valTransferModeUnsupported', { nodeId: node.id }));
            }
            if ((entry.transfer_mode || 'by_ref') === 'by_value' && kind !== 'ai') {
              errors.push(t('flowEditor.valTransferModeByValueAiOnly', { nodeId: node.id }));
            }
            if (entry.scope === 'run' && !entry.node_id) {
              errors.push(t('flowEditor.valContextNodeIdNotSet', { nodeId: node.id }));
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
          errors.push(t('flowEditor.valListEntryNotSet', { label, nodeId: node.id }));
          return;
        }
        if (item.required === undefined || item.required === null) {
          errors.push(t('flowEditor.valListRequiredNotSet', { label, nodeId: node.id }));
        }
        if (!item.path) {
          errors.push(t('flowEditor.valListPathNotSet', { label, nodeId: node.id }));
        }
        if (!item.scope) {
          errors.push(t('flowEditor.valListScopeNotSet', { label, nodeId: node.id }));
        }
        if (item.scope === 'project') {
          validateProjectPathForMultirepoMode(Boolean(meta.multirepository), node.id, item.path, errors, t);
        }
        if (label === 'produced_artifacts' && (kind === 'ai' || kind === 'command') && item.modifiable === true) {
          errors.push(t('flowEditor.valProducedModifiableUnsupported', { nodeId: node.id }));
        }
        if (label === 'expected_mutations' && item.scope && item.scope !== 'project') {
          errors.push(t('flowEditor.valMutationsProjectScopeOnly', { nodeId: node.id }));
        }
        if (label === 'expected_mutations' && item.node_id && !hasGlobPattern(item.path)) {
          errors.push(t('flowEditor.valMutationsNodeIdGlobOnly', { nodeId: node.id }));
        }
      });
    };
    checkPathList(data.producedArtifacts as Array<Record<string, unknown>> | undefined, 'produced_artifacts');
    checkPathList(data.expectedMutations as Array<Record<string, unknown>> | undefined, 'expected_mutations');

    if (kind === 'human_input') {
      if (!String(data.instruction ?? '').trim()) {
        errors.push(t('flowEditor.valHumanInputRequiresInstruction', { nodeId: node.id }));
      }
      if (!Array.isArray(data.executionContext) || data.executionContext.length === 0) {
        errors.push(t('flowEditor.valHumanInputRequiresContext', { nodeId: node.id }));
      } else {
        data.executionContext.forEach((entry) => {
          if ((entry?.type ?? '') !== 'artifact_ref') {
            errors.push(t('flowEditor.valHumanInputOnlyArtifactRef', { nodeId: node.id }));
          }
          if ((entry?.transfer_mode ?? 'by_ref') !== 'by_ref') {
            errors.push(t('flowEditor.valHumanInputOnlyByRef', { nodeId: node.id }));
          }
          if ((entry?.scope ?? 'run') !== 'run') {
            errors.push(t('flowEditor.valHumanInputOnlyRunScope', { nodeId: node.id }));
          }
          if (!entry?.node_id) {
            errors.push(t('flowEditor.valHumanInputRequiresNodeId', { nodeId: node.id }));
          }
        });
      }
    }

    const transitions: Array<[string, string]> = [];
    const customHandlers = Array.isArray(data.customHandlers) ? data.customHandlers : [];
    const seenHandlerNames = new Set<string>();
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
        errors.push(t('flowEditor.valHandlerNamePrefix', { nodeId: node.id }));
        return;
      }
      if (AI_DYNAMIC_RESERVED_HANDLERS.has(name)) {
        errors.push(t('flowEditor.valHandlerNameReserved', { nodeId: node.id, name }));
      }
      if (seenHandlerNames.has(name)) {
        // Дубликат имени → YAML с повторным ключом: сервер взял бы последний молча,
        // наш парсер упал бы на ре-импорте собственного драфта.
        errors.push(t('flowEditor.valHandlerNameDuplicate', { nodeId: node.id, name }));
      }
      seenHandlerNames.add(name);
      if (!transition) {
        // Иначе хендлер молча исчезнет из сохранённого YAML, оставаясь в панели.
        errors.push(t('flowEditor.valHandlerTransitionRequired', { nodeId: node.id, handler: name }));
      }
      if (transition) {
        transitions.push([name, transition]);
      }
      const maxLoopCount = handler?.maxLoopCount;
      if (maxLoopCount !== null && maxLoopCount !== undefined) {
        if (!Number.isInteger(maxLoopCount) || maxLoopCount < 1) {
          errors.push(t('flowEditor.valHandlerMaxLoopCount', { nodeId: node.id, name }));
        }
      }
      const sessionPolicy = String(handler?.sessionPolicy ?? '').trim();
      if (sessionPolicy && !['new_session', 'resume_previous_session'].includes(sessionPolicy)) {
        errors.push(t('flowEditor.valHandlerSessionPolicy', { nodeId: node.id, name }));
      }
    });
    transitions.forEach(([label, target]) => {
      if (target && !uniqueIds.has(target)) {
        errors.push(t('flowEditor.valInvalidTransition', { label, nodeId: node.id, target }));
      }
    });
    // external_gate тоже требует on_rework (см. блок выше и FlowValidator.java) —
    // общее ограничение вида его не должно касаться.
    if (data.onRework?.transition
      && !['ai', 'command', 'human_input', 'human_approval', 'external_gate'].includes(kind)) {
      errors.push(t('flowEditor.valOnReworkKindNotAllowed', { nodeId: node.id }));
    }

    if (kind === 'terminal') {
      if (transitions.length > 0) {
        errors.push(t('flowEditor.valTerminalNoTransitions', { nodeId: node.id }));
      }
      return;
    }

    if (kind === 'ai' || kind === 'command') {
      if (data.onFailure) {
        errors.push(t('flowEditor.valExecutorNoOnFailure', { nodeId: node.id }));
      }
      if (kind === 'command' && !data.onSuccess) {
        errors.push(t('flowEditor.valExecutorRequiresOnSuccess', { nodeId: node.id }));
      }
      if (data.onRework?.transition) {
        if (data.onRework.keepChanges === undefined || data.onRework.keepChanges === null) {
          errors.push(t('flowEditor.valKeepChangesRequired', { nodeId: node.id }));
        }
        const sessionPolicy = String(data.onRework.sessionPolicy ?? '').trim();
        if (!sessionPolicy) {
          errors.push(t('flowEditor.valSessionPolicyRequired', { nodeId: node.id }));
        } else if (!['new_session', 'resume_previous_session'].includes(sessionPolicy)) {
          errors.push(t('flowEditor.valSessionPolicyInvalid', { nodeId: node.id }));
        }
      }
      collectHandlerEntries({ id: node.id, data }).forEach((entry) => {
        if (cyclicExecutorEdges.has(`${node.id}::${entry.label}`)
          && (entry.maxLoopCount === null || entry.maxLoopCount === undefined)) {
          errors.push(t('flowEditor.valMaxLoopCountRequired', { label: entry.label, nodeId: node.id }));
        }
      });
      if (kind === 'ai') {
        if (!routingType) {
          errors.push(t('flowEditor.valAiRequiresRoutingType', { nodeId: node.id }));
        } else if (!['static', 'dynamic'].includes(routingType)) {
          errors.push(t('flowEditor.valAiRoutingTypeInvalid', { nodeId: node.id }));
        } else if (routingType === 'static') {
          if (!data.onSuccess) {
            errors.push(t('flowEditor.valAiStaticRequiresOnSuccess', { nodeId: node.id }));
          }
          // Сервер требует «ровно один on_success» у static-ai: подсвечиваем
          // кастомные хендлеры до отправки, а не ошибкой 400 от бэкенда.
          const hasCustomHandler = customHandlers.some((handler) => {
            const name = String(handler?.name ?? '').trim();
            return name.startsWith('on_') && !AI_DYNAMIC_RESERVED_HANDLERS.has(name);
          });
          if (hasCustomHandler) {
            errors.push(t('flowEditor.valAiStaticSingleHandler', { nodeId: node.id }));
          }
        } else if (routingType === 'dynamic') {
          const hasCustomDynamicHandler = customHandlers.some((handler) => {
            const name = String(handler?.name ?? '').trim();
            return name.startsWith('on_') && !AI_DYNAMIC_RESERVED_HANDLERS.has(name);
          });
          const hasSystemDynamicHandler = !!data.onSuccess || !!data.onRework?.transition;
          if (!hasCustomDynamicHandler && !hasSystemDynamicHandler) {
            errors.push(t('flowEditor.valAiDynamicRequiresHandler', { nodeId: node.id }));
          }
        }
      }
    }
    if (data.retryPolicy !== undefined && data.retryPolicy !== null) {
      // command тоже декларирует retry_policy в серверной схеме — ругаемся только
      // на прочие kind'ы (гейты/terminal).
      if (kind !== 'ai' && kind !== 'command') {
        errors.push(t('flowEditor.valRetryPolicyAiOnly', { nodeId: node.id }));
      } else if (typeof data.retryPolicy !== 'object' || Array.isArray(data.retryPolicy)) {
        errors.push(t('flowEditor.valRetryPolicyMustBeObject', { nodeId: node.id }));
      } else {
        const attempts = Number.parseInt(String(data.retryPolicy.attempts), 10);
        const onErrors = Array.isArray(data.retryPolicy.onErrors) ? data.retryPolicy.onErrors : [];
        if (!Number.isInteger(attempts) || attempts < 1) {
          errors.push(t('flowEditor.valRetryPolicyAttempts', { nodeId: node.id }));
        }
        if (onErrors.length === 0 || onErrors.some((item) => !String(item ?? '').trim())) {
          errors.push(t('flowEditor.valRetryPolicyOnErrors', { nodeId: node.id }));
        }
      }
    }
    if (kind === 'ai' && node.id === meta.startNodeId && !String(data.instruction ?? '').trim()) {
      errors.push(t('flowEditor.valStartAiRequiresInstruction', { nodeId: node.id }));
    }

    if (kind === 'human_input') {
      if (!data.onSubmit) {
        errors.push(t('flowEditor.valHumanInputRequiresOnSubmit', { nodeId: node.id }));
      }
      if (!data.onRework?.transition) {
        errors.push(t('flowEditor.valHumanInputRequiresOnRework', { nodeId: node.id }));
      }
    }

    if (kind === 'human_approval') {
      if (!data.onApprove) {
        errors.push(t('flowEditor.valHumanApprovalRequiresOnApprove', { nodeId: node.id }));
      }
      if (!data.onRework?.transition) {
        errors.push(t('flowEditor.valHumanApprovalRequiresOnRework', { nodeId: node.id }));
      }
    }

    // Rework гейта — возврат к уже выполненной ноде за её checkpoint'ом, а не ветка «нет».
    // Бэкенд отбраковывает такой флоу на публикации (FlowValidator.validateForPublish);
    // здесь это лишь подсветка в Problems bar, сохранить черновик по-прежнему можно.
    if ((kind === 'human_input' || kind === 'human_approval') && data.onRework?.transition) {
      const target = nodesById.get(data.onRework.transition);
      const targetKind = target ? normalizeNodeKind(target.data ?? {}) : null;
      if (targetKind && targetKind !== 'ai' && targetKind !== 'command') {
        errors.push(t('flowEditor.valGateReworkTargetKind', {
          nodeId: node.id,
          target: data.onRework.transition,
          kind: targetKind,
        }));
      }
    }
  });
  activeNodeId = undefined;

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
        activeNodeId = id;
        errors.push(t('flowEditor.valUnreachableNode', { id }));
      }
    });
    activeNodeId = undefined;
  }

  const contractsByNode = buildHumanInputArtifactContracts(nodes);

  nodes.forEach((node) => {
    activeNodeId = node.id;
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
      errors.push(t('flowEditor.valHumanInputRequiresModifiable', {
        nodeId: node.id,
        sources: contract.predecessorIds.join(', ') || 'unknown',
      }));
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
        errors.push(t('flowEditor.valContextSourceNotFound', { nodeId: node.id, source: entry.node_id ?? '' }));
        return;
      }
      const sourceKind = normalizeNodeKind(source.data ?? {});
      if (!['ai', 'command'].includes(sourceKind)) {
        errors.push(t('flowEditor.valContextSourceKind', { nodeId: node.id, source: entry.node_id ?? '' }));
      }
      const sourceHasMatch = ((source.data as FlowNodeData)?.producedArtifacts ?? []).some((artifact) =>
        normalizeArtifactPath(artifact?.path) === normalizeArtifactPath(entry?.path)
        && normalizeArtifactScope(artifact?.scope) === normalizeArtifactScope(entry?.scope));
      if (!sourceHasMatch) {
        errors.push(t('flowEditor.valContextMustReferenceProduced', {
          nodeId: node.id,
          source: entry.node_id ?? '',
          path: entry?.path ?? '',
        }));
      }
    });
    contract.collisions.forEach((sources, key) => {
      errors.push(t('flowEditor.valProducedCollision', {
        nodeId: node.id,
        key,
        sources: sources.join(', '),
      }));
    });

    const declaredOutputCounts = toDeclaredArtifactCountMap(data.producedArtifacts);
    const declaredOutputs = toDeclaredArtifactKeySet(data.producedArtifacts);
    contract.expectedKeys.forEach((expected) => {
      if (!declaredOutputs.has(expected)) {
        errors.push(t('flowEditor.valProducedMissingRequired', { nodeId: node.id, key: expected }));
      }
    });
    declaredOutputCounts.forEach((count, declared) => {
      if (!contract.expectedKeys.has(declared)) {
        errors.push(t('flowEditor.valProducedExtra', { nodeId: node.id, key: declared }));
        return;
      }
      if (count > 1) {
        errors.push(t('flowEditor.valProducedExtraDuplicate', { nodeId: node.id, key: declared, count }));
      }
    });
  });

  return issues;
}

/** Backward-compatible text-only validation API used by save/publish callers. */
export function validateFlow(
  nodes: ReadonlyArray<FlowGraphNode>,
  meta: FlowMetadata,
  skillsCatalog: ReadonlyArray<CatalogItem> | null | undefined,
  subagentsCatalog: ReadonlyArray<CatalogItem> | null | undefined,
  t: TFunction = i18n.t,
  mcpServersCatalog: ReadonlyArray<CatalogItem> | null | undefined = [],
  mcpServersLoaded = false,
): string[] {
  return validateFlowIssues(nodes, meta, skillsCatalog, subagentsCatalog, t, mcpServersCatalog, mcpServersLoaded)
    .map((issue) => issue.message);
}
