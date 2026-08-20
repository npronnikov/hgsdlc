/**
 * Маршруты Benchmark Lab. Порт дословный из frontend/src/utils/benchmarkRoutes.js.
 *
 * Здесь — только чистые функции роутинга, не зависящие от lab-компонентов.
 * (LiveGraph перенесён в @domains/runtime/flow-graph; NodeDetailPanel — в runtime/run-detail.)
 */

import type { TFunction } from 'i18next';

export function benchmarkLabPath(caseId: string | null | undefined): string {
  const value = String(caseId || '').trim();
  return value ? `/benchmark/${value}` : '/benchmark';
}

export interface BenchmarkLabLocation {
  isBenchmarkLabRoute: boolean;
  benchmarkCaseId: string | null;
  isLegacyBenchmarkLabRoute: boolean;
  canonicalPath: string | null;
}

export function parseBenchmarkLabLocation(pathname: string | null | undefined): BenchmarkLabLocation {
  const parts = String(pathname || '').split('/').filter(Boolean);
  if (parts[0] !== 'benchmark') {
    return {
      isBenchmarkLabRoute: false,
      benchmarkCaseId: null,
      isLegacyBenchmarkLabRoute: false,
      canonicalPath: null,
    };
  }
  if (parts[1] === 'lab' && parts[2]) {
    const caseId = parts[2] as string;
    return {
      isBenchmarkLabRoute: true,
      benchmarkCaseId: caseId,
      isLegacyBenchmarkLabRoute: true,
      canonicalPath: benchmarkLabPath(caseId),
    };
  }
  if (parts[1]) {
    const caseId = parts[1] as string;
    return {
      isBenchmarkLabRoute: true,
      benchmarkCaseId: caseId,
      isLegacyBenchmarkLabRoute: false,
      canonicalPath: benchmarkLabPath(caseId),
    };
  }
  return {
    isBenchmarkLabRoute: false,
    benchmarkCaseId: null,
    isLegacyBenchmarkLabRoute: false,
    canonicalPath: null,
  };
}

interface ProjectLike {
  id?: string | null;
  name?: string | null;
}

interface BenchmarkCaseLike {
  project_id?: string | null;
  project_name?: string | null;
  name?: string | null;
  artifact_id?: string | null;
  artifact_id_b?: string | null;
}

export function resolveBenchmarkLabProjectLabel(
  benchmarkCase: BenchmarkCaseLike | null | undefined,
  projects: ProjectLike[] = [],
  t?: TFunction,
): string {
  const projectId = String(benchmarkCase?.project_id || '').trim();
  const project = projects.find((item) => String(item?.id || '') === projectId);
  const projectName = String(project?.name || benchmarkCase?.project_name || '').trim();
  if (projectName) {
    return projectName;
  }
  if (projectId) {
    return projectId;
  }
  const caseName = String(benchmarkCase?.name || '').trim();
  if (caseName) {
    return caseName;
  }
  const artifactA = String(benchmarkCase?.artifact_id || '').trim();
  const artifactB = String(benchmarkCase?.artifact_id_b || '').trim();
  const artifactALabel = artifactA || t?.('benchmark.artifactAFallback') || 'Artifact A';
  const artifactBLabel = artifactB || t?.('benchmark.controlFallback') || 'Control';
  return `${artifactALabel} ${t?.('benchmark.vs') || 'vs'} ${artifactBLabel}`;
}

export function buildBenchmarkLabBreadcrumbLabels(
  benchmarkCase: BenchmarkCaseLike | null | undefined,
  projects: ProjectLike[] = [],
  t?: TFunction,
): string[] {
  const projectLabel = benchmarkCase
    ? resolveBenchmarkLabProjectLabel(benchmarkCase, projects, t)
    : null;
  const labLabel = t?.('route.benchmarkLab') || 'Benchmark Lab';
  return [labLabel, projectLabel].filter(Boolean) as string[];
}
