export { useSettings, type UseSettingsResult } from './useSettings';
export { useApiKeys, type UseApiKeysResult } from './useApiKeys';
export { useCodingAgentModels, type UseCodingAgentModelsResult } from './useCodingAgentModels';
export { useWorkspaceCleanup, type UseWorkspaceCleanupResult } from './useWorkspaceCleanup';
export { useServerStateMetrics, type UseServerStateMetricsResult } from './useServerStateMetrics';
export { useWebhooks, type UseWebhooksResult } from './useWebhooks';
export { useMcpServers, type UseMcpServersResult } from './useMcpServers';
export { useExternalGates, type UseExternalGatesResult } from './useExternalGates';
export type {
  ExternalAdapterConfig,
  ExternalAdapterCreatePayload,
  ExternalAdapterUpdatePayload,
  ManageableTeam,
  TestConnectionResult,
} from './useExternalGates';
export {
  useAppLogStream,
  type AppLogStreamStatus,
  type UseAppLogStreamResult,
} from './useAppLogStream';

// Re-export api functions that UI modals call directly (GenerateKeyModal, etc.).
// They wrap idempotent POSTs that don't fit the section-level hooks.
export { createApiKey, listActiveProjects } from '../api';
export { useCallbackApiKeys } from './useCallbackApiKeys';
