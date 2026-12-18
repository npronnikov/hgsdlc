/**
 * useRunPolling — порт frontend/src/hooks/useRunPolling.js (70 строк).
 *
 * В frontend shared/useRunPolling — это generic-планировщик опроса. Здесь
 * специализированная реализация v1-контракта: загрузка run/nodes + адаптивный
 * интервал (2s для активных прогонов, 10s для завершённых). Сам цикл опроса
 * делегируется в @shared/useRunPolling — это закрывает три бага v1-цикла:
 *   1) race — ответ от предыдущего тика мог прийти позже свежего и перезаписать его;
 *   2) нет pause на скрытой вкладке — setInterval тикал в фоне («90 запросов/мин»);
 *   3) нет abort — запросы не отменялись при размонтировании/смене runId.
 *
 * Возвращает { run, nodeExecutions, isActive, loading, error, refresh }. Гейт берётся
 * из run.current_gate (отдельный /gates-запрос не нужен); на терминальном статусе
 * планировщик выключается — refresh() после retry или смена runId перезапускают его.
 */

import { useCallback, useEffect, useRef, useState } from 'react';
import { apiRequest, isRunActive, useRunPolling as useRunScheduler } from '@shared/index';
import type { NodeExecutionLike, RunLike } from '../model/types';
import { useRunEventFeed } from '@shared/lib/useRunEventFeed';
import type { RunProjection } from '@shared/lib/runEventFeed';
import { attemptDetailsChanged, mergeAttemptProjections, mergeRunProjection, runDetailChanged } from '@shared/lib/runEventProjection';

const ACTIVE_POLL_MS = 2000;
const IDLE_POLL_MS = 10000;

export interface UseRunPollingResult {
  run: RunLike | null;
  nodeExecutions: NodeExecutionLike[];
  isActive: boolean;
  loading: boolean;
  error: string | null;
  refresh: () => Promise<void>;
}

export function useRunPolling(runId: string | null): UseRunPollingResult {
  const [run, setRun] = useState<RunLike | null>(null);
  const [nodeExecutions, setNodeExecutions] = useState<NodeExecutionLike[]>([]);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const stream = useRunEventFeed(runId ? { runIds: [runId] } : null);
  const streamRef = useRef(stream);
  streamRef.current = stream;
  const observed = useRef<RunProjection>();
  const targeted = useRef<{ run?: AbortController; nodes?: AbortController }>({});

  // Адаптивный интервал: 2s для активного прогона, 10s для завершённого.
  // Обновляется load'ом после получения runData; читается функцией intervalMs планировщика.
  const isActiveRef = useRef(false);
  // Первичная загрузка после смены runId: держим спиннер до первого завершённого тика.
  const initialDoneRef = useRef(false);
  // Эпоха: пока висит refresh() предыдущего runId, смена выбора не должна дать ему
  // записать чужие данные (и снять loading нового рана).
  const latestRunIdRef = useRef<string | null>(runId);
  latestRunIdRef.current = runId;
  const requestSequence = useRef(0);
  const committed = useRef({ run: 0, nodes: 0 });

  const load = useCallback(async (signal?: AbortSignal, target: 'all' | 'run' | 'nodes' = 'all'): Promise<RunLike | null> => {
    if (!runId) return null;
    let aborted = false;
    const request = ++requestSequence.current;
    const scope = streamRef.current.scopeKey;
    const invalidated = streamRef.current.invalidated;
    try {
      const [runData, nodesData] = await Promise.all([
        target !== 'nodes' ? apiRequest<RunLike>(`/runs/${runId}`, signal ? { signal } : undefined) : Promise.resolve(undefined),
        target !== 'run' ? apiRequest<NodeExecutionLike[]>(`/runs/${runId}/nodes`, signal ? { signal } : undefined) : Promise.resolve(undefined),
      ]);
      if (latestRunIdRef.current !== runId || signal?.aborted || streamRef.current.scopeKey !== scope
          || (streamRef.current.invalidated && !invalidated)) {
        aborted = true;
        return null;
      }
      const feed = streamRef.current;
      const projection = feed.ready ? feed.runs.find((item) => item.runId === runId) : undefined;
      if (feed.ready && !projection) {
        setRun(null);
        setNodeExecutions([]);
        isActiveRef.current = false;
        return null;
      }
      if (target !== 'nodes' && request >= committed.current.run) {
        committed.current.run = request;
        const nextRun = projection ? mergeRunProjection<RunLike>(runData, projection) : runData ?? null;
        setRun(nextRun);
        isActiveRef.current = Boolean(nextRun && isRunActive(String(nextRun.status || '')));
      }
      if (target !== 'run' && request >= committed.current.nodes) {
        committed.current.nodes = request;
        setNodeExecutions(projection ? mergeAttemptProjections(nodesData || [], projection) : nodesData || []);
      }
      setError(null);
      return runData ?? null;
    } catch (err) {
      // AbortError — это отмена гонки (смена runId / скрыли вкладку / новый тик), не ошибка:
      // не пишем в setError и не трогаем флаги первичной загрузки.
      if ((err as Error)?.name === 'AbortError' || latestRunIdRef.current !== runId || signal?.aborted
          || streamRef.current.scopeKey !== scope || (streamRef.current.invalidated && !invalidated)) {
        aborted = true;
        return null;
      }
      setError((err as Error).message);
      return null;
    } finally {
      // Снять первичный спиннер только при нормальном завершении. На abort пропускаем —
      // иначе висящий запрос предыдущего runId снял бы loading раньше, чем загрузится новый.
      if (!aborted && !initialDoneRef.current) {
        initialDoneRef.current = true;
        setLoading(false);
      }
    }
  }, [runId]);

  const refresh = useCallback(async () => {
    setLoading(true);
    try {
      await load();
    } finally {
      if (latestRunIdRef.current === runId) {
        setLoading(false);
      }
    }
  }, [load, runId]);

  // При смене runId — сбросить данные/флаги и показать спиннер до первого тика (как в v1).
  // Сброс run в null также переворачивает enabled планировщика ниже — опрос нового рана
  // стартует даже если предыдущий был терминальным (планировщик уже успел выключиться).
  useEffect(() => {
    latestRunIdRef.current = runId;
    initialDoneRef.current = false;
    isActiveRef.current = false;
    setRun(null);
    setNodeExecutions([]);
    if (!runId) {
      setLoading(false);
      return;
    }
    setLoading(true);
    observed.current = undefined;
    committed.current = { run: requestSequence.current, nodes: requestSequence.current };
    return () => { targeted.current.run?.abort(); targeted.current.nodes?.abort(); targeted.current = {}; };
  }, [runId, stream.scopeKey]);

  useEffect(() => {
    if (stream.invalidated) {
      targeted.current.run?.abort();
      targeted.current.nodes?.abort();
      setRun(null);
      setNodeExecutions([]);
      observed.current = undefined;
      isActiveRef.current = false;
      return;
    }
    if (!stream.ready || !runId) return;
    const projection = stream.runs.find((item) => item.runId === runId);
    if (!projection) {
      setRun(null);
      setNodeExecutions([]);
      setLoading(false);
      isActiveRef.current = false;
      return;
    }
    const previous = observed.current;
    observed.current = projection;
    setRun((current) => mergeRunProjection<RunLike>(current, projection));
    setNodeExecutions((current) => mergeAttemptProjections(current, projection));
    setError(null);
    isActiveRef.current = isRunActive(projection.status.toLowerCase());
    const refresh = (target: 'run' | 'nodes') => {
      targeted.current[target]?.abort();
      const controller = new AbortController();
      targeted.current[target] = controller;
      void load(controller.signal, target);
    };
    if (runDetailChanged(previous, projection)) refresh('run');
    if (attemptDetailsChanged(previous, projection)) refresh('nodes');
  }, [stream.invalidated, stream.ready, stream.runs, runId, load]);

  const isActive = run ? isRunActive(String(run.status || '')) : false;

  // Единый планировщик: рекурсивный setTimeout, abort предыдущего тика (race),
  // pause на скрытой вкладке, реальная отмена запроса через AbortSignal.
  // На терминальном статусе enabled=false — опрос останавливается (образец useRunDetail);
  // перезапуск — переворот enabled (смена runId, refresh() после retry).
  useRunScheduler(
    async (signal) => {
      await load(signal);
    },
    [runId, stream.scopeKey],
    {
      intervalMs: () => (isActiveRef.current ? ACTIVE_POLL_MS : IDLE_POLL_MS),
      enabled: Boolean(runId) && (stream.ready || isActive || !run),
      repeat: !stream.ready,
    },
  );

  return { run, nodeExecutions, isActive, loading, error, refresh };
}
