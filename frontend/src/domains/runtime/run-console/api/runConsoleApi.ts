/**
 * Машинная граница api для run-console (R5): все apiRequest, которые v1 делал в
 * pages/RunConsole.jsx + components/run/RunListView.jsx + components/run/RunDetailView.jsx,
 * собраны здесь. UI/hooks зовут только эти функции.
 *
 * Источники (1:1 по URL/методу/телу):
 *   - RunListView:  /runs (page/size/фильтры), /runs/count, /runs/creators, /projects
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
 * Параметры серверного списка ранов: страница (0-based) + фильтры.
 */
export interface RunListQuery {
  page?: number;
  size?: number;
  createdBy?: string | null;
  statuses?: readonly string[] | null;
  projectId?: string | null;
  search?: string | null;
  debugMode?: boolean | null;
}

export interface RunListCountsResponse {
  count?: number;
  by_status?: Record<string, number>;
  [key: string]: unknown;
}

function runListQueryString(query: RunListQuery): string {
  const params = new URLSearchParams();
  if (query.page != null) params.set('page', String(query.page));
  if (query.size != null) params.set('size', String(query.size));
  if (query.createdBy) params.set('created_by', query.createdBy);
  if (query.statuses && query.statuses.length > 0) params.set('status', query.statuses.join(','));
  if (query.projectId) params.set('project_id', query.projectId);
  if (query.search) params.set('search', query.search);
  if (query.debugMode != null) params.set('debug_mode', String(query.debugMode));
  const encoded = params.toString();
  return encoded ? `?${encoded}` : '';
}

/**
 * Страница списка прогонов (серверная пагинация/фильтрация).
 */
export function fetchRuns(query: RunListQuery = {}, signal?: AbortSignal): Promise<unknown[]> {
  const path = `/runs${runListQueryString(query)}`;
  return signal ? apiRequest<unknown[]>(path, { signal }) : apiRequest<unknown[]>(path);
}

/**
 * Счётчики текущего фильтра: total + разбивка по статусам (карточки-сводки).
 */
export function fetchRunListCounts(query: RunListQuery = {}, signal?: AbortSignal): Promise<RunListCountsResponse> {
  const path = `/runs/count${runListQueryString(query)}`;
  return signal ? apiRequest<RunListCountsResponse>(path, { signal }) : apiRequest<RunListCountsResponse>(path);
}

/**
 * Уникальные авторы доступных ранов (опции фильтра по пользователю).
 */
export function fetchRunCreators(debugMode?: boolean, signal?: AbortSignal): Promise<string[]> {
  const path = `/runs/creators${debugMode == null ? '' : `?debug_mode=${debugMode}`}`;
  return signal ? apiRequest<string[]>(path, { signal }) : apiRequest<string[]>(path);
}

/**
 * Список проектов (для имён в списке прогонов). Используется и RunListView, и RunDetailView.
 * Делегирует к @shared/api/lookups; сохранён прежний return-тип unknown[] (caller'ы
 * useRunProjects/useRunList делают find по id+name — этого хватает, овертайпить не нужно).
 */
export function fetchProjects(signal?: AbortSignal): Promise<unknown[]> {
  return signal ? fetchProjectsLookup({ signal }) : fetchProjectsLookup();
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
export function cancelRun(runId: string): Promise<{ status: string } | undefined> {
  return apiRequest<{ status: string }>(`/runs/${runId}/cancel`, { method: 'POST' });
}

// POST /runs/{id}/publish/retry и /runs/{id}/recover — делегировано в lib/runTransports
// (общие POST-мутации с run-detail/api).
export {
  retryPublish, recoverRun, createFailureSnapshot,
} from '@domains/runtime/lib';

/**
 * Перестарт провалившегося узла (runtime сбросит workspace в чекпоинт и начнёт
 * новую попытку на той же ноде). Подтверждение пользователем делается в UI.
 */
export function retryRun(runId: string): Promise<unknown> {
  return apiRequest<unknown>(`/runs/${runId}/retry`, { method: 'POST' });
}
