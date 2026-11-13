import { useCallback, useEffect, useState } from 'react';
import { setBenchmarkLiveState } from '@domains/assistant';
import { useTranslation } from 'react-i18next';
import { listProjects, type Project } from '@domains/project/projects';
import { listBenchmarks } from '../api/benchmarkApi';
import type { BenchmarkDefinition } from '../model/benchmarkTypes';

export function useBenchmarkRegistry() {
  const { t } = useTranslation();
  const [projects, setProjects] = useState<Project[]>([]);
  const [benchmarks, setBenchmarks] = useState<BenchmarkDefinition[]>([]);
  const [projectId, setProjectId] = useState<string | undefined>();
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const load = useCallback(async (silent = false) => {
    if (!silent) setLoading(true);
    setError(null);
    try {
      const available = await listProjects();
      setProjects(available);
      const fetched = await Promise.all(available.map((project) => listBenchmarks(project.id)));
      setBenchmarks(fetched.flat().sort((a, b) => b.updatedAt.localeCompare(a.updatedAt)));
    } catch (cause) {
      setError(cause instanceof Error ? cause.message : t('benchRebuild.loadFailed'));
    } finally {
      if (!silent) setLoading(false);
    }
  }, [t]);

  useEffect(() => { void load(); }, [load]);
  useEffect(() => {
    if (!benchmarks.some((benchmark) => benchmark.runs.some((run) => run.status === 'RUNNING'))) return;
    const timer = window.setInterval(() => void load(true), 5000);
    return () => window.clearInterval(timer);
  }, [benchmarks, load]);

  useEffect(() => {
    setBenchmarkLiveState({ route: '/benchmark', context: { projectId } });
    return () => setBenchmarkLiveState(null);
  }, [projectId]);

  return { projects, benchmarks, projectId, setProjectId, loading, error, load };
}
