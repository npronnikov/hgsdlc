/**
 * Витрина run-console. Структура домена:
 *   - ui/RunConsolePage:  тонкий роутер (без runId — список, с runId — детальный)
 *   - ui/RunListView:     список прогонов с фильтрами/сводкой
 *   - ui/RunDetailView:   композитор детального вида (graph + info + timeline + gate)
 *   - api/runConsoleApi:  машинная граница api (R5)
 *   - hooks:              пусто (состояние живёт в UI, как в v1)
 *
 * Тяжёлые run-сайдбар компоненты (LiveGraph/NodeDetailPanel/RunCodeEditor/
 * NodeExecDuration/HumanGatePanel) живут в соседнем домене @domains/runtime/run-detail
 * — там же, где и в v1 лежали рядом (components/run/).
 *
 * Перенос frontend/src/pages/RunConsole.jsx + components/run/RunListView.jsx +
 * components/run/RunDetailView.jsx — 1:1 по DOM/className/data-testid.
 */

export { RunConsolePage, default as RunConsolePageDefault } from './ui/RunConsolePage';
export { RunListView, type RunListViewProps } from './ui/RunListView';
export { RunDetailView, type RunDetailViewProps } from './ui/RunDetailView';

export {
  type RuntimeSettingsResponse,
  type AuditCountResponse,
  fetchRuns,
  fetchProjects,
  fetchRuntimeSettings,
  fetchRun,
  fetchRunNodes,
  fetchRunAuditCount,
  cancelRun,
  retryPublish,
  recoverRun,
  retryRun,
} from './api';
