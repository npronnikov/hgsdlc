/**
 * usePrStates loads observed PR states for the visible publication panel and follows
 * changes through the shared Run feed, falling back to REST while awaiting merge.
 */

import { useCallback, useLayoutEffect, useState } from 'react';
import { useRunSectionRefresh } from '@shared/lib/useRunSectionRefresh';
import type { RunPrStateLike } from '../model/types';
import { fetchPrStates } from '../api';

export interface UsePrStatesArgs {
  runId?: string | null;
  enabled: boolean;
  repeat?: boolean;
  onReadError?: (error: unknown) => void;
  intervalMs?: number;
}

export interface UsePrStatesResult {
  prStates: RunPrStateLike[];
  refresh: () => Promise<void>;
}

export function usePrStates({ runId, enabled, onReadError, repeat = true, intervalMs = 30000 }: UsePrStatesArgs): UsePrStatesResult {
  const [prStates, setPrStates] = useState<RunPrStateLike[]>([]);
  const clearRead = useCallback(() => setPrStates([]), []);
  useLayoutEffect(clearRead, [runId, enabled, clearRead]);

  const refresh = useRunSectionRefresh(async (signal) => {
    if (!runId) {
      return;
    }
    try {
      const states = await fetchPrStates(runId, signal);
      if (signal.aborted) {
        return;
      }
      setPrStates(Array.isArray(states) ? (states as RunPrStateLike[]) : []);
    } catch (err) {
      // AbortError — отмена гонки (смена runId / скрыли вкладку / новый тик), не ошибка
      if (signal.aborted || (err as Error)?.name === 'AbortError') {
        return;
      }
      onReadError?.(err);
      // недоступность состояния — не ошибка приложения: строки покажут unavailable
      if ([401, 403].includes((err as { status?: number }).status ?? 0)) clearRead();
      else setPrStates((previous) => previous.map((state) => ({ ...state, unavailable: true })));
      throw err;
    }
  }, {
    runId, section: 'pullRequests', resourceKey: String(repeat), enabled: enabled && Boolean(runId),
    repeat, intervalMs, onInvalidate: clearRead,
  });

  return { prStates, refresh };
}
