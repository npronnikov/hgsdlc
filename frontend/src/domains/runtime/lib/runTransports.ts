/**
 * POST-транспорты run-эндпоинтов, общие для фич домена runtime:
 *   - retryPublish/recoverRun — run-console/api + run-detail/api (дубль возник
 *     из параллельного порта v1 RunDetailView.jsx + NodeDetailPanel.jsx);
 *   - postRun — единственный дом POST /runs (run-launch/api + flow-debug/api),
 *     Idempotency-Key обязателен.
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

/** Принудительная публикация работы упавшего (failed) прогона. */
export function forcePublish(runId: string): Promise<unknown> {
  return apiRequest<unknown>(`/runs/${runId}/publish/force`, { method: 'POST' });
}

/** Восстановление после crashed. */
export function recoverRun(runId: string): Promise<unknown> {
  return apiRequest<unknown>(`/runs/${runId}/recover`, { method: 'POST' });
}
