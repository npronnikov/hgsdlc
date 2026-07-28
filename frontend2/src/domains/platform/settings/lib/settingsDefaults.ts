/**
 * Дефолты и константы для Settings — дословный порт из pages/Settings.jsx.
 */

export const DEFAULT_CATALOG_REPO_URL = 'https://github.com/npronnikov/catalog.git';

export const BASE_EDITOR_OPTIONS = {
  minimap: { enabled: false },
  scrollBeyondLastLine: false,
  automaticLayout: true,
  wordWrap: 'on',
  fontFamily: "'Monaco', 'Menlo', 'Ubuntu Mono', 'Consolas', 'source-code-pro', monospace",
  fontSize: 13,
  lineHeight: 20,
} as const;

export interface SettingsSectionMeta {
  key: string;
  desc: string;
}

export const SETTINGS_SECTIONS: readonly SettingsSectionMeta[] = [
  { key: 'Runtime Settings', desc: 'Coding agent, workspace, timeouts and run-level policies.' },
  { key: 'Catalog Settings', desc: 'Remote repository, branch and checksum settings.' },
  { key: 'Git Settings', desc: 'SCM provider credentials and local git identity.' },
  { key: 'MCP Servers', desc: 'Global Model Context Protocol server definitions for AI nodes.' },
  { key: 'API Keys Settings', desc: 'Keys that allow external systems and CI pipelines to launch flows via the API.' },
  { key: 'Webhooks Settings', desc: 'Outbound event notifications to external services.' },
  { key: 'System Cleanup', desc: 'Destructive maintenance actions for runtime data and old workspaces.' },
];

export const HOOK_NAME_RULES = [
  { required: true, message: 'Enter hook name' },
  {
    pattern: /^[a-z][a-z_-]*[a-z]$/,
    message: 'Use lowercase letters with "-" or "_" only; start and end with a letter',
  },
] as const;

export const OUTBOUND_EVENT_OPTIONS = [
  'RUN_STARTED',
  'RUN_COMPLETED',
  'RUN_FAILED',
  'RUN_CANCELLED',
  'GATE_WAITING',
  'GATE_DECIDED',
  'PUBLISH_COMPLETED',
  'PUBLISH_FAILED',
] as const;

export const HTTP_METHOD_OPTIONS = ['POST', 'GET', 'PUT'] as const;

export function defaultAgentLaunchCommand(agent: string | null | undefined): string {
  const n = String(agent || '').trim().toLowerCase();
  if (n === 'claude') return 'npx -y @agentclientprotocol/claude-agent-acp';
  if (n === 'gigacode') return 'gigacode --acp';
  if (n === 'codex') return 'npx -y @agentclientprotocol/codex-acp';
  if (n === 'opencode') return 'opencode acp';
  return 'qwen --acp';
}

export function defaultAgentSettingsJsonTemplate(agent: string | null | undefined): string {
  const n = String(agent || '').trim().toLowerCase();
  if (n === 'claude') return '{\n  "agent": "claude",\n  "dangerously_skip_permissions": true,\n  "output_format": "stream-json"\n}\n';
  if (n === 'gigacode') return '{\n  "agent": "gigacode",\n  "approval_mode": "auto-edit",\n  "output_format": "stream-json",\n  "include_partial_messages": true\n}\n';
  if (n === 'codex') return '{\n  "env": {\n    "OPENAI_API_KEY": "${OPENAI_API_KEY}",\n    "CODEX_MODEL": "o4-mini"\n  }\n}\n';
  if (n === 'opencode') return '{\n  "$schema": "https://opencode.ai/config.json",\n  "permission": {\n    "edit": "allow",\n    "bash": "allow",\n    "skill": {\n      "*": "allow"\n    }\n  }\n}\n';
  return '{\n  "agent": "qwen",\n  "approval_mode": "yolo",\n  "channel": "CI",\n  "output_format": "stream-json",\n  "include_partial_messages": true\n}\n';
}

export function defaultSettingsFormValues(agent: string): import('../model').SettingsFormValues {
  return {
    workspace_root: '/tmp/workspace',
    coding_agent: agent,
    ai_timeout_seconds: 900,
    acp_idle_timeout_seconds: 1800,
    acp_max_live_processes: 4,
    allow_parallel_runs: false,
    prompt_language: 'en',
    agent_launch_command: defaultAgentLaunchCommand(agent),
    agent_settings_json: '',
    agent_settings_json_enabled: false,
    agent_login_shell_enabled: true,
    catalog_repo_url: DEFAULT_CATALOG_REPO_URL,
    catalog_default_branch: 'main',
    catalog_verify_checksum: true,
    catalog_scm_provider_id: '',
    git_username: '',
    scm_provider: '',
    scm_api_base_url: '',
    scm_api_token: '',
    local_git_username: '',
    local_git_email: '',
  };
}

/** Перевод RuntimeSettingsData → SettingsFormValues (порт load-функции из Settings.jsx). */
export function runtimeDataToFormValues(
  data: import('../model').RuntimeSettingsData,
): import('../model').SettingsFormValues {
  const providers = Array.isArray(data?.scm_providers) ? data.scm_providers : [];
  const selectedProvider =
    providers.find((provider) => provider.value === data?.scm_provider) ||
    providers.find((provider) => provider.default_provider) ||
    providers[0] ||
    null;
  const agent = data?.coding_agent || 'qwen';
  return {
    workspace_root: data?.workspace_root || '/tmp/workspace',
    coding_agent: agent,
    ai_timeout_seconds: data?.ai_timeout_seconds ?? 900,
    acp_idle_timeout_seconds: data?.acp_idle_timeout_seconds ?? 1800,
    acp_max_live_processes: data?.acp_max_live_processes ?? 4,
    allow_parallel_runs: Boolean(data?.allow_parallel_runs),
    prompt_language: data?.prompt_language || 'en',
    agent_launch_command: data?.agent_launch_command || defaultAgentLaunchCommand(agent),
    agent_settings_json: typeof data?.agent_settings_json === 'string' ? data.agent_settings_json : '',
    agent_settings_json_enabled: Boolean(data?.agent_settings_json_enabled),
    agent_login_shell_enabled: data?.agent_login_shell_enabled ?? true,
    catalog_repo_url: data?.catalog_repo_url || DEFAULT_CATALOG_REPO_URL,
    catalog_default_branch: data?.catalog_default_branch || 'main',
    catalog_verify_checksum: data?.catalog_verify_checksum ?? true,
    catalog_scm_provider_id: data?.catalog_scm_provider_id || '',
    git_username: data?.git_username || '',
    scm_provider: data?.scm_provider || selectedProvider?.value || '',
    scm_api_base_url: data?.scm_api_base_url || selectedProvider?.default_api_base_url || '',
    scm_api_token: data?.scm_api_token || '',
    local_git_username: data?.local_git_username || '',
    local_git_email: data?.local_git_email || '',
  };
}

// === MCP Servers ===

export const MCP_CANONICAL_NAME_RULES = [
  { required: true, message: 'Enter canonical name' },
  {
    pattern: /^[a-z0-9](?:[a-z0-9_-]*[a-z0-9])?$/,
    message: 'Use lowercase letters, digits, "-" or "_"',
  },
] as const;

export const MCP_TRANSPORT_OPTIONS: ReadonlyArray<{ value: 'STDIO' | 'HTTP'; label: string }> = [
  { value: 'STDIO', label: 'STDIO' },
  { value: 'HTTP', label: 'HTTP' },
];

/** JSON-шаблон config по транспорту (контракт бэкенда McpSettingsValidator). */
export function defaultMcpConfigTemplate(transport: 'STDIO' | 'HTTP' = 'STDIO'): string {
  if (transport === 'HTTP') {
    return '{\n  "url": "https://mcp.example.com",\n  "bearer_token_env_var": "MCP_TOKEN",\n  "static_headers": {},\n  "env_headers": {}\n}\n';
  }
  return '{\n  "command": "npx",\n  "args": ["-y", "@modelcontextprotocol/server-github"],\n  "cwd": "${PROJECT_ROOT}",\n  "env_vars": ["GITHUB_TOKEN"]\n}\n';
}

/** Pretty-print сохранённого config, иначе — шаблон по транспорту. */
export function formatMcpConfigJson(
  value: unknown,
  fallbackTransport: 'STDIO' | 'HTTP' = 'STDIO',
): string {
  if (!value) {
    return defaultMcpConfigTemplate(fallbackTransport);
  }
  if (typeof value === 'string') {
    return value;
  }
  try {
    return `${JSON.stringify(value, null, 2)}\n`;
  } catch {
    return defaultMcpConfigTemplate(fallbackTransport);
  }
}
