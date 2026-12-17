import { useEffect, useState } from 'react';
import { setBenchmarkLiveState } from '@domains/assistant';
import { useTranslation } from 'react-i18next';
import { useRunPolling } from '@shared/lib/useRunPolling';
import { getBenchmarkRegistry } from '../api/benchmarkApi';
import type { BenchmarkRegistry } from '../model/benchmarkTypes';

export function useBenchmarkRegistry() {
  const { t } = useTranslation();
  const [projects, setProjects] = useState<BenchmarkRegistry['projects']>([]);
  const [benchmarks, setBenchmarks] = useState<BenchmarkRegistry['benchmarks']>([]);
  const [projectId, setProjectId] = useState<string | undefined>();
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const load = useRunPolling(async (signal, reason) => {
    const silent = reason === 'poll';
    if (!silent) setLoading(true);
    setError(null);
    try {
      const registry = await getBenchmarkRegistry(signal);
      if (signal.aborted) return;
      setProjects(registry.projects);
      setBenchmarks(registry.benchmarks);
      setProjectId((current) => registry.projects.some((project) => project.id === current) ? current : undefined);
    } catch (cause) {
      if (!signal.aborted) setError(cause instanceof Error ? cause.message : t('benchRebuild.loadFailed'));
    } finally {
      if (!signal.aborted) setLoading(false);
    }
  }, [t], { intervalMs: 5000, repeat: benchmarks.some((benchmark) => benchmark.hasRunningRun) });

  useEffect(() => {
    setBenchmarkLiveState({ route: '/benchmark', context: { projectId } });
    return () => setBenchmarkLiveState(null);
  }, [projectId]);

  return { projects, benchmarks, projectId, setProjectId, loading, error, load };
}
