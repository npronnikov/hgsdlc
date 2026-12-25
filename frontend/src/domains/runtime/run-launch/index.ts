/**
 * Витрина кластера runtime/run-launch — страница запуска прогона.
 * Декомпозиция GOD-страницы frontend/src/pages/RunLaunch.jsx (916 строк) — Шаг F.3b.
 * Композитор < 200 строк; секции < 250 каждая; apiRequest только в api/.
 */

export { RunLaunchEntry as RunLaunchPage } from './ui/RunLaunchEntry';
export { useRunLaunch, type UseRunLaunchResult, type RepositoryOption } from './hooks';
export { useRunModelPreflight } from './hooks/useRunModelPreflight';
export { useMcpPreflight, type UseMcpPreflightResult } from './hooks/useMcpPreflight';
export { useExternalGatePreflight } from './hooks/useExternalGatePreflight';
export { ExternalGateSection, externalGateLaunchReady } from './ui/ExternalGateSection';
export { McpPreflightSection } from './ui/McpPreflightSection';
export { UserFilesUploadControl, userFilesValidator } from './ui/ParamsSection';
export {
  fetchProjects,
  fetchFlows,
  fetchFlowDetails,
  fetchRuntimeSettings,
  preflightRunModels,
  fetchExternalGatePreflight,
  fileToBase64,
  type ExternalGatePreflightNode,
  createRun,
  type CreateRunArgs,
} from './api';
// Конфигурации запуска: настройки проекта (другой домен) читают список и
// удаляют через витрину — глубокий импорт в api запрещён (05-decision §5.6)
export {
  fetchProjectLaunchProfiles,
  deleteProjectLaunchProfile,
  setProductOwnerProfileAccess,
} from './api';
export type {
  ProjectLaunchProfile,
  LaunchProfileBindingHealth,
} from './model/launchProfileTypes';
export type {
  RepositoryBranchOverrides,
  RepositoryAliasMapping,
  RunLaunchFormValues,
  ParsedFlowYaml,
  LaunchConfig,
  NamedOption,
  FlowOption,
  PipelineProjectLite,
  PipelineFlowLite,
  CodingAgentModel,
  UnavailableModelNode,
  ModelCatalogConfirmation,
  RunModelPreflightResponse,
  McpRefIssue,
} from './model';
export { parseFlowSnapshot } from './hooks/runLaunchHelpers';
