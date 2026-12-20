import { useCallback, useContext, useEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { message } from '@shared/index';
import { ACTIVE_RUN_STATUSES } from '@shared/lib/ACTIVE_RUN_STATUSES';
import { useRunEventFeed } from '@shared/lib/useRunEventFeed';
import { RunEventSessionContext } from '@shared/auth/RunEventSessionContext';
import { useRunPolling } from '@shared/lib/useRunPolling';
import { mergeRunPage } from '@shared/lib/runEventProjection';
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
  const stream = useRunEventFeed({ page, size: pageSize, createdBy: filters.createdBy,
    projectIds: filters.projectId ? [filters.projectId] : undefined, statuses, search: filters.search, debugMode: false });
  const streamRef = useRef(stream);
  streamRef.current = stream;
  const session = useContext(RunEventSessionContext);
  const authority = useRef({ session, invalidated: false, epoch: 0 });
  if (authority.current.session !== session || (stream.invalidated && !authority.current.invalidated)) {
    authority.current.epoch++;
  }
  authority.current.session = session;
  authority.current.invalidated = stream.invalidated === true;
  const ownerKey = JSON.stringify([session, authority.current.epoch]);
  const ownerKeyRef = useRef(ownerKey);
  ownerKeyRef.current = ownerKey;
  const [dataOwner, setDataOwner] = useState(ownerKey);
  const dataOwnerRef = useRef(dataOwner);
  dataOwnerRef.current = dataOwner;
  const authorized = dataOwner === ownerKey;

  const applyCounts = useCallback((counts: { total: number; byStatus: Record<string, number> }) => {
    setTotal(counts.total);
    setByStatus(Object.fromEntries(Object.entries(counts.byStatus).map(([status, count]) => [status.toLowerCase(), count])));
  }, []);

  // seq-токен: медленный ответ на устаревшие фильтры не должен перезаписывать свежий
  const seqRef = useRef(0);
  const pendingRef = useRef<AbortController | null>(null);

  const load = useCallback(async (silent = false, signal?: AbortSignal): Promise<void> => {
    if (silent && pendingRef.current) return;
    pendingRef.current?.abort();
    const request = new AbortController();
    pendingRef.current = request;
    const abort = () => request.abort();
    signal?.addEventListener('abort', abort, { once: true });
    if (signal?.aborted) abort();
    const seq = ++seqRef.current;
    const scope = stream.scopeKey;
    const requestOwner = ownerKeyRef.current;
    if (!silent) setLoading(true);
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
        fetchRuns(query, request.signal),
        fetchRunListCounts(query, request.signal),
        silent ? Promise.resolve(null) : fetchProjects(request.signal),
        silent ? Promise.resolve(null) : fetchRunCreators(false, request.signal),
      ]);
      if (request.signal.aborted || seq !== seqRef.current || streamRef.current.scopeKey !== scope
          || ownerKeyRef.current !== requestOwner) return;
      const nextRuns = (runsData as any[]) || [];
      const feed = streamRef.current;
      const nextTotal = feed.ready && feed.counts ? feed.counts.total : countsData?.count ?? 0;
      // страница вышла за диапазон (раны удалили/отфильтровали) — возвращаемся на первую
      if ((feed.ready ? feed.runs.length : nextRuns.length) === 0 && page > 0 && nextTotal > 0) {
        setPage(0);
        return;
      }
      setRuns(feed.ready ? mergeRunPage(nextRuns, feed.runs) : nextRuns);
      setDataOwner(requestOwner);
      if (feed.ready && feed.counts) applyCounts(feed.counts);
      else {
        setTotal(nextTotal);
        setByStatus(countsData?.by_status ?? {});
      }
      if (projectsData) setProjects(projectsData as any[]);
      if (creatorsData) setCreators(creatorsData);
    } catch (err) {
      if (!silent && !request.signal.aborted && seq === seqRef.current && streamRef.current.scopeKey === scope
          && ownerKeyRef.current === requestOwner) {
        message.errorFrom(err, t('runConsole.loadRunsFailed'));
      }
    } finally {
      signal?.removeEventListener('abort', abort);
      if (pendingRef.current === request) pendingRef.current = null;
      if (!silent && !request.signal.aborted && seq === seqRef.current && streamRef.current.scopeKey === scope
          && ownerKeyRef.current === requestOwner) {
        setLoading(false);
      }
    }
  }, [filters.createdBy, filters.projectId, filters.search, page, pageSize, statuses, t, stream.scopeKey, applyCounts]);

  const reload = useCallback(() => load(), [load]);

  useEffect(() => {
    setRuns([]);
    setProjects([]);
    setCreators([]);
    setTotal(0);
    setByStatus({});
  }, [session]);

  useEffect(() => {
    void reload();
    return () => {
      pendingRef.current?.abort();
      pendingRef.current = null;
    };
  }, [reload]);

  useRunPolling(async (signal, reason) => {
    if (reason !== 'initial') await load(true, signal);
  }, [load, stream.invalidated], { intervalMs: 10000, enabled: !stream.ready });

  useEffect(() => {
    if (stream.invalidated) {
      pendingRef.current?.abort();
      setRuns([]);
      setProjects([]);
      setCreators([]);
      setTotal(0);
      setByStatus({});
      setDataOwner(ownerKeyRef.current);
      void reload();
      return;
    }
    if (!stream.ready) return;
    if (!stream.runs.length && page > 0 && (stream.counts?.total ?? 0) > 0) {
      setPage(0);
      return;
    }
    const reuse = dataOwnerRef.current === ownerKeyRef.current;
    setRuns((previous) => mergeRunPage(reuse ? previous : [], stream.runs));
    setDataOwner(ownerKeyRef.current);
    if (stream.counts) applyCounts(stream.counts);
    setCreators((previous) => [...new Set([...(reuse ? previous : []), ...stream.runs.map((run) => run.createdBy).filter(Boolean)])].sort());
    setLoading(false);
  }, [stream.invalidated, stream.ready, stream.runs, stream.counts, page, applyCounts, reload]);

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
    runs: authorized ? runs : [],
    projects: authorized ? projects : [],
    creators: authorized ? creators : [],
    loading: !authorized || loading,
    reload,
    page,
    pageSize,
    total: authorized ? total : 0,
    stats: authorized ? stats : { total: 0, active: 0, waitingGate: 0, publishFailed: 0, completed: 0 },
    filters,
    applyFilters,
    onPageChange,
  };
}
