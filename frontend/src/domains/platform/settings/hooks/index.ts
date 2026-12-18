export { useSettings, type UseSettingsResult } from './useSettings';
export { useApiKeys, type UseApiKeysResult } from './useApiKeys';
export { useCodingAgentCheck } from './useCodingAgentCheck';
export { useCodingAgentModels, type UseCodingAgentModelsResult } from './useCodingAgentModels';
export { useWorkspaceCleanup, type UseWorkspaceCleanupResult } from './useWorkspaceCleanup';
export { useServerStateMetrics, type UseServerStateMetricsResult } from './useServerStateMetrics';
export { useMcpServers, type UseMcpServersResult } from './useMcpServers';


export {
  useAppLogStream,
  type AppLogStreamStatus,
  type UseAppLogStreamResult,
} from './useAppLogStream';

// Re-export api functions that UI modals call directly (GenerateKeyModal, etc.).
// They wrap idempotent POSTs that don't fit the section-level hooks.
export { createApiKey, listActiveProjects } from '../api';

export { useUserActivitySettings, type UseUserActivitySettingsResult } from './useUserActivitySettings';
