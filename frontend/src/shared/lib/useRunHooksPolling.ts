import { useEffect, useState } from 'react';
import { apiRequest } from '@shared/api/request';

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
    if (!runId) {
      setOutboundRecords([]);
      return undefined;
    }
    if (!enabled) {
      return undefined;
    }
    let active = true;
    const loadHooks = async (): Promise<void> => {
      setLoading(true);
      try {
        const outboundData = await apiRequest<TRecord[]>(`/runs/${runId}/outbound-records`)
          .catch(() => [] as TRecord[]);
        if (!active) return;
        setOutboundRecords(Array.isArray(outboundData) ? outboundData : []);
      } finally {
        if (active) setLoading(false);
      }
    };
    loadHooks();
    if (!poll) {
      return () => {
        active = false;
      };
    }
    const timer = setInterval(loadHooks, intervalMs);
    return () => {
      active = false;
      clearInterval(timer);
    };
  }, [runId, enabled, poll, intervalMs]);

  return { outboundRecords, loading };
}
