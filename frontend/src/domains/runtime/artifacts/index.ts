/**
 * Витрина кластера runtime/artifacts: страницы Artifacts и DeltaSummary.
 * Перенос из frontend/src/pages/Artifacts.jsx + DeltaSummary.jsx (Шаг F.3c).
 *
 * Машинная граница ui→api (05-decision.md §5.6): UI ходит в сеть только через hooks,
 * hooks зовут api/artifactsApi.ts, api — единственное место с apiRequest.
 */
export { ArtifactsPage, DeltaSummaryPage } from './ui';
export { useArtifacts, useDeltaSummary, type UseArtifactsResult, type UseDeltaSummaryResult } from './hooks';
export {
  loadArtifacts,
  loadRun,
  loadRunNodes,
  type Artifact,
  type DeltaRun,
  type RunNode,
} from './api';
