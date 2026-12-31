/**
 * Типы для домена platform/settings. Соответствие полей runtime-settings/api-keys.
 */

export interface ScmProviderOption {
  value: string;
  label: string;
  default_provider?: boolean;
  default_api_base_url?: string;
}

export interface ScmProviderConfig {
  id: string;
  enabled?: boolean;
  name: string;
  scm_provider: string;
  api_base_url?: string;
  username?: string;
  token_masked?: boolean;
  [key: string]: unknown;
}

export interface AcpStatus extends WorkerMeasurement {
  live_processes: number;
  max_live_processes: number;
  configured_threads?: number;
  /** Live assistant (in-app chat) ACP sessions — same capacity knob as run
   *  processes once rank#1 unifies the runtimes. Optional: older backends omit
   *  it, in which case the tag is hidden. */
  assistant_live_sessions?: number;
  /** Occupied benchmark ACP slots (candidates and judges); older backends omit it. */
  benchmark_live_sessions?: number;
  pool?: {
    occupied: number;
    run_slots: number;
    assistant_slots: number;
    assistant_limit: number;
    benchmark_slots: number;
    benchmark_limit: number;
    model_probe_slots: number;
  };
}

/** GET /settings/coding-agent/models — модель ACP-каталога для дропдауна. */
export interface CodingAgentModel {
  model_id: string;
  name?: string | null;
  description?: string | null;
}

export interface RuntimeSettingsData {
  workspace_root?: string;
  coding_agent?: string;
  default_coding_model?: string | null;
  ai_timeout_seconds?: number;
  acp_max_live_processes?: number;
  assistant_max_sessions?: number;
  benchmark_max_sessions?: number;
  assistant_chars_per_token?: number;
  assistant_staleness_margin_tokens?: number;
  allow_parallel_runs?: boolean;
  run_events_enabled?: boolean;
  prompt_language?: string;
  agent_launch_command?: string;
  agent_login_shell_enabled?: boolean;
  workspace_retention_days_terminal?: number;
  workspace_cleanup_cron?: string;
  server_metric_interval_seconds?: number;
  server_metric_retention_days?: number;
  scheduler_history_retention_days?: number;
  assistant_chat_retention_days?: number;
  catalog_repo_url?: string;
  catalog_default_branch?: string;
  catalog_verify_checksum?: boolean;
  catalog_scm_provider_id?: string;
  git_username?: string;
  scm_provider?: string;
  scm_api_base_url?: string;
  scm_api_token?: string;
  local_git_username?: string;
  local_git_email?: string;
  scm_providers?: ScmProviderOption[];
  [key: string]: unknown;
}

export interface SettingsFormValues {
  coding_agent: string;
  default_coding_model?: string;
  ai_timeout_seconds: number;
  acp_max_live_processes: number;
  assistant_max_sessions: number;
  benchmark_max_sessions: number;
  assistant_chars_per_token: number;
  assistant_staleness_margin_tokens: number;
  allow_parallel_runs: boolean;
  run_events_enabled: boolean;
  prompt_language: string;
  agent_launch_command: string;
  agent_login_shell_enabled: boolean;
  catalog_repo_url: string;
  catalog_default_branch: string;
  catalog_verify_checksum: boolean;
  catalog_scm_provider_id: string;
  git_username: string;
  scm_provider: string;
  scm_api_base_url: string;
  scm_api_token: string;
  local_git_username: string;
  local_git_email: string;
}

export type ApiKeyType = 'SYSTEM' | 'USER';

export type ApiKeyCreateRequest = {
  name: string;
  expires_at: string;
  allowed_project_ids: string[];
} & ({ key_type: 'SYSTEM' } | { key_type: 'USER'; actor_user_id: string });

export interface ApiKeyUser {
  id: string;
  username: string;
  enabled: boolean;
}

export interface ApiKey {
  key_type: ApiKeyType | null;
  actor_user_id: string | null;
  created_by: string;
  id: string;
  name: string;
  key_prefix?: string;
  allowed_project_ids?: string[];
  allowed_projects?: { id: string; name?: string }[];
  expires_at?: string | null;
  last_used_at?: string | null;
  revoked_at?: string | null;
  [key: string]: unknown;
}

export interface ApiKeyCreateResponse {
  api_key?: string;
  key?: { api_key?: string };
  [key: string]: unknown;
}

export interface CatalogRepairResult {
  status?: string;
  mode?: string;
  scanned_skills?: number;
  scanned_subagents?: number;
  scanned_flows?: number;
  inserted?: number;
  updated?: number;
  skipped?: number;
  errors?: { path?: string; message?: string }[];
  message?: string;
  [key: string]: unknown;
}

export interface ProviderFormValues {
  name: string;
  scm_provider: string;
  api_base_url: string;
  username: string;
  api_token: string;
}

export type McpTransport = 'STDIO' | 'HTTP';
export type McpConnectionType = 'LOCAL_COMMAND' | 'REMOTE_ENDPOINT';
export type McpValueKind = 'PLAIN' | 'SECRET';
export type McpAuthType = 'NONE' | 'BEARER';

/** GET /settings/mcp-servers record (ответ бэкенда). */
export interface McpServer {
  id: string;
  canonical_name: string;
  description?: string | null;
  enabled: boolean;
  transport: McpTransport;
  config?: Record<string, unknown> | null;
  required_env?: string[];
  resource_version: number;
  project_id?: string | null;
  scope?: 'GLOBAL' | 'PROJECT';
  shadowed?: boolean;
  [key: string]: unknown;
}

/** Тело POST/PUT /settings/mcp-servers. config — распарсенный JSON-объект. */
export interface McpServerPayload {
  canonical_name: string;
  description: string | null;
  enabled: boolean;
  transport?: McpTransport;
  config: unknown;
  resource_version?: number;
}

export type McpServerPreviewMode = 'DEFAULT' | 'codex' | 'qwen' | 'gigacode' | 'claude';

export interface McpServerPreviewPayload {
  coding_agent: Exclude<McpServerPreviewMode, 'DEFAULT'>;
  canonical_name: string;
  config: unknown;
}

export interface McpServerPreview {
  coding_agent: string;
  format: 'json' | 'toml' | string;
  path: string;
  content: string;
  additional_cli_args: string[];
}

export interface McpDiagnosticPayload {
  canonical_name: string;
  config: unknown;
  server_id?: string;
}

type McpDiagnosticStage =
  | 'CONFIGURATION' | 'UNSUPPORTED' | 'AGENT_STATUS' | 'TIMEOUT' | 'BUSY'
  | 'FORBIDDEN' | 'NOT_FOUND' | 'REQUEST_FAILED';

export type McpDiagnosticResult = { agent?: string } & (
  | { success: true }
  | { success: false; stage: McpDiagnosticStage; error?: string; error_code?: string }
);

export interface McpArgumentFormEntry {
  explicitEmpty?: boolean;
  value?: string;
}

export interface McpNamedValueFormEntry {
  name?: string;
  kind?: McpValueKind;
  value?: string;
  secret_id?: string;
}

export interface McpCustomFieldFormEntry {
  jsonType?: string;
  name?: string;
  value?: string;
}

/** Значения формы создания/редактирования MCP-сервера. */
export interface McpServerFormValues {
  canonical_name: string;
  description: string;
  connection_type: McpConnectionType;
  command: string;
  arguments: McpArgumentFormEntry[];
  url: string;
  auth_type: McpAuthType;
  auth_token: string;
  auth_token_kind?: McpValueKind;
  auth_secret_id?: string;
  environment: McpNamedValueFormEntry[];
  headers: McpNamedValueFormEntry[];
  custom_fields: McpCustomFieldFormEntry[];
  stdio_cwd?: McpCustomFieldFormEntry;
}

export type WorkspaceCleanupReason = 'age' | 'low_space';

/** Строка лога очистки воркспейса рана (GET /runtime/workspace-cleanup). */
export interface WorkspaceCleanupLogEntry {
  worker_id?: string;
  run_id: string;
  run_status: string;
  size_bytes: number;
  reason: WorkspaceCleanupReason;
  cleaned_at: string;
  triggered_by: string;
}

export interface DiskSpaceInfo {
  free_bytes: number;
  total_bytes: number;
}

interface WorkerMeasurement {
  worker_id?: string;
  incarnation_id?: string;
  captured_at?: string;
}

export interface WorkspaceCleanupStatus extends WorkerMeasurement {
  log: WorkspaceCleanupLogEntry[];
  disk: DiskSpaceInfo | null;
}

export interface WorkspaceCleanupQueueStatus {
  worker_id: string;
  kind: string;
  pending: number;
  failed: number;
  unknown_age: number;
  oldest_enqueued_at: string | null;
  errors: string[];
}

export interface RunPurgeResult {
  candidate_run_count: number;
  workspace_directory_count: number;
  protected_run_count: number;
}

/** Текущие значения «Настроек сервера» (PUT /settings/runtime отправляет только их). */
export interface ServerStateSettings {
  workspace_retention_days_terminal: number;
  workspace_cleanup_cron: string;
  server_metric_interval_seconds: number;
  server_metric_retention_days: number;
  scheduler_history_retention_days: number;
  assistant_chat_retention_days: number;
}

/** Точка истории метрик, ASC по captured_at. */
export interface ServerMetricSample {
  captured_at: string;
  cpu_percent: number | null;
  mem_used_bytes: number;
  mem_total_bytes: number;
  incarnation_id?: string;
}

export interface ServerStateMetrics {
  samples: ServerMetricSample[];
  worker_id?: string;
  latest?: ServerMetricSample;
}

export interface ServerStateWorker {
  worker_id: string;
  incarnation_id: string;
  online: boolean;
  last_heartbeat_at?: string;
  schedule_leader?: boolean;
  workspace_root?: string;
  settings_applied_revision?: number;
  state?: 'STARTING' | 'READY' | 'DRAINING' | 'UNREACHABLE';
  shutdown_state?: 'STOPPING' | 'STOPPED';
  queued_runs?: number;
  running_runs?: number;
  configured_capacity?: number;
  recovery_problem?: {
    code: 'WAITING_FOR_PREVIOUS_WRITERS' | 'RECOVERY_METADATA_UNAVAILABLE';
    volume_id: string;
    predecessors: string[];
    confirmable_predecessors?: string[];
  };
  recovery_confirmations?: WorkerRecoveryConfirmation[];
}

export interface WorkerRecoveryConfirmation {
  predecessor_incarnation_id: string;
  volume_id: string;
  comment: string;
  actor_name: string;
  confirmed_at: string;
}

export interface ServerStateWorkers {
  selection_required: boolean;
  scheduler_embedded?: boolean;
  execution_settings_revision?: number;
  workers: ServerStateWorker[];
}
