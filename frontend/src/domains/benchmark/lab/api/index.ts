/**
 * Витрина api-слоя домена benchmark/lab. Машиная граница ui→api.
 */

export {
  listCases,
  listProjects,
  getRuntimeSettings,
  listCaseRuns,
  getRun,
  fetchFileComparison,
  startRun,
  rerunRun,
  submitVerdict,
  listSkillVersions,
  fetchSkillContent,
  saveSkillDraft,
  type BenchCase,
  type ProjectRef,
  type RuntimeSettings,
} from './benchmarkLabApi';
