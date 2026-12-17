import { useEffect, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { useRunPolling } from '@shared/lib/useRunPolling';
import { deleteBenchmarkRun, getBenchmarkReport, recordDecision } from '../api/benchmarkApi';
import type { Decision, Report } from '../model/benchmarkTypes';

type RunStage = 'flows' | 'basket' | 'gates' | 'judge' | 'review' | 'results';

export function useBenchmarkRun(id?: string) {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const [report, setReport] = useState<Report | null>(null);
  const [tab, setTab] = useState<string | null>(null);
  const [stage, setStage] = useState<RunStage>('results');
  const [decisionOpen, setDecisionOpen] = useState(false);
  const [deleteOpen, setDeleteOpen] = useState(false);
  const [decision, setDecision] = useState<Decision['decision']>('NOT_RECOMMEND');
  const [comment, setComment] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    setReport(null);
    setError(null);
  }, [id]);

  const load = useRunPolling(async (signal) => {
    if (!id) return;
    try {
      const next = await getBenchmarkReport(id, signal);
      if (!signal.aborted) { setReport(next); setError(null); }
    } catch (cause) {
      if (!signal.aborted) setError(cause instanceof Error ? cause.message : t('benchRebuild.loadFailed'));
    }
  }, [id, t], {
    intervalMs: 5000, enabled: Boolean(id),
    repeat: report?.run.status === 'RUNNING' || (report?.run.status === 'COMPLETED' && !report.summary),
  });

  const act = async (operation: () => Promise<unknown>): Promise<void> => {
    setBusy(true); setError(null);
    try { await operation(); await load(); }
    catch (cause) { setError(cause instanceof Error ? cause.message : t('benchRebuild.saveFailed')); }
    finally { setBusy(false); }
  };

  const saveDecision = (): void => {
    if (!id || !report?.recommendation || report.decisions.length > 0 || busy) return;
    void act(async () => { await recordDecision(id, report.recommendation!.id, decision, comment); setDecisionOpen(false); setComment(''); });
  };

  const remove = async (): Promise<void> => {
    if (!id || !report || busy) return;
    setBusy(true); setError(null);
    try {
      await deleteBenchmarkRun(id);
      setDeleteOpen(false);
      navigate(`/benchmark/${report.run.benchmarkId}`);
    } catch (cause) { setError(cause instanceof Error ? cause.message : t('benchRebuild.deleteFailed')); }
    finally { setBusy(false); }
  };

  return {
    report, tab, setTab, stage, setStage, decisionOpen, setDecisionOpen, deleteOpen, setDeleteOpen, decision,
    setDecision, comment, setComment, busy, error, setError, load, saveDecision, remove,
  };
}
