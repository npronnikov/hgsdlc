/**
 * useFlowYaml — срез YAML view/импорт/экспорт.
 *
 * Использует общий rawFlowYaml композитора, владеет showYaml; предоставляет buildFlowYaml (сериализация графа)
 * и importFlowYaml (парсинг YAML с meta). buildFlowYaml — детерминированная функция
 * от nodes + flowMeta + flowVersion.
 *
 * Срез из useFlowEditor.js (lines 683-904, 1208-1255).
 */

import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { stringify as stringifyYaml, YAMLParseError } from 'yaml';

import { message } from '@shared/index';

import {
  DEFAULT_AI_ROUTING_TYPE,
  parseFlowYamlWithMeta,
  extractSemanticEdges,
} from '../../lib';
import { normalizeNodeKind } from '../../lib/humanInputArtifacts';
import { isClearedResourceRef, roleAssignmentsFromData } from '../../lib/flowSerializer';
import { AI_DYNAMIC_RESERVED_HANDLERS } from '../../lib/flowValidator';
import type {
  FlowGraphNode,
  FlowNodeData,
  EdgeDirection,
  FlowMetadata,
} from '../../lib/types';

export interface UseFlowYamlDeps {
  rawFlowYaml: string;
  setRawFlowYaml: (value: string) => void;
  nodes: FlowGraphNode[];
  flowMeta: FlowMetadata;
  flowVersion: string;
  graphDirection: EdgeDirection;
  isCreateMode: boolean;
  selectedNodeId: string | null;
  setFlowMeta: (updater: (prev: FlowMetadata) => FlowMetadata) => void;
  setNodes: (updater: (prev: FlowGraphNode[]) => FlowGraphNode[]) => void;
  setSelectedNodeId: (id: string | null) => void;
}

export interface ImportFlowYamlOptions {
  /** Не показывать message.success/error. */
  silent?: boolean;
  /** Сохранить текущую выбранную ноду, если она осталась в импортируемом графе. */
  preserveSelectedNodeId?: boolean;
  /**
   * Сохранить ручную раскладку нод (position), если структура графа
   * (id+kind нод + рёбра) не изменилась — правились только текстовые поля.
   * Порт computeGraphStructureSignature из useFlowEditor.js:43-53.
   */
  preservePositionsIfStructureUnchanged?: boolean;
}

export interface UseFlowYamlResult {
  rawFlowYaml: string;
  setRawFlowYaml: (value: string) => void;
  showYaml: boolean;
  setShowYaml: (value: boolean) => void;
  buildFlowYaml: () => string;
  importFlowYaml: (yamlString: string, options?: ImportFlowYamlOptions) => boolean;
}

/**
 * Сигнатура структуры графа (id+kind нод + рёбра) для сравнения «изменилась ли
 * структура при правке YAML». Порт 1:1 из frontend/src/hooks/useFlowEditor.js:43-53.
 */
export function computeGraphStructureSignature(nodes: FlowGraphNode[]): string {
  const nodeSignature = nodes
    .map((node) => [node.id, node.data?.nodeKind || node.data?.type || ''])
    .sort((left, right) => JSON.stringify(left).localeCompare(JSON.stringify(right)));
  const edgeSignature = extractSemanticEdges(nodes)
    .map((edge) => [edge.source, edge.target, edge.label])
    .sort((left, right) => JSON.stringify(left).localeCompare(JSON.stringify(right)));
  return JSON.stringify({ nodes: nodeSignature, edges: edgeSignature });
}

/**
 * Экранирует скалярное значение для инлайн-подстановки в собираемый вручную YAML.
 * stringify() сам решает, нужны ли кавычки (безопасные значения остаются plain).
 * lineWidth: 0 отключает автоперенос длинных строк; значения с переводом строки
 * stringify() отдаёт блочным скаляром (|-), непригодным для инлайна, — для них
 * падаем в JSON.stringify (валидный YAML-скаляр в двойных кавычках).
 * version: '1.1' — серверный парсер (SnakeYAML) читает YAML 1.1, где yes/no/on/off,
 * y/n, даты и пр. — не строки: такие скаляры обязаны уходить заквоченными, иначе
 * open→save молча превратит args: [--mode, on] в [--mode, true].
 */
function yamlScalar(value: string | null | undefined): string {
  const scalar = stringifyYaml(value ?? '', { lineWidth: 0, version: '1.1' }).replace(/\n$/, '');
  return scalar.includes('\n') ? JSON.stringify(value ?? '') : scalar;
}

/**
 * Ключи YAML-узла, которыми управляет эмиттер (значения берутся из data, не из rawNode).
 * Всё, чего нет в списке (command_spec, поля гейтов, будущие поля сервера), переносится
 * в выходной YAML как есть — см. passthroughRawNodeLines. model/routing_type/retry_policy
 * управляются только для ai-нод (AI_ONLY_MANAGED_KEYS) — у остальных kind'ов они
 * проходят passthrough из rawNode. adapter эмитится явно для external_gate (см. ниже):
 * через passthrough он дал бы второй ключ adapter и YAML, невалидный для ре-импорта.
 */
const EMITTER_MANAGED_NODE_KEYS = new Set([
  'id', 'type', 'node_kind', 'nodeKind', 'gate_kind', 'gateKind', 'executor_kind', 'executorKind',
  'title', 'description', 'instruction', 'group_id',
  'execution_context', 'allowed_roles', 'allowedRoles', 'assignee', 'reviewers',
  'skill_refs', 'subagent_refs', 'mcp_refs', 'response_schema',
  'produced_artifacts', 'expected_mutations', 'adapter', 'rawNode',
]);

const AI_ONLY_MANAGED_KEYS = new Set(['model', 'routing_type', 'retry_policy', 'clarification']);

/**
 * Passthrough неуправляемых ключей сырого YAML-узла (data.rawNode): сериализуем пару
 * ключ-значение целиком yaml-библиотекой и переиндентируем под уровень ноды (4/6 пробелов).
 * version: '1.1' — как в yamlScalar: скаляры, которые серверный YAML-1.1-парсер
 * прочёл бы не строкой, уходят заквоченными.
 */
function passthroughRawNodeLines(data: FlowNodeData, nodeKind: string): string[] {
  const raw = data.rawNode;
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) {
    return [];
  }
  const lines: string[] = [];
  Object.entries(raw).forEach(([key, value]) => {
    if (EMITTER_MANAGED_NODE_KEYS.has(key) || key.startsWith('on_')) {
      return;
    }
    if (nodeKind === 'ai' && AI_ONLY_MANAGED_KEYS.has(key)) {
      return;
    }
    if (value === undefined) {
      return;
    }
    const serialized = stringifyYaml({ [key]: value }, { lineWidth: 0, version: '1.1' }).replace(/\n$/, '');
    serialized.split('\n').forEach((line, index) => {
      lines.push(index === 0 ? `    ${line}` : `      ${line}`);
    });
  });
  return lines;
}

/**
 * Сериализация графа в YAML. Детерминированная чистая функция от nodes + flowMeta +
 * flowVersion (бывшее тело хукового buildFlowYaml). Редактируемые поля эмитятся из data;
 * ключи, которыми UI не управляет, переносятся из data.rawNode (см. toNodeData) —
 * сохранение из режима графа не должно молча обрезать сервер-валидный сценарий.
 */
export function buildFlowYamlFromGraph(
  graphNodes: FlowGraphNode[],
  meta: FlowMetadata,
  graphFlowVersion: string,
): string {
  const version = graphFlowVersion || '0.1';
  const canonicalName = `${meta.flowId}@${version}`;
  const lines = [
    `id: ${yamlScalar(meta.flowId)}`,
    `version: "${version}"`,
    `canonical_name: ${yamlScalar(canonicalName)}`,
    `title: ${yamlScalar(meta.title)}`,
  ];
  const desc = meta.description || '';
  if (desc.includes('\n')) {
    lines.push('description: |');
    desc.split('\n').forEach((line) => lines.push(`  ${line}`));
  } else {
    lines.push(`description: ${yamlScalar(desc)}`);
  }
  lines.push(`start_node_id: ${yamlScalar(meta.startNodeId)}`);
  lines.push(`failure_node_id: ${yamlScalar(meta.failureNodeId)}`);
  lines.push(`fail_on_missing_declared_output: ${!!meta.failOnMissingDeclaredOutput}`);
  lines.push(`fail_on_missing_expected_mutation: ${!!meta.failOnMissingExpectedMutation}`);
  lines.push(`multirepository: ${!!meta.multirepository}`);
  if (meta.responseSchema && meta.responseSchema.trim()) {
    lines.push('response_schema:');
    meta.responseSchema.trim().split('\n').forEach((line) => lines.push(`  ${line}`));
  }
  lines.push('');
  if (meta.envFields?.length) {
    lines.push(stringifyYaml({ env_fields: meta.envFields }, { lineWidth: 0, version: '1.1' }).trimEnd());
    lines.push('');
  }
  if (meta.groups?.length) {
    lines.push(stringifyYaml({ groups: meta.groups }, { lineWidth: 0, version: '1.1' }).trimEnd());
    lines.push('');
  }
  lines.push('nodes:');
  graphNodes.forEach((node) => {
    const data = (node.data ?? {}) as FlowNodeData;
    lines.push(`  - id: ${yamlScalar(node.id)}`);
    if (data.groupId !== undefined) lines.push(`    group_id: ${yamlScalar(data.groupId)}`);
    if (data.title) {
      lines.push(`    title: ${yamlScalar(data.title)}`);
    }
    if (data.description) {
      if (data.description.includes('\n')) {
        lines.push('    description: |');
        data.description.split('\n').forEach((line) => lines.push(`      ${line}`));
      } else {
        lines.push(`    description: ${yamlScalar(data.description)}`);
      }
    }
    const nodeKind = normalizeNodeKind(data);
    lines.push(`    type: ${yamlScalar(nodeKind)}`);
    const aiRoutingType = nodeKind === 'ai'
      ? ((data.routingType || DEFAULT_AI_ROUTING_TYPE) === 'dynamic' ? 'dynamic' : 'static')
      : null;
    if (data.executionContext && data.executionContext.length > 0) {
      lines.push('    execution_context:');
      data.executionContext.forEach((entry) => {
        lines.push(`      - type: ${yamlScalar(entry.type)}`);
        lines.push(`        required: ${!!entry.required}`);
        if (entry.scope) {
          lines.push(`        scope: ${yamlScalar(entry.scope)}`);
        }
        if (entry.transfer_mode) {
          lines.push(`        transfer_mode: ${yamlScalar(entry.transfer_mode)}`);
        }
        if (entry.node_id) {
          lines.push(`        node_id: ${yamlScalar(entry.node_id)}`);
        }
        if (entry.path) {
          lines.push(`        path: ${yamlScalar(entry.path)}`);
        }
        if (nodeKind === 'human_input' && entry.type === 'artifact_ref') {
          lines.push(`        modifiable: ${entry.modifiable === true}`);
        }
      });
    } else {
      lines.push('    execution_context: []');
    }
    if (data.instruction) {
      lines.push('    instruction: |');
      data.instruction.split('\n').forEach((line) => lines.push(`      ${line}`));
    }
    if (nodeKind === 'ai' && data.model && String(data.model).trim()) {
      lines.push(`    model: ${yamlScalar(String(data.model).trim())}`);
    }
    // Preserve unknown, malformed and legacy assignments until server validation.
    const assignments = roleAssignmentsFromData(data);
    Object.entries(assignments).forEach(([key, value]) => {
      const serialized = stringifyYaml({ [key]: value }, { lineWidth: 0, version: '1.1' }).trimEnd();
      serialized.split('\n').forEach(line => lines.push(`    ${line}`));
    });
    if (nodeKind === 'ai') {
      lines.push(`    routing_type: ${aiRoutingType}`);
      const clarification = data.clarification ?? data.rawNode?.clarification;
      if (clarification !== undefined) {
        const yaml = stringifyYaml({ clarification }, { lineWidth: 0, version: '1.1' }).trimEnd();
        yaml.split('\n').forEach((line) => lines.push(`    ${line}`));
      }
    }
    if (nodeKind === 'ai' && data.retryPolicy) {
      const attempts = Number.parseInt(String(data.retryPolicy.attempts), 10);
      const onErrors = Array.isArray(data.retryPolicy.onErrors)
        ? data.retryPolicy.onErrors
          .map((item) => String(item || '').trim())
          .filter((item) => item.length > 0)
        : [];
      if (Number.isInteger(attempts) && attempts >= 1 && onErrors.length > 0) {
        lines.push('    retry_policy:');
        lines.push('      on_errors:');
        onErrors.forEach((item) => lines.push(`        - ${yamlScalar(item)}`));
        lines.push(`      attempts: ${attempts}`);
      }
    }
    const resourceRefs = {
      skill_refs: data.skillRefs,
      subagent_refs: data.subagentRefs,
      mcp_refs: data.mcpRefs,
    };
    Object.entries(resourceRefs).forEach(([key, refs]) => {
      if (Array.isArray(refs)) {
        const items = refs.filter((ref) => !isClearedResourceRef(ref));
        if (items.length === 0) return;
        lines.push(`    ${key}:`);
        items.forEach((ref) => lines.push(`      - ${yamlScalar(ref)}`));
      } else if (refs !== undefined) {
        // Keep malformed values in the payload so server validation can report them.
        const yaml = stringifyYaml({ [key]: refs }, { lineWidth: 0, version: '1.1' }).trimEnd();
        yaml.split('\n').forEach((line) => lines.push(`    ${line}`));
      }
    });
    if (data.responseSchema && data.responseSchema.trim()) {
      lines.push('    response_schema:');
      data.responseSchema.trim().split('\n').forEach((line) => lines.push(`      ${line}`));
    }
    if (data.producedArtifacts && data.producedArtifacts.length > 0) {
      lines.push('    produced_artifacts:');
      data.producedArtifacts.forEach((artifact) => {
        lines.push('      -');
        const artifactScope = artifact.scope;
        if (artifactScope) {
          lines.push(`        scope: ${yamlScalar(artifactScope)}`);
        }
        lines.push(`        path: ${yamlScalar(artifact.path)}`);
        lines.push(`        required: ${!!artifact.required}`);
      });
    } else {
      lines.push('    produced_artifacts: []');
    }
    if (data.expectedMutations && data.expectedMutations.length > 0) {
      lines.push('    expected_mutations:');
      data.expectedMutations.forEach((mutation) => {
        lines.push('      -');
        if (mutation.scope) {
          lines.push(`        scope: ${yamlScalar(mutation.scope)}`);
        }
        lines.push(`        path: ${yamlScalar(mutation.path)}`);
        if (mutation.node_id) {
          lines.push(`        node_id: ${yamlScalar(mutation.node_id)}`);
        }
        lines.push(`        required: ${!!mutation.required}`);
      });
    } else {
      lines.push('    expected_mutations: []');
    }
    // external_gate: Flow декларирует только provider type; конфигурация и секрет
    // выбираются late binding-ом при старте Run. adapter — managed-ключ (эмитится
    // отсюда из data.adapterType), поэтому passthrough его не дублирует.
    if (nodeKind === 'external_gate' && data.adapterType) {
      lines.push('    adapter:');
      lines.push(`      type: ${yamlScalar(data.adapterType)}`);
    }
    // on_success эмитится для всех kind'ов: у гейтов это сервер-легальный
    // дополнительный маршрут (additionalProperties), молча терять его нельзя.
    if (data.onSuccess) {
      lines.push('    on_success:');
      lines.push(`      transition: ${yamlScalar(data.onSuccess)}`);
      if ((data.onSuccessMaxLoopCount ?? 0) > 0) {
        lines.push(`      max_loop_count: ${data.onSuccessMaxLoopCount}`);
      }
    }
    if (data.onFailure) {
      lines.push('    on_failure:');
      lines.push(`      transition: ${yamlScalar(data.onFailure)}`);
    }
    if (data.onSubmit) {
      lines.push('    on_submit:');
      lines.push(`      transition: ${yamlScalar(data.onSubmit)}`);
    }
    if (data.onApprove) {
      lines.push('    on_approve:');
      lines.push(`      transition: ${yamlScalar(data.onApprove)}`);
    }
    if (data.onRework?.transition
      && (nodeKind === 'human_approval' || nodeKind === 'human_input')) {
      lines.push('    on_rework:');
      lines.push(`      transition: ${yamlScalar(data.onRework.transition)}`);
    }
    if (data.onRework?.transition && nodeKind === 'external_gate') {
      lines.push('    on_rework:');
      lines.push(`      transition: ${yamlScalar(data.onRework.transition)}`);
      lines.push(`      max_loop_count: ${data.onRework.maxLoopCount ?? 1}`);
      lines.push(`      keep_changes: ${data.onRework.keepChanges ?? true}`);
      lines.push(`      session_policy: ${yamlScalar(data.onRework.sessionPolicy || 'resume_previous_session')}`);
    }
    if (data.onRework?.transition && nodeKind === 'command') {
      lines.push('    on_rework:');
      lines.push(`      transition: ${yamlScalar(data.onRework.transition)}`);
      if ((data.onRework.maxLoopCount ?? 0) > 0) {
        lines.push(`      max_loop_count: ${data.onRework.maxLoopCount}`);
      }
      lines.push(`      keep_changes: ${data.onRework.keepChanges ?? true}`);
      lines.push(`      session_policy: ${yamlScalar(data.onRework.sessionPolicy || 'resume_previous_session')}`);
    }
    if (data.onRework?.transition
      && nodeKind === 'ai'
      && aiRoutingType === 'dynamic') {
      lines.push('    on_rework:');
      lines.push(`      transition: ${yamlScalar(data.onRework.transition)}`);
      if ((data.onRework.maxLoopCount ?? 0) > 0) {
        lines.push(`      max_loop_count: ${data.onRework.maxLoopCount}`);
      }
      lines.push(`      keep_changes: ${data.onRework.keepChanges ?? true}`);
      lines.push(`      session_policy: ${yamlScalar(data.onRework.sessionPolicy || 'resume_previous_session')}`);
    }
    // Кастомные on_*-маршруты: сервер исполняет их не только у ai-dynamic (у command —
    // полноценные переходы, у гейтов — дополнительная конфигурация), поэтому эмитим
    // для всех kind'ов. Хендлер без transition невалиден — не сохраняем; дубликаты
    // имён пропускаем: повторный ключ сделал бы YAML невалидным для ре-импорта.
    const emittedHandlerNames = new Set<string>();
    (data.customHandlers || [])
      .filter((handler) => {
        const name = String(handler?.name || '').trim();
        return name.startsWith('on_') && !AI_DYNAMIC_RESERVED_HANDLERS.has(name);
      })
      .forEach((handler) => {
        const name = String(handler.name).trim();
        const transition = String(handler?.transition || '').trim();
        if (!transition || emittedHandlerNames.has(name)) {
          return;
        }
        emittedHandlerNames.add(name);
        lines.push(`    ${yamlScalar(name)}:`);
        lines.push(`      transition: ${yamlScalar(transition)}`);
        if ((handler.maxLoopCount ?? 0) > 0) {
          lines.push(`      max_loop_count: ${handler.maxLoopCount}`);
        }
        if (handler.sessionPolicy) {
          lines.push(`      session_policy: ${yamlScalar(handler.sessionPolicy)}`);
        }
        if (handler.keepChanges !== null && handler.keepChanges !== undefined) {
          lines.push(`      keep_changes: ${handler.keepChanges}`);
        }
      });
    lines.push(...passthroughRawNodeLines(data, nodeKind));
  });
  return lines.join('\n');
}

export function useFlowYaml(deps: UseFlowYamlDeps): UseFlowYamlResult {
  const {
    rawFlowYaml, setRawFlowYaml,
    nodes, flowMeta, flowVersion, graphDirection,
    isCreateMode, selectedNodeId, setFlowMeta, setNodes, setSelectedNodeId,
  } = deps;
  const { t } = useTranslation();

  const [showYaml, setShowYaml] = useState<boolean>(false);

  const buildFlowYaml = (): string => buildFlowYamlFromGraph(nodes, flowMeta, flowVersion);

  const importFlowYaml = (
    yamlString: string,
    options: ImportFlowYamlOptions = {},
  ): boolean => {
    const {
      silent = false,
      preserveSelectedNodeId = false,
      preservePositionsIfStructureUnchanged = false,
    } = options;
    const failImport = (errorMessage: string): boolean => {
      if (!silent) {
        message.error(errorMessage);
      }
      return false;
    };
    let result: ReturnType<typeof parseFlowYamlWithMeta>;
    try {
      result = parseFlowYamlWithMeta(yamlString, graphDirection);
    } catch (err) {
      if (!(err instanceof YAMLParseError)) {
        return failImport(t('flowEditor.yamlFailedParseNodes'));
      }
      const position = err.linePos?.[0];
      return failImport(position
        ? t('errors.invalidFlowYamlAt', { line: position.line, column: position.col })
        : t('errors.invalidFlowYaml'));
    }
    if (!result) {
      return failImport(t('flowEditor.yamlInvalidMapping'));
    }
    const { meta: parsed, nodes: parsedNodes } = result;
    const parsedNodesArr = Array.isArray((parsed as { nodes?: unknown[] }).nodes)
      ? (parsed as { nodes: unknown[] }).nodes
      : [];
    if (parsedNodesArr.length === 0) {
      // Пустой граф — легальное состояние холста (create-экран): тихий системный
      // импорт снапшота buildFlowYaml() обязан округляться; ручной ввод валидируется.
      if (!silent) return failImport(t('flowEditor.yamlNodesMissing'));
    } else if (parsedNodes.length === 0) {
      return failImport(t('flowEditor.yamlFailedParseNodes'));
    }

    let importedNodes = parsedNodes;
    if (preservePositionsIfStructureUnchanged) {
      const startFailureUnchanged = (String((parsed as { start_node_id?: string }).start_node_id ?? ''))
        === (flowMeta.startNodeId ?? '')
        && (String((parsed as { failure_node_id?: string }).failure_node_id ?? ''))
          === (flowMeta.failureNodeId ?? '');
      if (
        startFailureUnchanged
        && computeGraphStructureSignature(parsedNodes) === computeGraphStructureSignature(nodes)
      ) {
        // Only node text fields (title/description/instruction/...) changed — keep the
        // current, possibly hand-arranged positions instead of the fresh layout
        // parseFlowYamlWithMeta always computes, while still applying the text edits.
        const positionById = new Map(nodes.map((node) => [node.id, node.position]));
        importedNodes = parsedNodes.map((node) => (
          positionById.has(node.id)
            ? { ...node, position: positionById.get(node.id) as { x: number; y: number } }
            : node
        ));
      }
    }

    setFlowMeta((prev) => ({
      ...prev,
      envFields: (parsed as { env_fields?: FlowMetadata['envFields'] }).env_fields,
      groups: (parsed as { groups?: FlowMetadata['groups'] }).groups,
      flowId: isCreateMode ? (String((parsed as { id?: string }).id ?? prev.flowId)) : prev.flowId,
      title: String((parsed as { title?: string }).title ?? prev.title),
      description: String((parsed as { description?: string }).description ?? prev.description),
      startNodeId: String((parsed as { start_node_id?: string }).start_node_id ?? prev.startNodeId),
      failureNodeId: String((parsed as { failure_node_id?: string }).failure_node_id ?? prev.failureNodeId),
      codingAgent: String((parsed as { coding_agent?: string }).coding_agent ?? prev.codingAgent),
      platformCode: String((parsed as { platform_code?: string }).platform_code ?? prev.platformCode),
      scope: String((parsed as { scope?: string }).scope ?? prev.scope),
      flowKind: String((parsed as { flow_kind?: string }).flow_kind ?? prev.flowKind),
      riskLevel: String((parsed as { risk_level?: string }).risk_level ?? prev.riskLevel),
      failOnMissingDeclaredOutput: Boolean((parsed as { fail_on_missing_declared_output?: boolean }).fail_on_missing_declared_output ?? prev.failOnMissingDeclaredOutput),
      failOnMissingExpectedMutation: Boolean((parsed as { fail_on_missing_expected_mutation?: boolean }).fail_on_missing_expected_mutation ?? prev.failOnMissingExpectedMutation),
      multirepository: Boolean((parsed as { multirepository?: boolean }).multirepository ?? prev.multirepository),
      responseSchema: (parsed as { response_schema?: unknown }).response_schema
        ? JSON.stringify((parsed as { response_schema?: unknown }).response_schema, null, 2)
        : prev.responseSchema,
    }));
    setNodes(() => importedNodes);
    if (preserveSelectedNodeId && selectedNodeId && importedNodes.some((node) => node.id === selectedNodeId)) {
      // оставить как есть
    } else {
      setSelectedNodeId(importedNodes[0]?.id ?? null);
    }
    setRawFlowYaml(yamlString);

    if (!silent) {
      message.success(t('flowEditor.importedNodes', { count: importedNodes.length }));
    }
    return true;
  };

  return {
    rawFlowYaml,
    setRawFlowYaml,
    showYaml,
    setShowYaml,
    buildFlowYaml,
    importFlowYaml,
  };
}
