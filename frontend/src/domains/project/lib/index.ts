/**
 * Витрина lib-слоя project-домена: чистые функции и типы проекта.
 */

export {
  calculateDelta,
  formatDeltaPercent,
  buildAutonomyDashboardSnapshot,
  type AutonomyPeriodInput,
  type AutonomyDashboardSnapshot,
  type FlowInput,
  type FlowSnapshot,
} from './autonomyDashboard';

export {
  repositoryRemoteHost,
  providerRepositoryHosts,
  validateRepositoryMatchesProvider,
  hasRepositoryProviderMismatch,
  type ValidationResult,
} from './scmProviderRepositoryMatch';
