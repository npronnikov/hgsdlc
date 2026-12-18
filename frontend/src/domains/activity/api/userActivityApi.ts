/**
 * Журнал действий пользователей: страница журнала, сводка, выгрузка
 * и включение записи типов.
 * Единственное место в домене, где ходят в сеть.
 */
import { apiRequest, apiRequestBlobResponse } from '@shared/index';
import { buildActivityQuery } from '../model';
import type { ActivityCategoryKey, ActivityCategorySettings, ActivityFilters, ActivityPage, UserActivitySummary } from '../model';

export const ACTIVITY_PAGE_SIZE = 50;

export interface ListUserActivityOptions {
  cursor?: string | null;
  limit?: number;
  signal?: AbortSignal;
}

export function listUserActivity(filters: ActivityFilters, options: ListUserActivityOptions = {}): Promise<ActivityPage> {
  const params = buildActivityQuery(filters, options.cursor ?? null, options.limit ?? ACTIVITY_PAGE_SIZE);
  const query = params.toString();
  return apiRequest<ActivityPage>(`/user-activity${query ? `?${query}` : ''}`, { signal: options.signal });
}

export function fetchUserActivitySummary(signal?: AbortSignal): Promise<UserActivitySummary> {
  return apiRequest<UserActivitySummary>('/user-activity/summary', { signal });
}

/** Результат выгрузки: файл и то, что о нём говорит сервер в заголовках ответа. */
export interface CsvExport {
  blob: Blob;
  /** строк в файле; неизвестно у сервера, который не шлёт заголовок X-Export-Rows */
  rows?: number;
  /** файл обрезан до предела выгрузки; неизвестно у сервера, который не шлёт заголовок X-Export-Truncated */
  truncated?: boolean;
}

/** Значение заголовка выгрузки; отсутствующий и пустой заголовок — «неизвестно». */
function exportHeader(response: Response, name: string): string | undefined {
  const value = response.headers.get(name);
  return value === null || value.trim() === '' ? undefined : value.trim();
}

export async function exportUserActivityCsv(filters: ActivityFilters): Promise<CsvExport> {
  const params = buildActivityQuery(filters, null);
  const query = params.toString();
  const response = await apiRequestBlobResponse(`/user-activity/export${query ? `?${query}` : ''}`);
  const rows = exportHeader(response, 'X-Export-Rows');
  const truncated = exportHeader(response, 'X-Export-Truncated');
  return {
    blob: await response.blob(),
    rows: rows && /^\d+$/.test(rows) ? Number(rows) : undefined,
    truncated: truncated === undefined ? undefined : /^(true|1)$/i.test(truncated),
  };
}

/** Включение типа журнала — тот же маршрут, которым пользуется раздел настроек журнала. */
export function updateUserActivityCategory(
  category: ActivityCategoryKey,
  patch: { enabled: boolean },
): Promise<ActivityCategorySettings> {
  return apiRequest<ActivityCategorySettings>(`/settings/user-activity/${encodeURIComponent(category)}`, {
    method: 'PATCH',
    body: patch,
  });
}
