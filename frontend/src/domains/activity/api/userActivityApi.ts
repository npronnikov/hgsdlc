/**
 * Журнал действий пользователей: страница журнала, сводка и выгрузка.
 * Единственное место в домене, где ходят в сеть.
 */
import { apiRequest, apiRequestBlob } from '@shared/index';
import { buildActivityQuery } from '../model';
import type { ActivityFilters, ActivityPage, UserActivitySummary } from '../model';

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

export function exportUserActivityCsv(filters: ActivityFilters): Promise<Blob> {
  const params = buildActivityQuery(filters, null);
  const query = params.toString();
  return apiRequestBlob(`/user-activity/export${query ? `?${query}` : ''}`);
}
