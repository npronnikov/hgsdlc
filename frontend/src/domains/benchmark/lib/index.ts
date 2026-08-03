/**
 * Витрина lib-слоя домена benchmark.
 *
 * Здесь — чистые функции/типы, не зависящие от React: роутинг lab, форматтеры вердикта,
 * резолвер инструкции рана. detectLanguage/formatDate импортируются из @shared/index.
 */

export {
  benchmarkLabPath,
  parseBenchmarkLabLocation,
  resolveBenchmarkLabProjectLabel,
  buildBenchmarkLabBreadcrumbLabels,
  type BenchmarkLabLocation,
} from './benchmarkRoutes';

export {
  ACTIVE_BENCHMARK_RUN_STATUSES,
  formatBenchmarkVerdictLabel,
  verdictColor,
  type BenchmarkVerdictColor,
} from './benchmarkLabFormat';

export {
  resolveBenchmarkRunInstruction,
  type ResolveBenchmarkRunInstructionArgs,
} from './benchmarkRunInfo';
