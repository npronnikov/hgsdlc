/**
 * settingsApi — все apiRequest-вызовы для platform/settings.
 * В UI/hooks — НИКАКИХ apiRequest напрямую.
 *
 * Idempotency: createApiKey — через idempotencyHeader() (POST /settings/api-keys).
 */

import type { ActivityCategorySettings } from '@domains/activity';
import { apiRequest, withIdempotencyKey, fetchProjectsLookup, fetchRuntimeSettingsLookup } from '@shared/index';
import type {
  RuntimeSettingsData,
  ApiKey,
  ApiKeyCreateResponse,
  CatalogRepairResult,
  ScmProviderConfig,
  ProviderFormValues,
  SettingsFormValues,
  AcpStatus,
  CodingAgentModel,
  McpServer,
  McpServerPayload,
  McpServerPreview,
  McpServerPreviewPayload,
  McpDiagnosticPayload,
  McpDiagnosticResult,
  ServerStateSettings,
  WorkspaceCleanupStatus,
  WorkspaceCleanupQueueStatus,
  WorkspaceCleanupLogEntry,
  RunPurgeResult,
  ServerStateMetrics,
  ServerStateWorkers,
  WorkerRecoveryConfirmation,
} from '../model';
import type { SchedulerDeliveryAttempt, SchedulerExecution, SchedulerHistoryFilter, SchedulerHistoryPage, SystemJobSchedules } from '../model/systemJobs';

/** GET /settings/runtime. Делегирует к @shared/api/lookups. */
export function getRuntimeSettings(): Promise<RuntimeSettingsData> {
  return fetchRuntimeSettingsLookup<RuntimeSettingsData>();
}

export function getSystemJobSchedules(workerId?: string, signal?: AbortSignal): Promise<SystemJobSchedules> {
  return apiRequest(workerPath('/settings/jobs', workerId), { signal });
}

export function getSchedulerHistory(filter: SchedulerHistoryFilter, signal?: AbortSignal): Promise<SchedulerHistoryPage<SchedulerExecution>> {
  const query = new URLSearchParams({ offset: String(filter.offset), limit: String(filter.limit) });
  if (filter.jobName) query.set('job_name', filter.jobName);
  if (filter.workerId) query.set('worker_id', filter.workerId);
  if (filter.state) query.set('state', filter.state);
  return apiRequest(`/settings/jobs/history?${query}`, { signal });
}

export function getSchedulerDeliveries(invocationId: string, offset: number, limit: number, signal?: AbortSignal): Promise<SchedulerHistoryPage<SchedulerDeliveryAttempt>> {
  const query = new URLSearchParams({ offset: String(offset), limit: String(limit) });
  return apiRequest(`/settings/jobs/history/${encodeURIComponent(invocationId)}/deliveries?${query}`, { signal });
}

/** GET /settings/scm-providers (configured providers list). */
export async function listScmProviderConfigs(): Promise<ScmProviderConfig[]> {
  return getScmProviderConfigs().catch(() => []);
}

export async function getScmProviderConfigs(signal?: AbortSignal): Promise<ScmProviderConfig[]> {
  const data = await apiRequest<ScmProviderConfig[]>('/settings/scm-providers', { signal });
  return Array.isArray(data) ? data : [];
}

export interface FirstRunStatus {
  scm_configured: boolean;
  agent_configured: boolean;
  catalog_empty: boolean;
  compatible_flow: boolean;
}

export function getFirstRunStatus(signal?: AbortSignal): Promise<FirstRunStatus> {
  return apiRequest('/settings/first-run', { signal });
}

export function saveFirstRunModel(checkId: string, modelId: string): Promise<FirstRunStatus> {
  return apiRequest('/settings/first-run/model', {
    method: 'PUT',
    body: JSON.stringify({ check_id: checkId, model_id: modelId }),
  });
}

/** GET /runtime/acp/processes. */
export function getAcpStatus(workerId?: string, signal?: AbortSignal): Promise<AcpStatus | null> {
  return apiRequest<AcpStatus>(workerPath('/runtime/acp/processes', workerId), { signal }).catch(() => null);
}

/** GET /settings/runtime/agent-command?coding_agent=... */
export function getAgentLaunchCommand(codingAgent: string): Promise<RuntimeSettingsData> {
  return apiRequest<RuntimeSettingsData>(
    `/settings/runtime/agent-command?coding_agent=${encodeURIComponent(codingAgent)}`,
  );
}

/** GET /settings/coding-agent/models?coding_agent=... */
export async function getCodingAgentModels(codingAgent: string, signal?: AbortSignal): Promise<CodingAgentModel[]> {
  const data = await apiRequest<{ models?: CodingAgentModel[] }>(
    `/settings/coding-agent/models?coding_agent=${encodeURIComponent(codingAgent)}`,
    { signal },
  );
  return Array.isArray(data?.models) ? data.models : [];
}

export interface CodingAgentCheckStatus {
  check_id: string;
  state: 'WAITING_FOR_WORKER' | 'WAITING_FOR_SETTINGS' | 'QUEUED' | 'RUNNING'
    | 'SUCCEEDED' | 'FAILED' | 'SUPERSEDED';
  worker_id?: string | null;
  model_count: number;
  error_code?: string | null;
}

export function startCodingAgentCheck(signal: AbortSignal): Promise<CodingAgentCheckStatus> {
  return apiRequest('/settings/coding-agent/check', { method: 'POST', signal });
}

export function getCodingAgentCheck(checkId: string, signal: AbortSignal): Promise<CodingAgentCheckStatus> {
  return apiRequest(`/settings/coding-agent/check/${encodeURIComponent(checkId)}`, { signal });
}

/** PUT /settings/runtime. */
export function updateRuntimeSettings(payload: Partial<SettingsFormValues>): Promise<RuntimeSettingsData> {
  return writeRuntimeSettings({
    coding_agent: payload.coding_agent,
    // '' — явная очистка дефолта (allowClear даёт undefined, null на бэкенде = «не менять»)
    default_coding_model: payload.default_coding_model ?? '',
    ai_timeout_seconds: payload.ai_timeout_seconds,
    acp_max_live_processes: payload.acp_max_live_processes,
    assistant_max_sessions: payload.assistant_max_sessions,
    benchmark_max_sessions: payload.benchmark_max_sessions,
    assistant_chars_per_token: payload.assistant_chars_per_token,
    assistant_staleness_margin_tokens: payload.assistant_staleness_margin_tokens,
    allow_parallel_runs: payload.allow_parallel_runs ?? false,
    run_events_enabled: payload.run_events_enabled,
    prompt_language: payload.prompt_language,
    agent_launch_command: payload.agent_launch_command,
    agent_settings_json: payload.agent_settings_json,
    agent_settings_json_enabled: payload.agent_settings_json_enabled ?? null,
    agent_login_shell_enabled: payload.agent_login_shell_enabled ?? true,
  });
}

export function updateAgentRuntimeSettings(payload: Pick<Partial<SettingsFormValues>,
  'coding_agent' | 'default_coding_model' | 'agent_launch_command' | 'agent_settings_json'>): Promise<RuntimeSettingsData> {
  return writeRuntimeSettings(payload);
}

function writeRuntimeSettings(payload: Omit<Partial<SettingsFormValues>, 'agent_settings_json_enabled'> & {
  agent_settings_json_enabled?: boolean | null;
}): Promise<RuntimeSettingsData> {
  return apiRequest('/settings/runtime', { method: 'PUT', body: JSON.stringify(payload) });
}

/** PUT /settings/catalog. */
export function updateCatalogSettings(payload: Partial<SettingsFormValues>): Promise<unknown> {
  return apiRequest('/settings/catalog', {
    method: 'PUT',
    body: JSON.stringify({
      catalog_repo_url: payload.catalog_repo_url,
      catalog_default_branch: payload.catalog_default_branch,
      catalog_verify_checksum: payload.catalog_verify_checksum,
      catalog_scm_provider_id: payload.catalog_scm_provider_id || null,
      local_git_username: payload.local_git_username,
      local_git_email: payload.local_git_email,
    }),
  });
}

/** PUT /settings/catalog/repair. */
export function repairCatalog(mode: string): Promise<CatalogRepairResult> {
  return apiRequest<CatalogRepairResult>('/settings/catalog/repair', {
    method: 'PUT',
    body: JSON.stringify({ mode }),
  });
}

/** POST /settings/scm-providers. */
export function createScmProvider(payload: ProviderFormValues): Promise<ScmProviderConfig> {
  return apiRequest<ScmProviderConfig>('/settings/scm-providers', {
    method: 'POST',
    body: JSON.stringify({
      name: payload.name?.trim(),
      scm_provider: payload.scm_provider,
      api_base_url: payload.api_base_url?.trim() || '',
      username: payload.username?.trim() || '',
      api_token: payload.api_token ?? null,
    }),
  });
}

/** PATCH /settings/scm-providers/:id. */
export function updateScmProvider(
  id: string,
  payload: ProviderFormValues,
  keepExisting: boolean,
): Promise<ScmProviderConfig> {
  return apiRequest<ScmProviderConfig>(`/settings/scm-providers/${id}`, {
    method: 'PATCH',
    body: JSON.stringify({
      name: payload.name?.trim(),
      scm_provider: payload.scm_provider,
      api_base_url: payload.api_base_url?.trim() || '',
      username: payload.username?.trim() || '',
      api_token: keepExisting ? null : (payload.api_token ?? null),
    }),
  });
}

/** DELETE /settings/scm-providers/:id. */
export function deleteScmProvider(id: string): Promise<void> {
  return apiRequest<void>(`/settings/scm-providers/${id}`, { method: 'DELETE' });
}

/** GET /projects. Делегирует к @shared/api/lookups; array-guard сохранён. */
export async function listProjectsForProviderUsage(): Promise<{ id: string; name?: string; scm_provider_id?: string }[]> {
  const data = await fetchProjectsLookup<{ id: string; name?: string; scm_provider_id?: string }>();
  return Array.isArray(data) ? data : [];
}

/** GET /projects (filtered active only — для generate-key flow).
 *  Делегирует к @shared/api/lookups; client-side filter status==='active' сохранён. */
export async function listActiveProjects(): Promise<{ id: string; name?: string; status?: string }[]> {
  const data = await fetchProjectsLookup<{ id: string; name?: string; status?: string }>();
  return Array.isArray(data) ? data.filter((p) => p.status === 'active') : [];
}

/** GET /settings/api-keys. */
export async function listApiKeys(): Promise<ApiKey[]> {
  const data = await apiRequest<ApiKey[]>('/settings/api-keys');
  return Array.isArray(data) ? data : [];
}

/** POST /settings/api-keys (idempotency). */
export function createApiKey(payload: {
  name: string;
  expires_at: string;
  allowed_project_ids: string[];
}): Promise<ApiKeyCreateResponse> {
  return apiRequest<ApiKeyCreateResponse>('/settings/api-keys', {
    method: 'POST',
    headers: withIdempotencyKey(),
    body: JSON.stringify(payload),
  });
}

/** POST /settings/api-keys/:id/revoke. */
export function revokeApiKey(id: string): Promise<void> {
  return apiRequest<void>(`/settings/api-keys/${id}/revoke`, { method: 'POST' });
}

/** PUT /settings/api-keys/:id/projects — замена списка привязанных проектов целиком. */
export function updateApiKeyProjects(
  id: string,
  allowedProjectIds: string[],
): Promise<ApiKey> {
  return apiRequest<ApiKey>(`/settings/api-keys/${id}/projects`, {
    method: 'PUT',
    body: JSON.stringify({ allowed_project_ids: allowedProjectIds }),
  });
}

// === MCP Servers ===

/** GET /settings/mcp-servers. */
function mcpPath(projectId?: string): string {
  return projectId ? `/projects/${projectId}/mcp-servers` : '/settings/mcp-servers';
}

export async function listMcpServers(projectId?: string): Promise<McpServer[]> {
  const data = await apiRequest<McpServer[]>(mcpPath(projectId));
  return Array.isArray(data) ? data : [];
}

/** POST /settings/mcp-servers. */
export function createMcpServer(payload: McpServerPayload, projectId?: string): Promise<McpServer> {
  return apiRequest<McpServer>(mcpPath(projectId), {
    method: 'POST',
    body: JSON.stringify(payload),
  });
}

/** POST /settings/mcp-servers/render-preview. */
export function renderMcpServerPreview(payload: McpServerPreviewPayload, projectId?: string): Promise<McpServerPreview> {
  return apiRequest<McpServerPreview>(`${mcpPath(projectId)}/render-preview`, {
    method: 'POST',
    body: JSON.stringify(payload),
  });
}

export function diagnoseMcpServer(payload: McpDiagnosticPayload, projectId?: string, signal?: AbortSignal): Promise<McpDiagnosticResult> {
  return apiRequest<McpDiagnosticResult>(`${mcpPath(projectId)}/diagnose`, {
    method: 'POST',
    body: JSON.stringify(payload),
    signal,
  });
}

/** PUT /settings/mcp-servers/:id. */
export function updateMcpServer(id: string, payload: McpServerPayload, projectId?: string): Promise<McpServer> {
  return apiRequest<McpServer>(`${mcpPath(projectId)}/${id}`, {
    method: 'PUT',
    body: JSON.stringify(payload),
  });
}

/** PATCH /settings/mcp-servers/:id/enabled. */
export function setMcpServerEnabled(
  id: string,
  enabled: boolean,
  resourceVersion: number,
  projectId?: string,
): Promise<McpServer> {
  return apiRequest<McpServer>(`${mcpPath(projectId)}/${id}/enabled`, {
    method: 'PATCH',
    body: JSON.stringify({ enabled, resource_version: resourceVersion }),
  });
}

/** DELETE /settings/mcp-servers/:id?resource_version=N. */
export function deleteMcpServer(id: string, resourceVersion: number, projectId?: string): Promise<void> {
  return apiRequest<void>(`${mcpPath(projectId)}/${id}?resource_version=${resourceVersion}`, {
    method: 'DELETE',
  });
}

// === Workspace cleanup ===

/** GET /runtime/workspace-cleanup. */
export function getWorkspaceCleanupStatus(workerId?: string, signal?: AbortSignal): Promise<WorkspaceCleanupStatus> {
  return apiRequest<WorkspaceCleanupStatus>(workerPath('/runtime/workspace-cleanup', workerId), { signal });
}

export function getWorkspaceCleanupLog(workerId?: string, signal?: AbortSignal): Promise<WorkspaceCleanupLogEntry[]> {
  return apiRequest<WorkspaceCleanupLogEntry[]>(workerPath('/runtime/workspace-cleanup/log', workerId), { signal });
}

export function getWorkspaceCleanupQueue(signal?: AbortSignal): Promise<WorkspaceCleanupQueueStatus[]> {
  return apiRequest<WorkspaceCleanupQueueStatus[]>('/runtime/workspace-cleanup/queue', { signal });
}

function workerPath(path: string, workerId?: string): string {
  return workerId == null ? path : `${path}?${new URLSearchParams({ worker_id: workerId })}`;
}

/** POST /runs/purge. */
export function purgeRunsBefore(deleteBefore: string, includeBenchmarkRuns = false, dryRun = false): Promise<RunPurgeResult> {
  return apiRequest<RunPurgeResult>('/runs/purge', {
    method: 'POST',
    body: JSON.stringify({ delete_before: deleteBefore, dry_run: dryRun, include_benchmark_runs: includeBenchmarkRuns }),
  });
}

/** PUT /settings/runtime с политиками обслуживания данных. */
export function updateServerStateSettings(
  payload: ServerStateSettings,
): Promise<RuntimeSettingsData> {
  return apiRequest<RuntimeSettingsData>('/settings/runtime', {
    method: 'PUT',
    body: JSON.stringify({
      workspace_retention_days_terminal: payload.workspace_retention_days_terminal,
      workspace_cleanup_cron: payload.workspace_cleanup_cron,
      server_metric_interval_seconds: payload.server_metric_interval_seconds,
      server_metric_retention_days: payload.server_metric_retention_days,
      scheduler_history_retention_days: payload.scheduler_history_retention_days,
      assistant_chat_retention_days: payload.assistant_chat_retention_days,
    }),
  });
}

// === Server state ===

export function getServerStateWorkers(signal?: AbortSignal): Promise<ServerStateWorkers> {
  return apiRequest<ServerStateWorkers>('/runtime/server-state/workers', { signal });
}

export function shutdownWorker(workerId: string, incarnationId: string): Promise<void> {
  return apiRequest<void>('/runtime/server-state/workers/shutdown', {
    method: 'POST',
    body: { worker_id: workerId, incarnation_id: incarnationId },
  });
}

export function confirmWorkerRecovery(workerId: string, incarnationId: string,
  predecessorId: string, comment: string): Promise<WorkerRecoveryConfirmation> {
  return apiRequest<WorkerRecoveryConfirmation>('/runtime/server-state/workers/recovery/confirm', {
    method: 'POST',
    body: {
      worker_id: workerId,
      incarnation_id: incarnationId,
      predecessor_incarnation_id: predecessorId,
      comment,
    },
  });
}

/** GET /runtime/server-state/metrics?from=&to=&worker_id= (спан ≤7 дней). */
export function getServerStateMetrics(
  from: string,
  to: string,
  signal?: AbortSignal,
  workerId?: string,
): Promise<ServerStateMetrics> {
  const query = new URLSearchParams({ from, to });
  if (workerId != null) query.set('worker_id', workerId);
  return apiRequest<ServerStateMetrics>(`/runtime/server-state/metrics?${query}`, { signal });
}

// ----- Журнал действий пользователей: включение и срок хранения на каждый тип -----

export interface UpdateUserActivityCategoryPatch {
  enabled?: boolean;
  retention_days?: number;
  [key: string]: unknown;
}

export function listUserActivitySettings(): Promise<ActivityCategorySettings[]> {
  return apiRequest<ActivityCategorySettings[]>('/settings/user-activity');
}

export function updateUserActivityCategory(
  category: string,
  patch: UpdateUserActivityCategoryPatch,
): Promise<ActivityCategorySettings> {
  return apiRequest<ActivityCategorySettings>(`/settings/user-activity/${encodeURIComponent(category)}`, {
    method: 'PATCH',
    body: patch,
  });
}
