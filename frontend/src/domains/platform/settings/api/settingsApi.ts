/**
 * settingsApi — все apiRequest-вызовы для platform/settings.
 * В UI/hooks — НИКАКИХ apiRequest напрямую.
 *
 * Idempotency: createApiKey — через idempotencyHeader() (POST /settings/api-keys).
 */

import { apiRequest, withIdempotencyKey, fetchProjectsLookup, fetchRuntimeSettingsLookup } from '@shared/index';
import type {
  RuntimeSettingsData,
  ApiKey,
  ApiKeyCreateResponse,
  CatalogRepairResult,
  WebhookSettings,
  OutboundWebhook,
  InboundWebhook,
  ScmProviderConfig,
  ProviderFormValues,
  OutboundHookFormValues,
  InboundHookFormValues,
  SettingsFormValues,
  AcpStatus,
  CodingAgentModel,
  McpServer,
  McpServerPayload,
  McpServerPreview,
  McpServerPreviewPayload,
  ServerStateSettings,
  WorkspaceCleanupStatus,
  WorkspaceCleanupRunResult,
  ServerStateMetrics,
} from '../model';

/** GET /settings/runtime. Делегирует к @shared/api/lookups. */
export function getRuntimeSettings(): Promise<RuntimeSettingsData> {
  return fetchRuntimeSettingsLookup<RuntimeSettingsData>();
}

/** GET /settings/scm-providers (configured providers list). */
export async function listScmProviderConfigs(): Promise<ScmProviderConfig[]> {
  const data = await apiRequest<ScmProviderConfig[]>('/settings/scm-providers').catch(() => [] as ScmProviderConfig[]);
  return Array.isArray(data) ? data : [];
}

/** GET /runtime/acp/processes. */
export function getAcpStatus(): Promise<AcpStatus | null> {
  return apiRequest<AcpStatus>('/runtime/acp/processes').catch(() => null);
}

/** GET /settings/runtime/agent-command?coding_agent=... */
export function getAgentLaunchCommand(codingAgent: string): Promise<RuntimeSettingsData> {
  return apiRequest<RuntimeSettingsData>(
    `/settings/runtime/agent-command?coding_agent=${encodeURIComponent(codingAgent)}`,
  );
}

/** GET /settings/coding-agent/models?coding_agent=... */
export async function getCodingAgentModels(codingAgent: string): Promise<CodingAgentModel[]> {
  const data = await apiRequest<{ models?: CodingAgentModel[] }>(
    `/settings/coding-agent/models?coding_agent=${encodeURIComponent(codingAgent)}`,
  );
  return Array.isArray(data?.models) ? data.models : [];
}

/** PUT /settings/runtime. */
export function updateRuntimeSettings(payload: Partial<SettingsFormValues>): Promise<RuntimeSettingsData> {
  return apiRequest<RuntimeSettingsData>('/settings/runtime', {
    method: 'PUT',
    body: JSON.stringify({
      workspace_root: payload.workspace_root,
      coding_agent: payload.coding_agent,
      // '' — явная очистка дефолта (allowClear даёт undefined, null на бэкенде = «не менять»)
      default_coding_model: payload.default_coding_model ?? '',
      ai_timeout_seconds: payload.ai_timeout_seconds,
      acp_idle_timeout_seconds: payload.acp_idle_timeout_seconds,
      acp_max_live_processes: payload.acp_max_live_processes,
      assistant_max_sessions: payload.assistant_max_sessions,
      assistant_chars_per_token: payload.assistant_chars_per_token,
      assistant_staleness_margin_tokens: payload.assistant_staleness_margin_tokens,
      allow_parallel_runs: payload.allow_parallel_runs ?? false,
      prompt_language: payload.prompt_language,
      agent_launch_command: payload.agent_launch_command,
      agent_settings_json: payload.agent_settings_json,
      agent_settings_json_enabled: payload.agent_settings_json_enabled ?? null,
      agent_login_shell_enabled: payload.agent_login_shell_enabled ?? true,
    }),
  });
}

/** PUT /settings/catalog. */
export function updateCatalogSettings(payload: Partial<SettingsFormValues>): Promise<unknown> {
  return apiRequest('/settings/catalog', {
    method: 'PUT',
    body: JSON.stringify({
      catalog_repo_url: payload.catalog_repo_url,
      catalog_default_branch: payload.catalog_default_branch,
      catalog_verify_checksum: payload.catalog_verify_checksum ?? true,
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

/** GET /webhooks/settings. */
export function getWebhookSettings(): Promise<WebhookSettings> {
  return apiRequest<WebhookSettings>('/webhooks/settings');
}

/** PUT /webhooks/settings. */
export function updateWebhookSettings(payload: WebhookSettings): Promise<WebhookSettings> {
  return apiRequest<WebhookSettings>('/webhooks/settings', {
    method: 'PUT',
    body: JSON.stringify(payload),
  });
}

/** GET /webhooks/outbound. */
export async function listOutboundWebhooks(): Promise<OutboundWebhook[]> {
  const data = await apiRequest<OutboundWebhook[]>('/webhooks/outbound');
  return Array.isArray(data) ? data : [];
}

/** GET /webhooks/inbound. */
export async function listInboundWebhooks(): Promise<InboundWebhook[]> {
  const data = await apiRequest<InboundWebhook[]>('/webhooks/inbound');
  return Array.isArray(data) ? data : [];
}

/** POST/PUT /webhooks/outbound/:id?. */
export function saveOutboundWebhook(
  payload: OutboundHookFormValues,
  existingId: string | null,
): Promise<OutboundWebhook> {
  const body = {
    ...payload,
    header_name: payload.header_name?.trim() || undefined,
  };
  return apiRequest<OutboundWebhook>(
    existingId ? `/webhooks/outbound/${existingId}` : '/webhooks/outbound',
    {
      method: existingId ? 'PUT' : 'POST',
      body: JSON.stringify(body),
    },
  );
}

/** POST/PUT /webhooks/inbound/:id?. */
export function saveInboundWebhook(
  payload: InboundHookFormValues,
  existingId: string | null,
): Promise<InboundWebhook> {
  return apiRequest<InboundWebhook>(
    existingId ? `/webhooks/inbound/${existingId}` : '/webhooks/inbound',
    {
      method: existingId ? 'PUT' : 'POST',
      body: JSON.stringify(payload),
    },
  );
}

/** DELETE /webhooks/outbound/:id. */
export function deleteOutboundWebhook(id: string): Promise<void> {
  return apiRequest<void>(`/webhooks/outbound/${id}`, { method: 'DELETE' });
}

/** DELETE /webhooks/inbound/:id. */
export function deleteInboundWebhook(id: string): Promise<void> {
  return apiRequest<void>(`/webhooks/inbound/${id}`, { method: 'DELETE' });
}

// === MCP Servers ===

/** GET /settings/mcp-servers. */
export async function listMcpServers(): Promise<McpServer[]> {
  const data = await apiRequest<McpServer[]>('/settings/mcp-servers');
  return Array.isArray(data) ? data : [];
}

/** POST /settings/mcp-servers. */
export function createMcpServer(payload: McpServerPayload): Promise<McpServer> {
  return apiRequest<McpServer>('/settings/mcp-servers', {
    method: 'POST',
    body: JSON.stringify(payload),
  });
}

/** POST /settings/mcp-servers/render-preview. */
export function renderMcpServerPreview(payload: McpServerPreviewPayload): Promise<McpServerPreview> {
  return apiRequest<McpServerPreview>('/settings/mcp-servers/render-preview', {
    method: 'POST',
    body: JSON.stringify(payload),
  });
}

/** PUT /settings/mcp-servers/:id. */
export function updateMcpServer(id: string, payload: McpServerPayload): Promise<McpServer> {
  return apiRequest<McpServer>(`/settings/mcp-servers/${id}`, {
    method: 'PUT',
    body: JSON.stringify(payload),
  });
}

/** PATCH /settings/mcp-servers/:id/enabled. */
export function setMcpServerEnabled(
  id: string,
  enabled: boolean,
  resourceVersion: number,
): Promise<McpServer> {
  return apiRequest<McpServer>(`/settings/mcp-servers/${id}/enabled`, {
    method: 'PATCH',
    body: JSON.stringify({ enabled, resource_version: resourceVersion }),
  });
}

/** DELETE /settings/mcp-servers/:id?resource_version=N. */
export function deleteMcpServer(id: string, resourceVersion: number): Promise<void> {
  return apiRequest<void>(`/settings/mcp-servers/${id}?resource_version=${resourceVersion}`, {
    method: 'DELETE',
  });
}

// === Workspace cleanup ===

/** GET /runtime/workspace-cleanup. */
export function getWorkspaceCleanupStatus(): Promise<WorkspaceCleanupStatus> {
  return apiRequest<WorkspaceCleanupStatus>('/runtime/workspace-cleanup');
}

/** POST /runtime/workspace-cleanup/run. */
export function runWorkspaceCleanup(): Promise<WorkspaceCleanupRunResult> {
  return apiRequest<WorkspaceCleanupRunResult>('/runtime/workspace-cleanup/run', {
    method: 'POST',
  });
}

/** PUT /settings/runtime — только 6 полей секции «Состояние сервера» (cleanup + метрики), остальные не меняются. */
export function updateServerStateSettings(
  payload: ServerStateSettings,
): Promise<RuntimeSettingsData> {
  return apiRequest<RuntimeSettingsData>('/settings/runtime', {
    method: 'PUT',
    body: JSON.stringify({
      disk_min_free_gb: payload.disk_min_free_gb,
      workspace_retention_days_terminal: payload.workspace_retention_days_terminal,
      workspace_retention_days_active: payload.workspace_retention_days_active,
      workspace_cleanup_cron: payload.workspace_cleanup_cron,
      server_metric_interval_seconds: payload.server_metric_interval_seconds,
      server_metric_retention_days: payload.server_metric_retention_days,
    }),
  });
}

// === Server state ===

/** GET /runtime/server-state/metrics?from=&to= (ISO8601, from<to, спан ≤7 дней). */
export function getServerStateMetrics(from: string, to: string, signal?: AbortSignal): Promise<ServerStateMetrics> {
  const query = `from=${encodeURIComponent(from)}&to=${encodeURIComponent(to)}`;
  return apiRequest<ServerStateMetrics>(`/runtime/server-state/metrics?${query}`, { signal });
}
