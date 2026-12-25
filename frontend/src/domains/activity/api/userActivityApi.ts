/**
 * Журнал действий пользователей: страница журнала, сводка, выгрузка
 * и включение записи типов.
 * Сетью домен ходит только в своём слое api: чтение журнала, экспорт и настройки журнала.
 */
import { apiRequest, apiRequestBlobResponse } from '@shared/index';
import { ACTIVITY_PAGE_SIZE, buildActivityQuery } from '../model';
import type { ActivityCategoryKey, ActivityCategorySettings, ActivityFilters, ActivityPage, UserActivityActor, UserActivityEvent, UserActivitySummary } from '../model';

export interface ListUserActivityOptions {
  /** номер страницы с нуля, как в списке запусков */
  page?: number;
  size?: number;
  signal?: AbortSignal;
}

/** Субъекты для подсказок фильтра по пользователю: столько предлагает сервер по умолчанию. */
export const USER_ACTORS_LIMIT = 20;
/** Предел длины текста поиска субъектов на сервере. */
export const USER_ACTOR_SEARCH_MAX = 200;

export function listUserActivity(filters: ActivityFilters, options: ListUserActivityOptions = {}): Promise<ActivityPage> {
  const params = buildActivityQuery(filters, options.page ?? null, options.size ?? ACTIVITY_PAGE_SIZE);
  const query = params.toString();
  return apiRequest<ActivityPage>(`/user-activity${query ? `?${query}` : ''}`, { signal: options.signal });
}

export function fetchUserActivitySummary(signal?: AbortSignal): Promise<UserActivitySummary> {
  return apiRequest<UserActivitySummary>('/user-activity/summary', { signal });
}

/** Карточка записи по номеру строки (`seq` из списка): аудитору — событие целиком, остальным — только факт записи. */
export function fetchUserActivityEvent(seq: number, signal?: AbortSignal): Promise<UserActivityEvent> {
  return apiRequest<UserActivityEvent>(`/user-activity/${seq}`, { signal });
}

/** Субъекты, не более `limit` (сервер ограничивает 50); отсутствующий или пустой `q` — недавние субъекты. */
export function searchUserActivityActors(q: string, limit = USER_ACTORS_LIMIT, signal?: AbortSignal): Promise<UserActivityActor[]> {
  const params = new URLSearchParams({ limit: String(limit) });
  const text = q.trim();
  // поиска дольше 200 знаков сервер не принимает: подсказкам хватает и начала текста
  if (text) params.set('q', text.slice(0, USER_ACTOR_SEARCH_MAX));
  return apiRequest<UserActivityActor[]>(`/user-activity/actors?${params}`, { signal });
}

/** Результат выгрузки: файл и то, что о нём говорит сервер в заголовках ответа. */
export interface CsvExport {
  blob: Blob;
  /** строк в файле; неизвестно — сервер числа строк в заголовках не шлёт: оно известно после последней строки потока */
  rows?: number;
  /**
   * файл обрезан до предела строк (`X-Export-Truncated: true`). Отсутствует — заголовка не было: обрезку
   * пределом байт сервер до потока не знает, и отсутствие заголовка — не признак полного файла
   */
  truncated?: boolean;
  /**
   * файл без контекста и данных строк (столбцы с отметкой [masked]): сервер закрыл их этому читателю
   * (`X-Export-Masked: true`). Отсутствует — заголовка не было, файл выгружен с контекстом и данными
   */
  masked?: boolean;
}

/** Значение заголовка выгрузки; отсутствующий и пустой заголовок — «неизвестно». */
function exportHeader(response: Response, name: string): string | undefined {
  const value = response.headers.get(name);
  return value === null || value.trim() === '' ? undefined : value.trim();
}

export async function exportUserActivityCsv(filters: ActivityFilters): Promise<CsvExport> {
  const params = buildActivityQuery(filters);
  const query = params.toString();
  const response = await apiRequestBlobResponse(`/user-activity/export${query ? `?${query}` : ''}`);
  const rows = exportHeader(response, 'X-Export-Rows');
  const truncated = exportHeader(response, 'X-Export-Truncated');
  const masked = exportHeader(response, 'X-Export-Masked');
  return {
    blob: await response.blob(),
    rows: rows && /^\d+$/.test(rows) ? Number(rows) : undefined,
    truncated: truncated === undefined ? undefined : /^(true|1)$/i.test(truncated),
    masked: masked === undefined ? undefined : /^(true|1)$/i.test(masked),
  };
}

/** Настройки журнала — включение и срок хранения на каждый тип; раздел настроек журнала пользуется теми же маршрутами. */
export interface UpdateUserActivityCategoryPatch {
  enabled?: boolean;
  retention_days?: number;
  [key: string]: unknown;
}

export function listUserActivitySettings(): Promise<ActivityCategorySettings[]> {
  return apiRequest<ActivityCategorySettings[]>('/settings/user-activity');
}

export function updateUserActivityCategory(
  category: ActivityCategoryKey | string,
  patch: UpdateUserActivityCategoryPatch,
): Promise<ActivityCategorySettings> {
  return apiRequest<ActivityCategorySettings>(`/settings/user-activity/${encodeURIComponent(category)}`, {
    method: 'PATCH',
    body: patch,
  });
}
