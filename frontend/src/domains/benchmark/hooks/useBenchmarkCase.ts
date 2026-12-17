import { useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useRunPolling } from '@shared/lib/useRunPolling';
import { cancelBenchmarkCase, getBenchmarkCase, getJudgeLog, retryFinalJudge, type CaseDetail } from '../api/benchmarkApi';

export function useBenchmarkCase(runId?: string, caseId?: string) {
  const { t } = useTranslation();
  const [detail, setDetail] = useState<CaseDetail | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    setDetail(null);
    setError(null);
  }, [runId, caseId]);

  const polling = Boolean(detail && ['PENDING', 'PREPARING', 'RUNNING', 'ASSISTANCE_REQUIRED',
    'EVIDENCE_PENDING', 'EVIDENCE_COLLECTING', 'JUDGING'].includes(detail.data.status));
  const load = useRunPolling(async (signal): Promise<void> => {
    if (!runId || !caseId) return;
    try {
      const next = await getBenchmarkCase(runId, caseId, signal);
      if (!signal.aborted) { setDetail(next); setError(null); }
    } catch (cause) {
      if (!signal.aborted) setError(cause instanceof Error ? cause.message : t('benchRebuild.loadFailed'));
    }
  }, [runId, caseId, t], { intervalMs: 5000, enabled: Boolean(runId && caseId), repeat: polling });

  const act = async (operation: () => Promise<unknown>): Promise<void> => {
    setBusy(true); setError(null);
    try { await operation(); await load(); }
    catch (cause) { setError(cause instanceof Error ? cause.message : t('benchRebuild.saveFailed')); }
    finally { setBusy(false); }
  };

  return {
    detail, busy, error, load, clearError: () => setError(null),
    retry: () => runId && caseId ? act(() => retryFinalJudge(runId, caseId)) : Promise.resolve(),
    cancel: () => runId && caseId ? act(() => cancelBenchmarkCase(runId, caseId)) : Promise.resolve(),
  };
}

export function useJudgeAttemptLog(runId: string, caseId: string, evaluationId: string, running: boolean) {
  const { t } = useTranslation();
  const [stdout, setStdout] = useState('');
  const [stderr, setStderr] = useState('');
  const [error, setError] = useState<string | null>(null);
  const offsets = useRef({ stdout: 0, stderr: 0 });

  useEffect(() => {
    let active = true;
    let loading = false;
    let nextPage: number | undefined;
    const load = async (): Promise<void> => {
      if (loading) return;
      loading = true;
      let hasMore = false;
      try {
        await Promise.all((['stdout', 'stderr'] as const).map(async (source) => {
          for (let page = 0; page < 8 && active; page++) {
            const chunk = await getJudgeLog(runId, caseId, evaluationId, source, offsets.current[source]);
            if (!active) return;
            if (chunk.offset < offsets.current[source]) {
              offsets.current[source] = 0;
              if (source === 'stdout') setStdout(''); else setStderr('');
              continue;
            }
            offsets.current[source] = chunk.offset;
            if (chunk.content) {
              if (source === 'stdout') setStdout((previous) => previous + chunk.content);
              else setStderr((previous) => previous + chunk.content);
            }
            if (chunk.offset >= chunk.size || !chunk.content) break;
            if (page === 7) hasMore = true;
          }
        }));
        if (active) setError(null);
      } catch (cause) {
        if (active) setError(cause instanceof Error ? cause.message : t('benchRebuild.judgeLogFailed'));
      } finally {
        loading = false;
        if (active && hasMore) nextPage = window.setTimeout(() => void load(), 500);
      }
    };
    void load();
    const timer = running ? window.setInterval(() => void load(), 3000) : undefined;
    return () => { active = false; if (timer) window.clearInterval(timer); if (nextPage) window.clearTimeout(nextPage); };
  }, [runId, caseId, evaluationId, running, t]);

  return { stdout, stderr, error };
}
