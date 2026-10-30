/**
 * Транспорты run-эндпоинтов, общие для фич домена runtime:
 *   - retryPublish/recoverRun/failure snapshots — run-console/api + run-detail/api (дубль возник
 *     из параллельного порта v1 RunDetailView.jsx + NodeDetailPanel.jsx);
 *   - postRun — единственный дом POST /runs (run-launch/api + flow-debug/api),
 *     Idempotency-Key обязателен;
 *   - fetchPrStates — GET живого состояния PR-группы (run-detail, статус awaiting_merge).
 */
import { apiRequest, withIdempotencyKey } from '@shared/index';

/** POST /runs — старт прогона. Идемпотентен (Idempotency-Key обязателен). */
export function postRun(body: Record<string, unknown>): Promise<{ run_id: string }> {
  return apiRequest<{ run_id: string }>('/runs', {
    method: 'POST',
    headers: withIdempotencyKey(),
    body: JSON.stringify(body),
  });
}

/** Повтор публикации (когда run.status === 'publish_failed'). */
export function retryPublish(runId: string): Promise<unknown> {
  return apiRequest<unknown>(`/runs/${runId}/publish/retry`, { method: 'POST' });
}

export interface FailureSnapshotRepositoryResult {
  alias: string;
  snapshot_sha: string | null;
  remote_sha: string | null;
  push_status: 'pending' | 'pushed' | 'failed' | 'unverified' | null;
  error_code: string | null;
}

export interface FailureSnapshotResult {
  operation_id: string;
  branch: string;
  status: 'pending' | 'succeeded' | 'partial' | 'failed';
  repositories: FailureSnapshotRepositoryResult[];
}

export function createFailureSnapshot(runId: string, requestKey: string): Promise<FailureSnapshotResult> {
  return apiRequest<FailureSnapshotResult>(`/runs/${runId}/failure-snapshots`, {
    method: 'POST',
    headers: { 'Idempotency-Key': requestKey },
  });
}

export function fetchLatestFailureSnapshot(runId: string): Promise<FailureSnapshotResult | null> {
  return apiRequest<FailureSnapshotResult | null>(`/runs/${runId}/failure-snapshots/latest`);
}

export function fetchFailureSnapshotByRequest(
  runId: string, requestKey: string,
): Promise<FailureSnapshotResult | null> {
  return apiRequest<FailureSnapshotResult | null>(
    `/runs/${runId}/failure-snapshots/by-request/${encodeURIComponent(requestKey)}`,
  );
}

export function retryFailureSnapshotPush(runId: string, operationId: string): Promise<FailureSnapshotResult> {
  return apiRequest<FailureSnapshotResult>(
    `/runs/${runId}/failure-snapshots/${operationId}/retry-push`, { method: 'POST' },
  );
}

/** Восстановление после crashed. */
export function recoverRun(runId: string): Promise<unknown> {
  return apiRequest<unknown>(`/runs/${runId}/recover`, { method: 'POST' });
}

/** Живое состояние PR-группы рана (merged/closed/merge SHA из SCM).
 *  signal — опциональная отмена (планировщик @shared/useRunPolling гасит висящий
 *  запрос при смене runId/размонтировании). */
export function fetchPrStates(runId: string, signal?: AbortSignal): Promise<unknown[]> {
  return apiRequest<unknown[]>(`/runs/${runId}/pr-states`, signal ? { signal } : undefined);
}
