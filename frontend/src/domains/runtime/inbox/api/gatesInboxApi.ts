/**
 * Машинная граница api для inbox (R5): все apiRequest из frontend/src/pages/GatesInbox.jsx.
 * UI/hooks зовут только эти функции. Контракт 1:1.
 */

import { apiRequest } from '@shared/api/request';
import { fetchProjectsLookup, type ProjectLookup } from '@shared/index';

/**
 * Список гейтов в очереди оператора.
 */
export function fetchGatesInbox(signal?: AbortSignal): Promise<unknown[]> {
  return apiRequest<unknown[]>('/gates/inbox', { signal, cache: 'no-store' });
}

/** Gate summaries omit the creator. Look up the exact RUN even if it is outside the latest page. */
export async function fetchGateRunCreator(runId: string, signal: AbortSignal): Promise<string | undefined> {
  const run = await apiRequest<{ run_id?: string; created_by?: string }>(
    '/runs/' + encodeURIComponent(runId), { signal, cache: 'no-store' },
  );
  return run?.run_id === runId && typeof run.created_by === 'string' && run.created_by
    ? run.created_by : undefined;
}

/**
 * Список прогонов (для enrichment гейтов run_id → project_id/status/flow_canonical_name).
 * limit=500 — дословно из v1.
 */
export function fetchGatesInboxRuns(limit = 500): Promise<unknown[]> {
  return apiRequest<unknown[]>(`/runs?limit=${limit}`);
}

/**
 * Список проектов (для enrichment гейтов project_id → name).
 * Делегирует к @shared/api/lookups; тип ужесточён с unknown[] до ProjectLookup[]
 * (consumer читает только id+name — этого достаточно).
 */
export function fetchGatesInboxProjects(): Promise<ProjectLookup[]> {
  return fetchProjectsLookup<ProjectLookup>();
}
