/**
 * Витрина lib-слоя project-домена: чистые функции/типы для autonomy.
 */

export {
  buildProjectAutonomyPath,
  buildProjectAutonomyCompareLabel,
  type AutonomyPeriod,
} from './projectAutonomy';

export {
  ACTUAL_GATES_TOOLTIP,
  WAIT_TIME_TOOLTIP,
  buildGateSummary,
  buildGateDeltaSummary,
  buildWaitSummary,
  buildWaitTotalSummary,
} from './autonomyTableCopy';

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
