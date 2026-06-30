import { useEffect, useState } from 'react';
import { apiRequest } from '../api/request.js';

// Опрос inbound-hooks / outbound-records для прогона.
// Гейтится двумя флагами (см. NodeDetailPanel):
//   enabled — нужно ли вообще грузить (например, активна ли вкладка Hooks);
//   poll    — нужно ли держать интервал (например, жив ли ещё прогон).
// При enabled && !poll делается один фетч без интервала (данные завершённого
// прогона не меняются). Когда enabled=false — не грузим и не сбрасываем уже
// показанные данные. Вынесено из NodeDetailPanel (Cycle 1, perf).
export function useRunHooksPolling(runId, { enabled = true, poll = true, intervalMs = 5000 } = {}) {
  const [inboundHooks, setInboundHooks] = useState([]);
  const [outboundRecords, setOutboundRecords] = useState([]);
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
    const loadHooks = async () => {
      setLoading(true);
      try {
        const [inboundData, outboundData] = await Promise.all([
          apiRequest(`/runs/${runId}/inbound-hooks`).catch(() => []),
          apiRequest(`/runs/${runId}/outbound-records`).catch(() => []),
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
