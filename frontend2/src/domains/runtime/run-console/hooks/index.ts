/**
 * Витрина hooks run-console. Машиная граница ui→api: хуки ходят в ../api, UI зовёт хуки.
 *
 *   - useRunList:          загрузка списка прогонов + проектов (RunListView)
 *   - useRunDetail:        загрузка run/nodes/settings/audit-count + state-композитор (RunDetailView)
 *   - useRunProjects:      подгрузка проектов для projectNames в RunDetailView
 *   - useRunDetailActions: POST-мутации (cancel/retryPublish/recover/retryRun)
 *   - useNotifiedGate:     работа с sessionStorage notifiedGates
 */

export { useRunList, type UseRunListResult } from './useRunList';
export { useRunDetail, type UseRunDetailArgs, type UseRunDetailResult } from './useRunDetail';
export { useRunProjects, type UseRunProjectsResult } from './useRunProjects';
export { useRunDetailActions, type UseRunDetailActionsResult } from './useRunDetailActions';
