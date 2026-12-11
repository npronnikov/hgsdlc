/**
 * useUserActivity — журнал действий: страница событий (курсорная пагинация), сводка,
 * фильтры, пресеты и выгрузка CSV.
 *
 * Граница ui→api: хук ходит только через api/. Запрос дебаунсится 250 мс и
 * отменяется при смене фильтров; устаревшие ответы отбрасываются по номеру запроса.
 */
import { useCallback, useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { message } from '@shared/index';
import { exportUserActivityCsv, fetchUserActivitySummary, listUserActivity } from '../api';
import {
  mergeActivityEvents,
  presetFilters,
  type ActivityFilters,
  type ActivityPreset,
  type UserActivityEvent,
  type UserActivitySummary,
} from '../model';

const DEBOUNCE_MS = 250;
const CSV_FILE_NAME = 'user-activity.csv';

export interface UseUserActivityResult {
  // data
  events: UserActivityEvent[];
  summary: UserActivitySummary | null;
  loading: boolean;
  loadingMore: boolean;
  exporting: boolean;
  hasMore: boolean;
  error: string | null;
  // filters
  filters: ActivityFilters;
  setFilters: (next: ActivityFilters | ((prev: ActivityFilters) => ActivityFilters)) => void;
  applyPreset: (preset: ActivityPreset | null) => void;
  // actions
  resetFilters: () => void;
  reload: () => void;
  loadMore: () => void;
  exportCsv: () => Promise<boolean>;
}

export function useUserActivity(): UseUserActivityResult {
  const { t } = useTranslation();
  const [filters, setFiltersState] = useState<ActivityFilters>({});
  const [events, setEvents] = useState<UserActivityEvent[]>([]);
  const [nextCursor, setNextCursor] = useState<string | null>(null);
  const [summary, setSummary] = useState<UserActivitySummary | null>(null);
  const [loading, setLoading] = useState(true);
  const [loadingMore, setLoadingMore] = useState(false);
  const [exporting, setExporting] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [reloadToken, setReloadToken] = useState(0);
  const latestRequest = useRef(0);

  const requestKey = JSON.stringify(filters);

  useEffect(() => {
    const controller = new AbortController();
    const requestId = ++latestRequest.current;
    setLoading(true);
    const timer = window.setTimeout(() => {
      void (async () => {
        try {
          const page = await listUserActivity(filters, { signal: controller.signal });
          if (requestId !== latestRequest.current) return;
          setEvents(page.items);
          setNextCursor(page.next_cursor);
          setError(null);
        } catch {
          if (controller.signal.aborted || requestId !== latestRequest.current) return;
          setEvents([]);
          setNextCursor(null);
          setError(t('activity.errorLoad'));
        } finally {
          if (requestId === latestRequest.current) setLoading(false);
        }
      })();
    }, DEBOUNCE_MS);
    return () => {
      controller.abort();
      window.clearTimeout(timer);
    };
    // filters сериализован в requestKey: эффект зависит от значений, а не от ссылки на объект
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [requestKey, reloadToken]);

  useEffect(() => {
    const controller = new AbortController();
    void fetchUserActivitySummary(controller.signal)
      .then((data) => { if (!controller.signal.aborted) setSummary(data); })
      .catch(() => { if (!controller.signal.aborted) setSummary(null); });
    return () => controller.abort();
  }, [reloadToken]);

  const setFilters = useCallback((next: ActivityFilters | ((prev: ActivityFilters) => ActivityFilters)) => {
    setFiltersState((prev) => (typeof next === 'function' ? next(prev) : next));
  }, []);

  // пресет задаёт набор фильтров целиком, поэтому его снятие просто очищает их —
  // иначе «снять галочку» оставляло бы фильтры пресета на месте
  const applyPreset = useCallback((preset: ActivityPreset | null) => {
    setFiltersState(preset ? presetFilters(preset) : {});
  }, []);

  const resetFilters = useCallback(() => setFiltersState({}), []);

  const reload = useCallback(() => setReloadToken((token) => token + 1), []);

  const loadMore = useCallback(() => {
    if (!nextCursor || loadingMore) return;
    const requestId = ++latestRequest.current;
    setLoadingMore(true);
    void listUserActivity(filters, { cursor: nextCursor })
      .then((page) => {
        if (requestId !== latestRequest.current) return;
        setEvents((prev) => mergeActivityEvents(prev, page.items, true));
        setNextCursor(page.next_cursor);
      })
      .catch((err: unknown) => { message.errorFrom(err, t('activity.errorLoad')); })
      .finally(() => { if (requestId === latestRequest.current) setLoadingMore(false); });
  }, [nextCursor, loadingMore, filters, t]);

  const exportCsv = useCallback(async (): Promise<boolean> => {
    setExporting(true);
    try {
      const blob = await exportUserActivityCsv(filters);
      const url = URL.createObjectURL(blob);
      const link = document.createElement('a');
      link.href = url;
      link.download = CSV_FILE_NAME;
      document.body.appendChild(link);
      link.click();
      link.remove();
      URL.revokeObjectURL(url);
      message.success(t('activity.exportDone'));
      // выгрузка сама попадает в журнал — обновляем список и сводку
      setReloadToken((token) => token + 1);
      return true;
    } catch (err) {
      message.errorFrom(err, t('activity.errorExport'));
      return false;
    } finally {
      setExporting(false);
    }
  }, [filters, t]);

  return {
    events,
    summary,
    loading,
    loadingMore,
    exporting,
    hasMore: Boolean(nextCursor),
    error,
    filters,
    setFilters,
    applyPreset,
    resetFilters,
    reload,
    loadMore,
    exportCsv,
  };
}
