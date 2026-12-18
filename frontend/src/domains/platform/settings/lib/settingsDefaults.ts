/**
 * Дефолты и константы для Settings — дословный порт из pages/Settings.jsx.
 */

export const DEFAULT_CATALOG_REPO_URL = 'https://gitverse.ru/kakvsbere/hgsdlc-catalog.git';

export const BASE_EDITOR_OPTIONS = {
  minimap: { enabled: false },
  scrollBeyondLastLine: false,
  automaticLayout: true,
  wordWrap: 'on',
  fontFamily: "'Monaco', 'Menlo', 'Ubuntu Mono', 'Consolas', 'source-code-pro', monospace",
  fontSize: 13,
  lineHeight: 20,
} as const;

export const SETTINGS_SECTIONS = [
  { key: 'execution', titleKey: 'settingsPage.sectionRuntime', descKey: 'settingsPage.sectionRuntimeDesc' },
  { key: 'catalog', titleKey: 'settingsPage.sectionCatalog', descKey: 'settingsPage.sectionCatalogDesc' },
  { key: 'git', titleKey: 'settingsPage.sectionGit', descKey: 'settingsPage.sectionGitDesc' },
  { key: 'mcp', titleKey: 'settingsPage.sectionMcp', descKey: 'settingsPage.sectionMcpDesc' },
  { key: 'api-keys', titleKey: 'settingsPage.sectionApiKeys', descKey: 'settingsPage.sectionApiKeysDesc' },
  { key: 'cleanup-metrics', titleKey: 'settingsPage.sectionServerSettings', descKey: 'settingsPage.sectionServerSettingsDesc' },
  { key: 'user-activity', titleKey: 'settingsPage.sectionUserActivity', descKey: 'settingsPage.sectionUserActivityDesc' },
  { key: 'background-jobs', titleKey: 'settingsPage.sectionBackgroundJobs', descKey: 'settingsPage.sectionBackgroundJobsDesc' },
  { key: 'workers', titleKey: 'settingsPage.sectionWorkers', descKey: 'settingsPage.sectionWorkersDesc' },
] as const;

export function defaultAgentLaunchCommand(agent: string | null | undefined): string {
  const n = String(agent || '').trim().toLowerCase();
  if (n === 'claude') return 'npx -y @agentclientprotocol/claude-agent-acp';
  if (n === 'gigacode') return 'gigacode --acp';
  if (n === 'codex') return 'npx -y @agentclientprotocol/codex-acp';
  if (n === 'opencode') return 'opencode acp';
  return 'qwen --acp';
}

export interface AgentConfiguration {
  codingAgent: string;
  launchCommand: string;
  key: string;
}

export function getAgentConfiguration(values: Partial<import('../model').SettingsFormValues>): AgentConfiguration | null {
  const codingAgent = values.coding_agent?.trim().toLowerCase();
  if (!codingAgent) return null;
  const settingsEnabled = values.agent_settings_json_enabled ?? false;
  const settingsJson = values.agent_settings_json ?? '';
  const launchCommand = values.agent_launch_command?.trim() || defaultAgentLaunchCommand(codingAgent);
  return {
    codingAgent,
    launchCommand,
    key: JSON.stringify([
      codingAgent,
      launchCommand,
      settingsEnabled,
      settingsEnabled && settingsJson.trim() ? settingsJson : '',
      values.agent_login_shell_enabled ?? true,
    ]),
  };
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
    coding_agent: agent,
    ai_timeout_seconds: 900,
    acp_idle_timeout_seconds: 1800,
    acp_max_live_processes: 4,
    assistant_max_sessions: 2,
    benchmark_max_sessions: 1,
    assistant_chars_per_token: 3,
    assistant_staleness_margin_tokens: 130000,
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
    coding_agent: agent,
    default_coding_model: data?.default_coding_model || undefined,
    ai_timeout_seconds: data?.ai_timeout_seconds ?? 900,
    acp_idle_timeout_seconds: data?.acp_idle_timeout_seconds ?? 1800,
    acp_max_live_processes: data?.acp_max_live_processes ?? 4,
    assistant_max_sessions: data?.assistant_max_sessions ?? 2,
    benchmark_max_sessions: data?.benchmark_max_sessions ?? 1,
    assistant_chars_per_token: data?.assistant_chars_per_token ?? 3,
    assistant_staleness_margin_tokens: data?.assistant_staleness_margin_tokens ?? 130000,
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

export function buildMcpCanonicalNameRules(t: (key: string) => string) {
  return [
    { required: true, message: t('settingsPage.enterServerName') },
    {
      pattern: /^[a-z0-9](?:[a-z0-9_-]*[a-z0-9])?$/,
      message: t('settingsPage.lowercasePattern'),
    },
  ];
}
