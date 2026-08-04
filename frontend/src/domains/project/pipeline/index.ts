export { ProductPipelinePage } from './ui';

/**
 * Публичный api-контракт фичи, который потребляет домен runtime (run-launch, schedule).
 * Реэкспорт кураторский (без export *) — только то, что реально используется снаружи (R6).
 * Внутренние сетевые операции (loadProjectPipeline/startRun/...) сюда НЕ входят: они
 * нужны только самой фиче и потребляются через относительный импорт api/.
 */
export {
  buildRepositoryLaunchPayload,
  normalizeCodingAgent,
  filterScheduleFlowsByRuntimeAgent,
  isMultirepositoryFlow,
  projectRepositories,
  repositoryAliases,
  type PipelineProject,
  type PipelineFlow,
} from './api';
