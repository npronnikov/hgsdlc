/**
 * Машинная граница api для run-console (R5): все apiRequest, которые v1 делал в
 * pages/RunConsole.jsx + components/run/RunListView.jsx + components/run/RunDetailView.jsx,
 * собраны здесь. UI/hooks зовут только эти функции.
 *
 * Источники (1:1 по URL/методу/телу):
 *   - RunListView:  /runs?limit=200, /projects
 *   - RunDetailView: /settings/runtime, /runs/{id}, /runs/{id}/nodes,
 *                    /runs/{id}/audit/count, /runs/{id}/cancel,
 *                    /runs/{id}/publish/retry, /runs/{id}/recover,
 *                    /runs/{id}/retry; /projects в отдельном useEffect.
 */

import { apiRequest } from '@shared/api/request';
import {
  fetchProjectsLookup,
  fetchRuntimeSettingsLookup,
  type RuntimeSettingsLookup,
} from '@shared/index';

export type RuntimeSettingsResponse = RuntimeSettingsLookup;

export interface AuditCountResponse {
  count?: number;
  [key: string]: unknown;
}

/**
 * Список прогонов для RunListView. limit=200 — дословно из v1.
 */
export function fetchRuns(limit = 200): Promise<unknown[]> {
  return apiRequest<unknown[]>(`/runs?limit=${limit}`);
}

/**
 * Список проектов (для имён в списке прогонов). Используется и RunListView, и RunDetailView.
 * Делегирует к @shared/api/lookups; сохранён прежний return-тип unknown[] (caller'ы
 * useRunProjects/useRunList делают find по id+name — этого хватает, овертайпить не нужно).
 */
export function fetchProjects(): Promise<unknown[]> {
  return fetchProjectsLookup();
}

/**
 * Глобальные настройки runtime (workspace_root). Используется в RunDetailView.
 * Делегирует к @shared/api/lookups. .catch(() => null) добавлен осмотрительно —
 * useRunDetail гоняет запрос через Promise.allSettled и сейчас не падает на reject,
 * но каноничный контракт всего runtime/ — «null при ошибке сети».
 *
 * signal пробрасывается в apiRequest для отмены гонки при опросе (см. useRunDetail).
 */
export function fetchRuntimeSettings(signal?: AbortSignal): Promise<RuntimeSettingsResponse | null> {
  return fetchRuntimeSettingsLookup<RuntimeSettingsResponse>(signal ? { signal } : undefined).catch(() => null);
}

/**
 * Один прогон по идентификатору.
 */
export function fetchRun(runId: string, signal?: AbortSignal): Promise<unknown> {
  return apiRequest<unknown>(`/runs/${runId}`, signal ? { signal } : undefined);
}

/**
 * Узлы (исполнения) прогона — для таймлайна и графа.
 */
export function fetchRunNodes(runId: string, signal?: AbortSignal): Promise<unknown[]> {
  return apiRequest<unknown[]>(`/runs/${runId}/nodes`, signal ? { signal } : undefined);
}

/**
 * Количество audit-событий прогона (для бейджа в шапке).
 */
export function fetchRunAuditCount(runId: string, signal?: AbortSignal): Promise<AuditCountResponse> {
  return apiRequest<AuditCountResponse>(`/runs/${runId}/audit/count`, signal ? { signal } : undefined);
}

/**
 * Отмена прогона. POST без тела — дословно из v1.
 */
export function cancelRun(runId: string): Promise<unknown> {
  return apiRequest<unknown>(`/runs/${runId}/cancel`, { method: 'POST' });
}

/**
 * Повтор публикации (когда run.status === 'publish_failed').
 */
export function retryPublish(runId: string): Promise<unknown> {
  return apiRequest<unknown>(`/runs/${runId}/publish/retry`, { method: 'POST' });
}

/**
 * Восстановление после crashed.
 */
export function recoverRun(runId: string): Promise<unknown> {
  return apiRequest<unknown>(`/runs/${runId}/recover`, { method: 'POST' });
}

/**
 * Перестарт провалившегося узла (runtime сбросит workspace в чекпоинт и начнёт
 * новую попытку на той же ноде). Подтверждение пользователем делается в UI.
 */
export function retryRun(runId: string): Promise<unknown> {
  return apiRequest<unknown>(`/runs/${runId}/retry`, { method: 'POST' });
}
