/**
 * useRunPolling — порт frontend/src/hooks/useRunPolling.js (70 строк).
 *
 * В frontend2 shared/useRunPolling — это generic-поллинг заглушка, не возвращающая
 * run-данные. Здесь инлайн-порт v1-контракта: загрузка run/nodes/gates + адаптивный
 * интервал (2s для активных прогонов, 10s для завершённых).
 *
 * Контракт 1:1 с v1. Возвращает { run, nodeExecutions, gates, isActive, loading,
 * error, refresh }.
 */

import { useCallback, useEffect, useRef, useState } from 'react';
import { apiRequest, ACTIVE_RUN_STATUSES } from '@shared/index';

const ACTIVE_STATUSES = ACTIVE_RUN_STATUSES as readonly string[];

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
  const intervalRef = useRef<ReturnType<typeof setTimeout> | null>(null);

  const load = useCallback(async (): Promise<RunLike | null> => {
    if (!runId) return null;
    try {
      const [runData, nodesData, gatesData] = await Promise.all([
        apiRequest<RunLike>(`/runs/${runId}`),
        apiRequest<NodeExecutionLike[]>(`/runs/${runId}/nodes`),
        apiRequest<GateLike[]>(`/runs/${runId}/gates`),
      ]);
      setRun(runData);
      setNodeExecutions(nodesData || []);
      setGates(gatesData || []);
      setError(null);
      return runData;
    } catch (err) {
      setError((err as Error).message);
      return null;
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

  useEffect(() => {
    if (!runId) return;
    let cancelled = false;

    const tick = async () => {
      const runData = await load();
      if (cancelled) return;
      const isActive = runData && ACTIVE_STATUSES.includes(String(runData.status || ''));
      const delay = isActive ? 2000 : 10000;
      if (intervalRef.current) clearTimeout(intervalRef.current);
      intervalRef.current = setTimeout(tick, delay);
    };

    setLoading(true);
    tick().finally(() => {
      if (!cancelled) setLoading(false);
    });

    return () => {
      cancelled = true;
      if (intervalRef.current) clearTimeout(intervalRef.current);
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [runId, load]);

  const isActive = run ? ACTIVE_STATUSES.includes(String(run.status || '')) : false;

  return { run, nodeExecutions, gates, isActive, loading, error, refresh };
}
