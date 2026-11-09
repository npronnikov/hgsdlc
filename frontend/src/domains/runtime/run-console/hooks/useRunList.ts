import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { message } from '@shared/index';
import { ACTIVE_RUN_STATUSES } from '@shared/lib/ACTIVE_RUN_STATUSES';
import { fetchProjects, fetchRunCreators, fetchRunListCounts, fetchRuns } from '../api';

/**
 * useRunList — серверный список прогонов для RunListView: страница + фильтры
 * (статус/проект/пользователь/поиск) уходят в GET /runs, счётчики — в /runs/count.
 * Машиная граница ui→api: единственное место, где RunListView касается сети.
 */

/* eslint-disable @typescript-eslint/no-explicit-any */
export const RUN_LIST_PAGE_SIZE = 10;
export const FAILED_GROUP_STATUSES = ['failed', 'publish_failed', 'cancelled', 'crashed'];

export interface RunListFilters {
  status: string | null;
  projectId: string | null;
  createdBy: string | null;
  search: string;
}

export interface UseRunListResult {
  runs: any[];
  projects: any[];
  creators: string[];
  loading: boolean;
  reload: () => Promise<void>;
  page: number;
  pageSize: number;
  total: number;
  stats: {
    total: number;
    active: number;
    waitingGate: number;
    publishFailed: number;
    completed: number;
  };
  filters: RunListFilters;
  applyFilters: (patch: Partial<RunListFilters>) => void;
  onPageChange: (page: number, pageSize: number) => void;
}

export interface UseRunListArgs {
  initialStatusFilter?: string | null;
  initialProjectFilter?: string | null;
  initialSearchText?: string | null;
}

function statusesForFilter(status: string | null): readonly string[] | null {
  if (status === 'active') return ACTIVE_RUN_STATUSES;
  if (status === 'failed_group') return FAILED_GROUP_STATUSES;
  return status ? [status] : null;
}

export function useRunList({
  initialStatusFilter,
  initialProjectFilter,
  initialSearchText,
}: UseRunListArgs = {}): UseRunListResult {
  const { t } = useTranslation();
  const [runs, setRuns] = useState<any[]>([]);
  const [projects, setProjects] = useState<any[]>([]);
  const [creators, setCreators] = useState<string[]>([]);
  const [total, setTotal] = useState(0);
  const [byStatus, setByStatus] = useState<Record<string, number>>({});
  const [loading, setLoading] = useState(false);
  const [page, setPage] = useState(0);
  const [pageSize, setPageSize] = useState(RUN_LIST_PAGE_SIZE);
  const [filters, setFilters] = useState<RunListFilters>({
    status: initialStatusFilter || null,
    projectId: initialProjectFilter || null,
    createdBy: null,
    search: initialSearchText || '',
  });

  const statuses = useMemo(() => statusesForFilter(filters.status), [filters.status]);

  // seq-токен: медленный ответ на устаревшие фильтры не должен перезаписывать свежий
  const seqRef = useRef(0);

  const reload = useCallback(async (): Promise<void> => {
    const seq = ++seqRef.current;
    setLoading(true);
    try {
      const query = {
        page,
        size: pageSize,
        createdBy: filters.createdBy,
        projectId: filters.projectId,
        statuses,
        search: filters.search || null,
        debugMode: false,
      };
      const [runsData, countsData, projectsData, creatorsData] = await Promise.all([
        fetchRuns(query),
        fetchRunListCounts(query),
        fetchProjects(),
        fetchRunCreators(false),
      ]);
      if (seq !== seqRef.current) return;
      const nextRuns = (runsData as any[]) || [];
      const nextTotal = countsData?.count ?? 0;
      // страница вышла за диапазон (раны удалили/отфильтровали) — возвращаемся на первую
      if (nextRuns.length === 0 && page > 0 && nextTotal > 0) {
        setPage(0);
        return;
      }
      setRuns(nextRuns);
      setTotal(nextTotal);
      setByStatus(countsData?.by_status ?? {});
      setProjects((projectsData as any[]) || []);
      setCreators((creatorsData as string[]) || []);
    } catch (err) {
      if (seq === seqRef.current) {
        message.errorFrom(err, t('runConsole.loadRunsFailed'));
      }
    } finally {
      if (seq === seqRef.current) {
        setLoading(false);
      }
    }
  }, [filters.createdBy, filters.projectId, filters.search, page, pageSize, statuses, t]);

  useEffect(() => {
    void reload();
  }, [reload]);

  const applyFilters = useCallback((patch: Partial<RunListFilters>): void => {
    setFilters((current) => ({ ...current, ...patch }));
    setPage(0);
  }, []);

  const onPageChange = useCallback((nextPage: number, nextSize: number): void => {
    setPage(nextPage - 1);
    setPageSize(nextSize);
  }, []);

  const stats = useMemo(() => {
    const active = (ACTIVE_RUN_STATUSES as readonly string[])
      .reduce((sum, status) => sum + (byStatus[status] || 0), 0);
    return {
      total,
      active,
      waitingGate: byStatus.waiting_gate || 0,
      publishFailed: byStatus.publish_failed || 0,
      completed: byStatus.completed || 0,
    };
  }, [byStatus, total]);

  return {
    runs,
    projects,
    creators,
    loading,
    reload,
    page,
    pageSize,
    total,
    stats,
    filters,
    applyFilters,
    onPageChange,
  };
}
