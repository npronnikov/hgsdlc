/**
 * API-слой editor'а flow: loadFlow, query* (skills/subagents/MCP/versions), saveFlow
 * (POST-мутация с idempotency), fetchVersions, deleteDraft.
 * В UI/hooks — НЕТ apiRequest (только отсюда).
 *
 * Порт сетевых вызовов из useFlowEditor.js (loadFlow/loadSkillsCatalog/
 * loadSubagentsCatalog/loadMcpServersCatalog/loadFlowVersions/handleVersionSelect/saveFlow/
 * deleteCurrentDraft) с централизацией idempotency-заголовка через shared.
 */

import { parse as parseYaml } from 'yaml';

import { apiRequest, withIdempotencyKey } from '@shared/index';

import type { CatalogItem, FlowMetadata } from '../../lib/types';

/** Ответ GET /flows/:id или /flows/:id/versions/:version. */
export interface FlowApiResponse {
  flow_id?: string;
  flow_yaml?: string;
  title?: string;
  description?: string;
  status?: string;
  start_node_id?: string;
  failure_node_id?: string;
  coding_agent?: string;
  canonical_name?: string;
  team_code?: string;
  platform_code?: string;
  tags?: string[];
  flow_kind?: string;
  risk_level?: string;
  scope?: string;
  forked_from?: string;
  lifecycle_status?: string;
  publication_status?: string;
  version?: string;
  resource_version?: number;
  fail_on_missing_declared_output?: boolean;
  fail_on_missing_expected_mutation?: boolean;
  multirepository?: boolean;
  response_schema?: unknown;
  source_ref?: string;
  source_path?: string;
}

/** Ответ GET /flows/:id/versions — массив версий. */
export interface FlowVersionApiEntry {
  version: string;
  status: string;
  title?: string;
  scope?: string;
  flow_id?: string;
  resource_version?: number;
  canonical_name?: string;
  saved_at?: string;
  created_at?: string;
  publication_status?: string;
}

/** Тело POST /flows/:id/save. */
export interface SaveFlowBody {
  flow_id: string;
  coding_agent?: string;
  team_code?: string;
  platform_code?: string;
  tags?: string[];
  flow_kind?: string;
  risk_level?: string;
  scope?: string;
  lifecycle_status?: string;
  forked_from?: string;
  source_ref?: string;
  source_path?: string;
  flow_yaml: string;
  publish: boolean;
  release?: boolean;
  base_version?: string;
  resource_version?: number;
}

/** Загрузить flow по id (GET /flows/:id). */
export async function loadFlow(flowId: string): Promise<FlowApiResponse> {
  return apiRequest<FlowApiResponse>(`/flows/${flowId}`);
}

/** Загрузить конкретную версию flow (GET /flows/:id/versions/:version). */
export async function fetchFlowVersion(
  flowId: string,
  version: string,
): Promise<FlowApiResponse> {
  return apiRequest<FlowApiResponse>(`/flows/${flowId}/versions/${version}`);
}

/** Загрузить список версий (GET /flows/:id/versions). */
export async function fetchVersions(
  flowId: string,
): Promise<FlowVersionApiEntry[]> {
  return apiRequest<FlowVersionApiEntry[]>(`/flows/${flowId}/versions`);
}

/** Query-список skills (GET /skills). */
/** includeDrafts: редактор с catalog_edit может выбирать неопубликованные версии. */
export async function querySkills(includeDrafts = false): Promise<CatalogItem[]> {
  const data = await apiRequest<Array<Record<string, unknown>>>(`/skills${includeDrafts ? '?include_drafts=true' : ''}`);
  return data.map((skill) => ({
    key: String(skill.skill_id ?? ''),
    name: String(skill.name ?? skill.skill_id ?? ''),
    description: String(skill.description ?? ''),
    skillId: String(skill.skill_id ?? ''),
    scope: String(skill.scope ?? 'organization'),
    codingAgent: skill.coding_agent as string | undefined,
    status: String(skill.status ?? ''),
    lifecycleStatus: skill.lifecycle_status as string | undefined,
    version: String(skill.version ?? ''),
    canonical: String(skill.canonical_name ?? ''),
  }));
}

/** Query-список subagents (GET /subagents). */
export async function querySubagents(includeDrafts = false): Promise<CatalogItem[]> {
  const data = await apiRequest<Array<Record<string, unknown>>>(`/subagents${includeDrafts ? '?include_drafts=true' : ''}`);
  return data.map((subagent) => ({
    key: String(subagent.subagent_id ?? ''),
    name: String(subagent.name ?? subagent.subagent_id ?? ''),
    description: String(subagent.description ?? ''),
    subagentId: String(subagent.subagent_id ?? ''),
    scope: String(subagent.scope ?? 'organization'),
    codingAgent: subagent.coding_agent as string | undefined,
    status: String(subagent.status ?? ''),
    lifecycleStatus: subagent.lifecycle_status as string | undefined,
    version: String(subagent.version ?? ''),
    canonical: String(subagent.canonical_name ?? ''),
  }));
}

/** Query-список MCP servers (GET /settings/mcp-servers). */
export async function queryMcpServers(): Promise<CatalogItem[]> {
  const data = await apiRequest<Array<Record<string, unknown>>>('/settings/mcp-servers');
  return data.map((server) => {
    const canonical = String(server.canonical_name ?? '');
    const transport = String(server.transport ?? '');
    const enabled = server.enabled !== false;
    return {
      key: String(server.id ?? canonical),
      name: canonical,
      description: String(server.description ?? ''),
      scope: 'organization',
      status: enabled ? 'enabled' : 'disabled',
      version: '',
      canonical,
      enabled,
      transport,
    };
  });
}

/**
 * Каноническая сборка тела POST /flows/:id/save из FlowApiResponse + переопределений.
 * Сайты-потребители: flow-debug (applyVersionToDraft/publishDraft) и useDraftYaml.save.
 * useFlowPublication строит тело из FlowMetadata (camelCase) — намеренно мимо этого хелпера.
 */
export function buildDraftSaveBody(
  base: FlowApiResponse,
  overrides: Partial<SaveFlowBody> & Pick<SaveFlowBody, 'flow_yaml' | 'publish'>,
): SaveFlowBody {
  return {
    flow_id: base.flow_id || '',
    coding_agent: base.coding_agent,
    team_code: base.team_code,
    platform_code: base.platform_code,
    tags: base.tags ?? [],
    flow_kind: base.flow_kind,
    risk_level: base.risk_level,
    scope: base.scope,
    lifecycle_status: base.lifecycle_status,
    forked_from: base.forked_from,
    source_ref: base.source_ref,
    source_path: base.source_path,
    resource_version: base.resource_version,
    // без base_version бэкенд ключит драфт на maxPublishedMajor → 409 по resource_version
    base_version: base.version,
    ...overrides,
  };
}

/** Применить draft flow как сохранение (POST /flows/:id/save с publish=false). */
export async function saveFlow(
  flowId: string,
  body: SaveFlowBody,
): Promise<FlowApiResponse> {
  return apiRequest<FlowApiResponse>(`/flows/${flowId}/save`, {
    method: 'POST',
    headers: withIdempotencyKey(),
    body: JSON.stringify(body),
  });
}

/** Удалить draft-версию (DELETE /flows/:id/versions/:version/draft). */
export async function deleteDraft(
  flowId: string,
  version: string,
): Promise<void> {
  await apiRequest<void>(`/flows/${flowId}/versions/${version}/draft`, {
    method: 'DELETE',
  });
}

/** Конвертировать API-ответ во FlowMetadata-патч. */
export function flowResponseToMetaPatch(
  data: FlowApiResponse,
  prev: FlowMetadata,
): FlowMetadata {
  const has = (key: keyof FlowApiResponse): boolean => Object.prototype.hasOwnProperty.call(data, key);
  const text = (key: keyof FlowApiResponse, previous: string): string => (
    has(key) ? String(data[key] ?? '') : previous
  );
  const publicationStatus = has('publication_status')
    ? String(data.publication_status ?? '')
    : (has('status') && data.status === 'published' ? 'published' : prev.publicationStatus);
  let groups = prev.groups;
  let envFields = prev.envFields;
  if (has('flow_yaml')) {
    try {
      const parsed = parseYaml(data.flow_yaml ?? '') as {
        groups?: FlowMetadata['groups']; env_fields?: FlowMetadata['envFields'];
      } | null;
      groups = parsed?.groups;
      envFields = parsed?.env_fields;
    } catch {
      groups = undefined;
      envFields = undefined;
    }
  }
  return {
    ...prev,
    envFields,
    groups,
    flowId: text('flow_id', prev.flowId),
    title: text('title', prev.title),
    description: text('description', prev.description),
    status: text('status', prev.status ?? ''),
    startNodeId: text('start_node_id', prev.startNodeId),
    failureNodeId: text('failure_node_id', prev.failureNodeId),
    codingAgent: text('coding_agent', prev.codingAgent),
    canonicalName: text('canonical_name', prev.canonicalName ?? ''),
    teamCode: text('team_code', prev.teamCode),
    platformCode: text('platform_code', prev.platformCode),
    tags: has('tags') ? (Array.isArray(data.tags) ? data.tags : []) : prev.tags,
    flowKind: text('flow_kind', prev.flowKind),
    riskLevel: text('risk_level', prev.riskLevel),
    scope: text('scope', prev.scope),
    forkedFrom: text('forked_from', prev.forkedFrom),
    lifecycleStatus: text('lifecycle_status', prev.lifecycleStatus),
    publicationStatus,
    failOnMissingDeclaredOutput: has('fail_on_missing_declared_output')
      ? Boolean(data.fail_on_missing_declared_output)
      : prev.failOnMissingDeclaredOutput,
    failOnMissingExpectedMutation: has('fail_on_missing_expected_mutation')
      ? Boolean(data.fail_on_missing_expected_mutation)
      : prev.failOnMissingExpectedMutation,
    multirepository: has('multirepository') ? Boolean(data.multirepository) : prev.multirepository,
    responseSchema: has('response_schema')
      ? (data.response_schema == null ? '' : JSON.stringify(data.response_schema, null, 2))
      : prev.responseSchema,
  };
}

/** Отзыв заявки на публикацию автором: PENDING_APPROVAL → DRAFT, черновик снова редактируем. */
export async function withdrawFlowPublication(flowId: string, version: string): Promise<void> {
  await apiRequest(`/publications/flows/${flowId}/versions/${version}/withdraw`, { method: 'POST' });
}

export interface FlowValidationResponse {
  valid: boolean;
  errors: string[];
  normalized_assignments: Record<string, { assignee?: string; reviewers?: string[]; allowed_roles?: string[] }>;
}

/** Read-only server validation; content errors are returned with HTTP 200. */
export async function validateFlowYaml(flowYaml: string): Promise<FlowValidationResponse> {
  return apiRequest<FlowValidationResponse>('/flows/validate', {
    method: 'POST',
    body: JSON.stringify({ flow_yaml: flowYaml }),
  });
}
