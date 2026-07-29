/**
 * useRunPolling — порт frontend/src/hooks/useRunPolling.js (70 строк).
 *
 * В frontend2 shared/useRunPolling — это generic-планировщик опроса. Здесь
 * специализированная реализация v1-контракта: загрузка run/nodes/gates + адаптивный
 * интервал (2s для активных прогонов, 10s для завершённых). Сам цикл опроса
 * делегируется в @shared/useRunPolling — это закрывает три бага v1-цикла:
 *   1) race — ответ от предыдущего тика мог прийти позже свежего и перезаписать его;
 *   2) нет pause на скрытой вкладке — setInterval тикал в фоне («90 запросов/мин»);
 *   3) нет abort — запросы не отменялись при размонтировании/смене runId.
 *
 * Контракт 1:1 с v1. Возвращает { run, nodeExecutions, gates, isActive, loading,
 * error, refresh }.
 */

import { useCallback, useEffect, useRef, useState } from 'react';
import { apiRequest, ACTIVE_RUN_STATUSES, useRunPolling as useRunScheduler } from '@shared/index';

const ACTIVE_STATUSES = ACTIVE_RUN_STATUSES as readonly string[];
const ACTIVE_POLL_MS = 2000;
const IDLE_POLL_MS = 10000;

export interface RunLike {
  run_id?: string;
  status?: string;
  error_code?: string;
  project_id?: string;
  feature_request?: string;
  started_at?: string;
  finished_at?: string;
  publish_status?: string | null;
  publish_mode?: string | null;
  publish_error_step?: string | null;
  error_message?: string | null;
  current_node_id?: string;
  flow_canonical_name?: string;
  target_branch?: string;
  work_branch?: string;
  acp_process_status?: string;
  acp_process_command?: string;
  acp_process_pid?: string | number;
  pr_commit_strategy?: string;
  repositories?: Array<Record<string, unknown>>;
  flow_snapshot?: { nodes?: Array<Record<string, unknown>>; start_node_id?: string } | null;
  current_gate?: { gate_id?: string; payload?: Record<string, unknown> } | null;
  retryable_node_error_codes?: unknown[];
  [key: string]: unknown;
}

export interface NodeExecutionLike {
  node_execution_id?: string;
  node_id?: string;
  started_at?: string;
  finished_at?: string;
  status?: string;
  attempt_no?: number;
  error_code?: string;
  error_message?: string;
  effective_model?: string;
  requested_model?: string;
  token_usage?: Record<string, unknown>;
  step_summary_json?: unknown;
  node_kind?: string;
}

export interface GateLike {
  gate_id?: string;
  [key: string]: unknown;
}

export interface UseRunPollingResult {
  run: RunLike | null;
  nodeExecutions: NodeExecutionLike[];
  gates: GateLike[];
  isActive: boolean;
  loading: boolean;
  error: string | null;
  refresh: () => Promise<void>;
}

export function useRunPolling(runId: string | null): UseRunPollingResult {
  const [run, setRun] = useState<RunLike | null>(null);
  const [nodeExecutions, setNodeExecutions] = useState<NodeExecutionLike[]>([]);
  const [gates, setGates] = useState<GateLike[]>([]);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);

  // Адаптивный интервал: 2s для активного прогона, 10s для завершённого.
  // Обновляется load'ом после получения runData; читается функцией intervalMs планировщика.
  const isActiveRef = useRef(false);
  // Первичная загрузка после смены runId: держим спиннер до первого завершённого тика.
  const initialDoneRef = useRef(false);

  const load = useCallback(async (signal?: AbortSignal): Promise<RunLike | null> => {
    if (!runId) return null;
    let aborted = false;
    try {
      const [runData, nodesData, gatesData] = await Promise.all([
        apiRequest<RunLike>(`/runs/${runId}`, signal ? { signal } : undefined),
        apiRequest<NodeExecutionLike[]>(`/runs/${runId}/nodes`, signal ? { signal } : undefined),
        apiRequest<GateLike[]>(`/runs/${runId}/gates`, signal ? { signal } : undefined),
      ]);
      setRun(runData);
      setNodeExecutions(nodesData || []);
      setGates(gatesData || []);
      setError(null);
      isActiveRef.current = runData ? ACTIVE_STATUSES.includes(String(runData.status || '')) : false;
      return runData;
    } catch (err) {
      // AbortError — это отмена гонки (смена runId / скрыли вкладку / новый тик), не ошибка:
      // не пишем в setError и не трогаем флаги первичной загрузки.
      if ((err as Error)?.name === 'AbortError') {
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
      setLoading(false);
    }
  }, [load]);

  // При смене runId — сбросить флаги и показать спиннер до первого тика (как в v1).
  useEffect(() => {
    initialDoneRef.current = false;
    isActiveRef.current = false;
    if (!runId) {
      setLoading(false);
      return;
    }
    setLoading(true);
  }, [runId]);

  // Единый планировщик: рекурсивный setTimeout, abort предыдущего тика (race),
  // pause на скрытой вкладке, реальная отмена запроса через AbortSignal.
  useRunScheduler(
    async (signal) => {
      await load(signal);
    },
    [runId],
    {
      intervalMs: () => (isActiveRef.current ? ACTIVE_POLL_MS : IDLE_POLL_MS),
      enabled: Boolean(runId),
    },
  );

  const isActive = run ? ACTIVE_STATUSES.includes(String(run.status || '')) : false;

  return { run, nodeExecutions, gates, isActive, loading, error, refresh };
}
