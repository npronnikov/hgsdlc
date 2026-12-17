import { useEffect, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { useRunPolling } from '@shared/lib/useRunPolling';
import { deleteBenchmark, deleteBenchmarkRun, getBenchmark, launchBenchmark } from '../api/benchmarkApi';
import type { BenchmarkDefinition, BenchmarkRun } from '../model/benchmarkTypes';

export function useBenchmarkDefinition(benchmarkId?: string) {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const [benchmark, setBenchmark] = useState<BenchmarkDefinition | null>(null);
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState(false);
  const [deleteTarget, setDeleteTarget] = useState<BenchmarkRun | 'benchmark' | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    setBenchmark(null);
    setLoading(true);
    setError(null);
  }, [benchmarkId]);

  const load = useRunPolling(async (signal) => {
    if (!benchmarkId) return;
    try {
      const next = await getBenchmark(benchmarkId, signal);
      if (!signal.aborted) { setBenchmark(next); setError(null); }
    } catch (cause) {
      if (!signal.aborted) setError(cause instanceof Error ? cause.message : t('benchRebuild.loadFailed'));
    } finally {
      if (!signal.aborted) setLoading(false);
    }
  }, [benchmarkId, t], {
    intervalMs: 5000, enabled: Boolean(benchmarkId), repeat: Boolean(benchmark?.runs.some((run) => run.status === 'RUNNING')),
  });

  const launch = async (): Promise<void> => {
    if (!benchmark || busy) return;
    setBusy(true); setError(null);
    try {
      const run = await launchBenchmark(benchmark.id, benchmark.resourceVersion, benchmark.basket.resourceVersion);
      navigate(`/benchmark/runs/${run.id}`);
    } catch (cause) { setError(cause instanceof Error ? cause.message : t('benchRebuild.saveFailed')); }
    finally { setBusy(false); }
  };

  const remove = async (): Promise<void> => {
    if (!benchmark || !deleteTarget || busy) return;
    setBusy(true); setError(null);
    try {
      if (deleteTarget === 'benchmark') {
        await deleteBenchmark(benchmark.id);
        navigate('/benchmark');
      } else {
        await deleteBenchmarkRun(deleteTarget.id);
        setDeleteTarget(null);
        await load();
      }
    } catch (cause) { setError(cause instanceof Error ? cause.message : t('benchRebuild.deleteFailed')); }
    finally { setBusy(false); }
  };

  return { benchmark, loading, busy, deleteTarget, setDeleteTarget, error, setError, load, launch, remove };
}
