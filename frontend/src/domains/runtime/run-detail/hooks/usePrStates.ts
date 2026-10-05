/**
 * usePrStates — поллинг живого состояния PR-группы рана (GET /runs/<id>/pr-states).
 * Питает живой статус PR в репо-строках вкладки «Публикация»
 * (merged/closed/unavailable из git-хоста, статус рана awaiting_merge).
 *
 * Сам цикл опроса делегируется в общий планировщик @shared/useRunPolling
 * (рекурсивный setTimeout, pause на скрытой вкладке, abort предыдущего тика).
 * Ручного refresh планировщик не даёт — тянем ту же load() с гвардом последнего
 * runId против stale-ответа чужого рана (образец — hooks/useRunPolling).
 */

import { useCallback, useEffect, useRef, useState } from 'react';
import { useRunPolling as useRunScheduler } from '@shared/index';
import type { RunPrStateLike } from '../model/types';
import { fetchPrStates } from '../api';

export interface UsePrStatesArgs {
  runId?: string | null;
  enabled: boolean;
  intervalMs?: number;
}

export interface UsePrStatesResult {
  prStates: RunPrStateLike[];
  refresh: () => Promise<void>;
}

export function usePrStates({ runId, enabled, intervalMs = 15000 }: UsePrStatesArgs): UsePrStatesResult {
  const [prStates, setPrStates] = useState<RunPrStateLike[]>([]);
  // Последний runId: пока висит fetch предыдущего рана (тик планировщика или ручной
  // refresh), смена выбора не должна дать ему записать чужие merged/closed по
  // совпавшему alias в репо-строки нового рана.
  const latestRunIdRef = useRef<string | null | undefined>(runId);
  latestRunIdRef.current = runId;

  const load = useCallback(async (signal?: AbortSignal): Promise<void> => {
    if (!runId) {
      return;
    }
    try {
      const states = await fetchPrStates(runId, signal);
      if (latestRunIdRef.current !== runId) {
        return;
      }
      setPrStates(Array.isArray(states) ? (states as RunPrStateLike[]) : []);
    } catch (err) {
      // AbortError — отмена гонки (смена runId / скрыли вкладку / новый тик), не ошибка
      if ((err as Error)?.name === 'AbortError' || latestRunIdRef.current !== runId) {
        return;
      }
      // недоступность состояния — не ошибка приложения: строки покажут unavailable
      setPrStates((previous) => previous.map((state) => ({ ...state, unavailable: true })));
    }
  }, [runId]);

  // Поллинг выключен (ран не в awaiting_merge) — живые бейджи гасим, как в прежнем цикле.
  useEffect(() => {
    if (!enabled) {
      setPrStates([]);
    }
  }, [enabled]);

  useRunScheduler(
    (signal) => load(signal),
    [runId],
    { intervalMs, enabled: enabled && Boolean(runId) },
  );

  return { prStates, refresh: () => load() };
}
