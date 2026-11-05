/**
 * useSuite — сессия эксперимента /benchmark/:suiteId: деталь + poll 5с, пока
 * сьют не терминален (запущенные клетки дорабатывают); мутации (отмена,
 * перезапуск клетки/судьи, override) перечитывают деталь. Экспорт — Blob.
 */

import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { message, useServerFeedback } from '@shared/index';
import {
  cancelSuite,
  exportSuite,
  getSuite,
  overrideCellMetric,
  rerunCell,
  rerunCellJudge,
} from '../api/suitesApi';
import type { CellDto, ExportFormat, OverridePayload, SuiteDetails } from '../model/types';

const POLL_INTERVAL_MS = 5_000;

const isLive = (s: SuiteDetails | null): boolean =>
  s != null && (s.status === 'running' || s.status === 'evaluating');

export function useSuite(suiteId: string | undefined) {
  const { t } = useTranslation();
  const [suite, setSuite] = useState<SuiteDetails | null>(null);
  const saveFeedback = useServerFeedback();
  const [loading, setLoading] = useState(true);
  const [loadFailed, setLoadFailed] = useState(false);
  const [notFound, setNotFound] = useState(false);
  const seqRef = useRef(0);
  const mountedRef = useRef(true);

  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
    };
  }, []);

  const reload = useCallback(
    async (opts: { silent?: boolean } = {}): Promise<boolean> => {
      if (!suiteId) return false;
      const seq = ++seqRef.current;
      const { silent = false } = opts;
      if (!silent) setLoading(true);
      try {
        const data = await getSuite(suiteId);
        if (seq !== seqRef.current || !mountedRef.current) return false;
        setSuite(data);
        setLoadFailed(false);
        setNotFound(false);
        return true;
      } catch (err) {
        if (seq === seqRef.current && mountedRef.current && !silent) {
          const status = (err as { status?: number } | null)?.status;
          if (status === 404) {
            setNotFound(true);
          } else {
            setLoadFailed(true);
            message.errorFrom(err as Error, t('bench.suite.loadFailed'));
          }
        }
        return false;
      } finally {
        // seq-гард защищает данные; loading гасим всегда, чтобы перезагрузка,
        // проигравшая инвалидацией (poll-тик/cancel), не оставляла вечный спиннер
        if (mountedRef.current) setLoading(false);
      }
    },
    [suiteId, t],
  );

  useEffect(() => {
    setSuite(null);
    setNotFound(false);
    setLoadFailed(false);
    void reload();
  }, [reload]);

  useEffect(() => {
    if (!isLive(suite)) return;
    const timer = setInterval(() => {
      void reload({ silent: true });
    }, POLL_INTERVAL_MS);
    return () => clearInterval(timer);
  }, [suite, reload]);

  const cellMap = useMemo(() => {
    const map = new Map<string, CellDto>();
    for (const cell of suite?.cells ?? []) map.set(`${cell.variantKey} ${cell.taskId}`, cell);
    return map;
  }, [suite]);

  const cancel = useCallback(async (): Promise<void> => {
    if (!suiteId) return;
    // инвалидируем летящие poll'ы, чтобы RUNNING из устаревшего ответа не затёр CANCELLED
    const seq = ++seqRef.current;
    try {
      const data = await cancelSuite(suiteId);
      if (seq === seqRef.current && mountedRef.current) setSuite(data);
      message.success(t('bench.suite.cancelToast'));
    } catch (err) {
      message.errorFrom(err as Error, t('bench.suite.loadFailed'));
    }
  }, [suiteId, t]);

  const rerun = useCallback(
    async (cellId: string): Promise<void> => {
      if (!suiteId) return;
      try {
        await rerunCell(suiteId, cellId);
        message.success(t('bench.cell.rerunToast'));
        await reload({ silent: true });
      } catch (err) {
        message.errorFrom(err as Error, t('bench.suite.loadFailed'));
      }
    },
    [suiteId, reload, t],
  );

  const rerunJudge = useCallback(
    async (cellId: string): Promise<void> => {
      if (!suiteId) return;
      try {
        await rerunCellJudge(suiteId, cellId);
        message.success(t('bench.cell.rerunJudgeToast'));
        await reload({ silent: true });
      } catch (err) {
        message.errorFrom(err as Error, t('bench.suite.loadFailed'));
      }
    },
    [suiteId, reload, t],
  );

  // массовый перезапуск судей (строка внимания ⚖): последовательно — каждый под локом сьюта
  const rerunJudgesBulk = useCallback(
    async (cellIds: string[]): Promise<void> => {
      if (!suiteId || cellIds.length === 0) return;
      let ok = 0;
      let failedCount = 0;
      for (const cellId of cellIds) {
        try {
          await rerunCellJudge(suiteId, cellId);
          ok++;
        } catch {
          failedCount++;
        }
      }
      if (ok > 0) message.success(t('bench.suite.rerunJudgesBulkToast', { n: ok }));
      if (failedCount > 0) message.error(t('bench.suite.rerunJudgesBulkFailToast', { n: failedCount }));
      await reload({ silent: true });
    },
    [suiteId, reload, t],
  );

  const override = useCallback(
    async (cellId: string, payload: OverridePayload): Promise<CellDto | null> => {
      if (!suiteId) return null;
      const feedbackToken = saveFeedback.begin();
      try {
        const cell = await overrideCellMetric(suiteId, cellId, payload);
        saveFeedback.clear();
        await reload({ silent: true });
        return cell;
      } catch (err) {
        saveFeedback.fail(feedbackToken, err);
        message.errorFrom(err as Error, t('bench.cell.overrideError'));
        return null;
      }
    },
    [suiteId, reload, saveFeedback, t],
  );

  const exportAs = useCallback(
    async (format: ExportFormat): Promise<void> => {
      const feedbackToken = saveFeedback.begin();
      if (!suiteId) return;
      try {
        const blob = await exportSuite(suiteId, format);
        const ext = format.endsWith('csv') ? 'csv' : 'json';
        const url = URL.createObjectURL(blob);
        const a = document.createElement('a');
        a.href = url;
        a.download = `suite-${suiteId}.${ext}`;
        a.click();
        URL.revokeObjectURL(url);
        saveFeedback.clear();
      } catch (err) {
        const status = (err as { status?: number } | null)?.status;
        if (status === 400 || status === 501) {
          message.info(t('bench.suite.exportNotReady'));
        } else {
          saveFeedback.fail(feedbackToken, err);
          message.errorFrom(err as Error, t('bench.suite.loadFailed'));
        }
      }
    },
    [suiteId, t, saveFeedback],
  );

  return {
    suite,
    loading,
    loadFailed,
    notFound,
    cellMap,
    reload,
    cancel,
    rerun,
    rerunJudge,
    rerunJudgesBulk,
    override,
    exportAs,
    /** Персистентная обратная связь override/export (тост + summary). */
    saveFeedback,
  };
}
