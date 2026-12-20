import { useCallback, useLayoutEffect, useState } from 'react';
import { apiRequest } from '@shared/api/request';
import { useRunSectionRefresh } from './useRunSectionRefresh';

/**
 * Перенос frontend/src/hooks/useRunHooksPolling.js. Опрос outbound-records
 * для прогона (входящие вебхуки удалены как неиспользуемая фича).
 * Гейтится двумя флагами (enabled/poll). Контракт 1:1.
 */
export interface RunHooksPollingOptions {
  enabled?: boolean;
  poll?: boolean;
  intervalMs?: number;
}

export interface RunHooksPollingResult<TRecord> {
  outboundRecords: TRecord[];
  loading: boolean;
}

export function useRunHooksPolling<TRecord = unknown>(
  runId: string | null | undefined,
  { enabled = true, poll = true, intervalMs = 15000 }: RunHooksPollingOptions = {},
): RunHooksPollingResult<TRecord> {
  const [outboundRecords, setOutboundRecords] = useState<TRecord[]>([]);
  const [loading, setLoading] = useState(false);

  const clearRead = useCallback(() => {
    setOutboundRecords([]);
    setLoading(false);
  }, []);
  useLayoutEffect(clearRead, [runId, enabled, clearRead]);

  useRunSectionRefresh(async (signal) => {
    if (!runId) return;
    setLoading(true);
    try {
      const data = await apiRequest<TRecord[]>(`/runs/${runId}/outbound-records`, { signal });
      if (!signal.aborted) setOutboundRecords(Array.isArray(data) ? data : []);
    } catch (error) {
      if (!signal.aborted) {
        setOutboundRecords([]);
        throw error;
      }
    } finally {
      if (!signal.aborted) setLoading(false);
    }
  }, {
    runId, section: 'outboundHooks', resourceKey: String(poll), enabled: enabled && Boolean(runId),
    repeat: poll, intervalMs, onInvalidate: clearRead,
  });

  return { outboundRecords, loading };
}
