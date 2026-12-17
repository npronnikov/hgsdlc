import { useEffect, useState } from 'react';
import { apiRequest } from '@shared/api/request';
import { useRunPolling } from './useRunPolling';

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
  { enabled = true, poll = true, intervalMs = 5000 }: RunHooksPollingOptions = {},
): RunHooksPollingResult<TRecord> {
  const [outboundRecords, setOutboundRecords] = useState<TRecord[]>([]);
  const [loading, setLoading] = useState(false);

  useEffect(() => {
    setOutboundRecords([]);
  }, [runId]);
  useEffect(() => {
    if (!runId || !enabled) setLoading(false);
  }, [runId, enabled]);

  useRunPolling(async (signal) => {
    if (!runId) return;
    setLoading(true);
    try {
      const data = await apiRequest<TRecord[]>(`/runs/${runId}/outbound-records`, { signal })
        .catch(() => [] as TRecord[]);
      if (!signal.aborted) setOutboundRecords(Array.isArray(data) ? data : []);
    } finally {
      if (!signal.aborted) setLoading(false);
    }
  }, [runId, poll], { enabled: enabled && Boolean(runId), repeat: poll, intervalMs });

  return { outboundRecords, loading };
}
