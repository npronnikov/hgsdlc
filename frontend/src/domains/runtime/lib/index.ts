/**
 * Витрина runtime/lib — чистые утилиты, шарящиеся между страницами runtime
 * (run-console, run-detail, schedule, run-launch, inbox). Машиная граница:
 * эти функции НЕ делают apiRequest и не зависят от @domains/runtime/* (кроме себя).
 *
 * Источники:
 *   - runConsoleFormat:       utils/runConsoleFormat.js
 *   - runConsoleGatePolicy:   utils/runConsoleGatePolicy.js
 *   - runConsoleUserRequest:  utils/runConsoleUserRequest.js  (реэкспорт shared)
 *   - notifiedGates:          utils/notifiedGates.js
 *
 * Прочие runtime-утилиты из v1 разложены по доменам потребителей (R7, см. карту):
 *   - codeReview                  → runtime/code/model/codeReview.ts
 *   - infoPanelHeight             → flow-editor/lib/infoPanelHeight.ts
 *   - envVariables                → flow-editor/lib/envVariables.ts
 *   - lastRunStorage              → shared/lib/lastRunStorage.ts
 *   - repositoryLaunch            → project/pipeline/api/repositoryLaunch.ts
 *   - scmProviderRepositoryMatch  → project/lib/scmProviderRepositoryMatch.ts
 *   - ACTIVE_RUN_STATUSES         → shared/lib/ACTIVE_RUN_STATUSES.ts
 */

export {
  formatDate,
  formatTokenCount,
  formatDuration,
  resolveRunType,
  formatRunIdLabel,
  resolveRunProjectName,
  resolveWorkflowConfigAgent,
  normalizeSearch,
  isSamePollPayload,
  nodeTimelineColor,
  formatNodeExecutionDuration,
} from './runConsoleFormat';

export { shouldShowRunConsoleGate } from './runConsoleGatePolicy';

export { formatRunConsoleUserRequest } from './runConsoleUserRequest';

export {
  NOTIFIED_GATES_STORAGE_KEY,
  MAX_NOTIFIED_GATES,
  readNotifiedGatesFromSession,
  writeNotifiedGatesToSession,
  hasGateBeenNotified,
  markGateNotified,
} from './notifiedGates';
