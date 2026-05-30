export function benchmarkLabPath(caseId) {
  const value = String(caseId || '').trim();
  return value ? `/benchmark/${value}` : '/benchmark';
}

export function parseBenchmarkLabLocation(pathname) {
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
    return {
      isBenchmarkLabRoute: true,
      benchmarkCaseId: parts[2],
      isLegacyBenchmarkLabRoute: true,
      canonicalPath: benchmarkLabPath(parts[2]),
    };
  }
  if (parts[1]) {
    return {
      isBenchmarkLabRoute: true,
      benchmarkCaseId: parts[1],
      isLegacyBenchmarkLabRoute: false,
      canonicalPath: benchmarkLabPath(parts[1]),
    };
  }
  return {
    isBenchmarkLabRoute: false,
    benchmarkCaseId: null,
    isLegacyBenchmarkLabRoute: false,
    canonicalPath: null,
  };
}

export function resolveBenchmarkLabProjectLabel(benchmarkCase, projects = []) {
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
  return `${artifactA || 'Artifact A'} vs ${artifactB || 'Control'}`;
}

export function buildBenchmarkLabBreadcrumbLabels(benchmarkCase, projects = []) {
  const projectLabel = benchmarkCase
    ? resolveBenchmarkLabProjectLabel(benchmarkCase, projects)
    : null;
  return ['Benchmark Lab', projectLabel].filter(Boolean);
}
