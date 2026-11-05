/**
 * Api-граница бенчмарк-v2 (BUILD_PLAN §5, префикс /api/benchmark). POST-мутации —
 * под Idempotency-Key (@shared/api/idempotency); экспорт — Blob вне конверта.
 * Селекты мастера (флоу/модели) — существующие каталог-эндпоинты, не здесь.
 */

import { apiRequest, apiRequestBlob, withIdempotencyKey } from '@shared/index';
import type {
  BenchProject,
  CellDto,
  ExportFormat,
  OverridePayload,
  ReferenceFiles,
  SuiteCreatePayload,
  SuiteDetails,
  SuiteListParams,
  SuiteRow,
  TaskDto,
} from '../model/types';

/** GET /benchmark/suites?status&projectId — реестр (фильтры серверные). */
export function listSuites(params: SuiteListParams = {}): Promise<SuiteRow[]> {
  const query = new URLSearchParams();
  if (params.status) query.set('status', params.status);
  if (params.projectId) query.set('projectId', params.projectId);
  const suffix = query.toString() ? `?${query.toString()}` : '';
  return apiRequest<SuiteRow[]>(`/benchmark/suites${suffix}`);
}

/** GET /benchmark/suites/{id} — деталь: варианты + задачи + клетки. */
export function getSuite(id: string): Promise<SuiteDetails> {
  return apiRequest<SuiteDetails>(`/benchmark/suites/${encodeURIComponent(id)}`);
}

/** POST /benchmark/suites — создать эксперимент; 201 + suite DTO, планировщик стартует. */
export function createSuite(payload: SuiteCreatePayload): Promise<SuiteDetails> {
  return apiRequest<SuiteDetails>('/benchmark/suites', {
    method: 'POST',
    headers: withIdempotencyKey(),
    body: JSON.stringify(payload),
  });
}

/** POST /benchmark/suites/{id}/cancel — отмена; запущенные клетки дорабатывают. */
export function cancelSuite(id: string): Promise<SuiteDetails> {
  return apiRequest<SuiteDetails>(`/benchmark/suites/${encodeURIComponent(id)}/cancel`, {
    method: 'POST',
    headers: withIdempotencyKey(),
  });
}

/** POST …/cells/{cellId}/rerun — attempt+1, latest-wins → клетка в очереди. */
export function rerunCell(suiteId: string, cellId: string): Promise<CellDto> {
  return apiRequest<CellDto>(`/benchmark/suites/${encodeURIComponent(suiteId)}/cells/${encodeURIComponent(cellId)}/rerun`, {
    method: 'POST',
    headers: withIdempotencyKey(),
  });
}

/** POST …/cells/{cellId}/judge/rerun — сброс кэша судьи, прогон заново. */
export function rerunCellJudge(suiteId: string, cellId: string): Promise<CellDto> {
  return apiRequest<CellDto>(`/benchmark/suites/${encodeURIComponent(suiteId)}/cells/${encodeURIComponent(cellId)}/judge/rerun`, {
    method: 'POST',
    headers: withIdempotencyKey(),
  });
}

/** POST …/cells/{cellId}/override — мутация записи judgeOut (human, пересчёт agg). */
export function overrideCellMetric(suiteId: string, cellId: string, payload: OverridePayload): Promise<CellDto> {
  return apiRequest<CellDto>(`/benchmark/suites/${encodeURIComponent(suiteId)}/cells/${encodeURIComponent(cellId)}/override`, {
    method: 'POST',
    headers: withIdempotencyKey(),
    body: JSON.stringify(payload),
  });
}

/** GET /benchmark/projects — проекты с проиндексированными задачами. */
export function listBenchProjects(): Promise<BenchProject[]> {
  return apiRequest<BenchProject[]>('/benchmark/projects');
}

/** GET /benchmark/projects/{id}/tasks — каталог задач проекта. */
export function listProjectTasks(projectId: string): Promise<TaskDto[]> {
  return apiRequest<TaskDto[]>(`/benchmark/projects/${encodeURIComponent(projectId)}/tasks`);
}

/** GET /benchmark/projects/{id}/tasks/{taskId}/reference — файлы эталона задачи. */
export function getTaskReference(projectId: string, taskId: string): Promise<ReferenceFiles> {
  return apiRequest<ReferenceFiles>(
    `/benchmark/projects/${encodeURIComponent(projectId)}/tasks/${encodeURIComponent(taskId)}/reference`,
  );
}

/** GET /benchmark/projects/{id}/tasks-dir — текущий каталог задач (путь ФС, только роли бенчмарка). */
export function getProjectTasksDir(projectId: string): Promise<{ benchTasksDir: string | null }> {
  return apiRequest<{ benchTasksDir: string | null }>(
    `/benchmark/projects/${encodeURIComponent(projectId)}/tasks-dir`,
  );
}

/** Safe-ошибка одной задачи в отчёте индексации (O03). */
export interface BenchIndexError {
  taskKey?: string;
  code?: string;
  message?: string;
  violations?: unknown;
}

/** Отчёт переиндексации каталога задач (O03). */
export interface BenchIndexReport {
  status?: string;
  scanned?: number;
  indexed?: number;
  skipped?: number;
  errors?: BenchIndexError[];
}

/**
 * PUT /benchmark/projects/{id}/tasks-dir?include_report=true — каталог задач
 * проекта; после установки — переиндексация с отчётом (O03). null — старый
 * backend ответил 204 без тела (отчёт недоступен).
 */
export function updateProjectTasksDir(
  projectId: string,
  benchTasksDir: string,
): Promise<{ benchTasksDir: string | null; indexReport: BenchIndexReport | null } | null> {
  return apiRequest<{ benchTasksDir: string | null; indexReport: BenchIndexReport | null } | null>(
    `/benchmark/projects/${encodeURIComponent(projectId)}/tasks-dir?include_report=true`,
    {
      method: 'PUT',
      body: JSON.stringify({ benchTasksDir }),
    },
  );
}

/** GET /benchmark/suites/{id}/export?format=… — выгрузка (byte[] минует конверт). */
export function exportSuite(id: string, format: ExportFormat): Promise<Blob> {
  return apiRequestBlob(`/benchmark/suites/${encodeURIComponent(id)}/export?format=${format}`);
}
