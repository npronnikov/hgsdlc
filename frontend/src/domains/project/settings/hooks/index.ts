export {
  useProjectSettings,
  normalizeRepositories,
  PROJECT_SETTINGS_SECTIONS,
  REPOSITORIES_SECTION,
  COMMIT_TEMPLATES_SECTION,
  PROJECT_RULES_SECTION,
  type ProjectSettingsHook,
  type TemplateDefaultFlags,
} from './useProjectSettings';

export {
  useProjectRules,
  type ProjectRulesTemplateOption,
} from './useProjectRules';

export { type ScmProviderConfig, type Project } from '../api';
