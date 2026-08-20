/**
 * Витрина фичи runtime/flow-debug.
 *
 * GOD-декомпозиция frontend/src/pages/FlowDebugger.jsx (1499 строк):
 *   - api/    — машинная граница: startDebugRun/loadDebugRuns/publishDraft/
 *               applyVersionToDraft/saveFlow; run-management и список проектов —
 *               из соседних фич run-console/run-launch (без локальных копий)
 *   - hooks/  — useFlowDebugger (композитор всей state-логики); опросщик
 *               useRunPolling — соседняя фича run-detail того же домена runtime
 *   - lib/    — форматтеры/константы (runStatusColor/timeAgo/timeElapsed/...)
 *   - ui/     — FlowDebuggerPage (композитор) + 4 таб-компонента + ExecutionInfoPanel
 *               + ExecutionTimeline + DraftYamlEditor + RunListElapsed
 */

export * from './api';
export * from './hooks';
export * from './lib';
export * from './ui';
