/**
 * Машинная граница api для audit (R5): все apiRequest из AuditRuntime/AuditAgent/AuditReview.
 * UI зовёт только fetchRunAuditEvents. Контракт 1:1.
 */

import { apiRequest } from '@shared/api/request';

export interface AuditEvent {
  event_type?: string;
  actor_type?: string;
  actor_id?: string;
  sequence_no?: number;
  event_time?: string;
  payload?: Record<string, unknown> | null;
  [key: string]: unknown;
}

/**
 * Audit-события прогона (без фильтра по типу — фильтрация в UI). Используется
 * всеми тремя audit-страницами; pages фильтруют результат по actor_type/event_type.
 */
export function fetchRunAuditEvents(runId: string): Promise<AuditEvent[]> {
  return apiRequest<AuditEvent[]>(`/runs/${runId}/audit`);
}
