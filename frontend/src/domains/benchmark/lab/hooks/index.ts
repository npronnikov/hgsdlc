/**
 * Витрина hooks-слоя домена benchmark/lab.
 *
 * Декомпозиция useBenchmarkLab (бывший god-хук ~1266 строк) по аналогии с
 * runtime/gate/hooks: композитор useBenchmarkLab + 3 под-хука:
 *   - useBenchmarkLabState:  state (case/runs/projects/form/A-B/loaders/fullscreen/refs)
 *   - useBenchmarkRuns:      action (start/rerun + saveDraft + applyVersionSelection)
 *   - useBenchmarkVerdict:   action/state (submitVerdict + line-comments + context-menu)
 */

export { useBenchmarkLab, type UseBenchmarkLabResult } from './useBenchmarkLab';
export {
  useBenchmarkLabState,
  type UseBenchmarkLabStateResult,
} from './useBenchmarkLabState';
export {
  useBenchmarkRuns,
  type UseBenchmarkRunsArgs,
  type UseBenchmarkRunsResult,
} from './useBenchmarkRuns';
export {
  useBenchmarkVerdict,
  type UseBenchmarkVerdictArgs,
  type UseBenchmarkVerdictResult,
} from './useBenchmarkVerdict';
export {
  type EditorHandleRegistry,
  type MonacoHandleRegistry,
  type DecorationIdsRegistry,
  type LoadArtifactArgs,
  type SaveDraftArgs,
} from './types';
