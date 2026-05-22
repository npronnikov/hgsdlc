/**
 * useSuites — реестр экспериментов /benchmark/suites: серверные фильтры
 * (проект/статус), проекты для селекта, poll 10с пока есть живые сюиты.
 */

import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { message } from '@shared/index';
import { listBenchProjects, listSuites } from '../api/suitesApi';
import type { BenchProject, SuiteRow, SuiteStatus } from '../model/types';

const POLL_INTERVAL_MS = 10_000;

export interface SuitesFilters {
  status: SuiteStatus | null;
  projectId: string | null;
}

const isLive = (s: SuiteRow): boolean => s.status === 'running' || s.status === 'evaluating';

export function useSuites() {
  const { t } = useTranslation();
  const [suites, setSuites] = useState<SuiteRow[]>([]);
  const [projects, setProjects] = useState<BenchProject[]>([]);
  const [loading, setLoading] = useState(true);
  const [loadFailed, setLoadFailed] = useState(false);
  const [filters, setFilters] = useState<SuitesFilters>({ status: null, projectId: null });
  const seqRef = useRef(0);
  const mountedRef = useRef(true);

  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
    };
  }, []);

  const reload = useCallback(async (opts: { silent?: boolean } = {}): Promise<boolean> => {
    const seq = ++seqRef.current;
    const { silent = false } = opts;
    if (!silent) setLoading(true);
    try {
      const [rows, projectRows] = await Promise.all([
        listSuites({ status: filters.status ?? undefined, projectId: filters.projectId ?? undefined }),
        silent ? Promise.resolve<BenchProject[] | null>(null) : listBenchProjects(),
      ]);
      if (seq !== seqRef.current || !mountedRef.current) return false;
      setSuites(rows);
      if (projectRows) setProjects(projectRows);
      setLoadFailed(false);
      return true;
    } catch (err) {
      // silent-тик молчит: фон не должен засыпать страницу тостами каждые 10с
      if (seq === seqRef.current && mountedRef.current && !silent) {
        setLoadFailed(true);
        message.errorFrom(err as Error, t('bench.registry.loadFailed'));
      }
      return false;
    } finally {
      // seq-гард защищает данные; loading гасим всегда, чтобы перезагрузка,
      // проигравшая инвалидацией poll-тика, не оставляла вечный spin-blur
      if (mountedRef.current) setLoading(false);
    }
  }, [filters.projectId, filters.status, t]);

  useEffect(() => {
    void reload();
  }, [reload]);

  const hasLive = useMemo(() => suites.some(isLive), [suites]);
  useEffect(() => {
    if (!hasLive) return;
    const timer = setInterval(() => {
      void reload({ silent: true });
    }, POLL_INTERVAL_MS);
    return () => clearInterval(timer);
  }, [hasLive, reload]);

  const applyFilters = useCallback((patch: Partial<SuitesFilters>): void => {
    setFilters((current) => ({ ...current, ...patch }));
  }, []);

  return { suites, projects, loading, loadFailed, filters, applyFilters, reload };
}
