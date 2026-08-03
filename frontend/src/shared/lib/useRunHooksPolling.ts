import { useEffect, useState } from 'react';
import { apiRequest } from '@shared/api/request';

/**
 * Перенос frontend/src/hooks/useRunHooksPolling.js. Опрос inbound-hooks /
 * outbound-records для прогона. Гейтится двумя флагами (enabled/poll). Контракт 1:1.
 */
export interface RunHooksPollingOptions {
  enabled?: boolean;
  poll?: boolean;
  intervalMs?: number;
}

export interface RunHooksPollingResult<THook, TRecord> {
  inboundHooks: THook[];
  outboundRecords: TRecord[];
  loading: boolean;
}

export function useRunHooksPolling<THook = unknown, TRecord = unknown>(
  runId: string | null | undefined,
  { enabled = true, poll = true, intervalMs = 5000 }: RunHooksPollingOptions = {},
): RunHooksPollingResult<THook, TRecord> {
  const [inboundHooks, setInboundHooks] = useState<THook[]>([]);
  const [outboundRecords, setOutboundRecords] = useState<TRecord[]>([]);
  const [loading, setLoading] = useState(false);

  useEffect(() => {
    if (!runId) {
      setInboundHooks([]);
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
        const [inboundData, outboundData] = await Promise.all([
          apiRequest<THook[]>(`/runs/${runId}/inbound-hooks`).catch(() => [] as THook[]),
          apiRequest<TRecord[]>(`/runs/${runId}/outbound-records`).catch(() => [] as TRecord[]),
        ]);
        if (!active) return;
        setInboundHooks(Array.isArray(inboundData) ? inboundData : []);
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

  return { inboundHooks, outboundRecords, loading };
}
