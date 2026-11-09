export {
  useProjectSettings,
  normalizeRepositories,
  PROJECT_SETTINGS_SECTIONS,
  REPOSITORIES_SECTION,
  COMMIT_TEMPLATES_SECTION,
  PROJECT_RULES_SECTION,
  LAUNCH_PROFILES_SECTION,
  EXTERNAL_GATES_SECTION,
  MCP_SERVERS_SECTION,
  WEBHOOKS_SECTION,
  type ProjectSettingsHook,
  type TemplateDefaultFlags,
} from './useProjectSettings';

export {
  useProjectRules,
  PROJECT_RULES_TEMPLATE_OPTIONS,
  type ProjectRulesTemplateOption,
} from './useProjectRules';

export { type ScmProviderConfig, type Project } from '../api';
export { useProjectWebhooks, type UseProjectWebhooksResult } from './useProjectWebhooks';
