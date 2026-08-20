/**
 * Тонкие generic-примитивы для lookup-запросов, повторяющихся в 12+ местах
 * (runtime/schedule, runtime/run-launch, runtime/run-console, project/projects,
 * benchmark, platform/settings, project/pipeline, project/users, runtime/flow-debug,
 * catalog/listings). Заменяют byte-for-byte дубли fetchProjects/fetchFlows/
 * fetchFlowDetails/fetchRuntimeSettings.
 *
 * Примитив НЕ делает array-guard и НЕ ловит ошибки — это ответственность доменных
 * обёрток (listProjects, listActiveProjects, fetchRuntimeSettings<T> в runtime/*),
 * которые сохраняют свою специфику (filter, Array.isArray, .catch), но делегируют
 * сюда сам сетевой вызов.
 *
 * Структурная типизация позволяет каждому домену передавать свой T (Project,
 * ProjectRef, PipelineProject, RuntimeSettings, RuntimeSettingsData, …) — backend
 * присылает один и тот же объект с расширяющимся набором полей.
 */

import { apiRequest } from '@shared/api/request';

/** Канонический минимальный проект (backend /projects). Все доменные Project-типы
 *  структурно совместимы с ним через index-signature. */
export interface ProjectLookup {
  id: string;
  name?: string;
  [key: string]: unknown;
}

/** Канонический минимальный flow (backend /flows). */
export interface FlowLookup {
  flow_id: string;
  canonical_name?: string;
  [key: string]: unknown;
}

/** Каноничный ответ /settings/runtime. Поля — объединение всех доменных
 *  RuntimeSettings-типов (coding_agent + workspace_root + scm_providers + index). */
export interface RuntimeSettingsLookup {
  coding_agent?: string | null;
  workspace_root?: string;
  scm_providers?: unknown[];
  [key: string]: unknown;
}

/** GET /projects. Без array-guard — доменная обёртка решает, что делать с не-массивом. */
export function fetchProjects<T = ProjectLookup>(
  options: { signal?: AbortSignal } = {},
): Promise<T[]> {
  return apiRequest<T[]>('/projects', options);
}

/** GET /flows. Без array-guard. */
export function fetchFlows<T = FlowLookup>(
  options: { signal?: AbortSignal } = {},
): Promise<T[]> {
  return apiRequest<T[]>('/flows', options);
}

/** GET /flows/:id. */
export function fetchFlowDetails<T = FlowLookup>(flowId: string): Promise<T> {
  return apiRequest<T>(`/flows/${flowId}`);
}

/** GET /settings/runtime. Без catch — доменная обёртка решает, проглатывать ли ошибку. */
export function fetchRuntimeSettings<T = RuntimeSettingsLookup>(
  options: { signal?: AbortSignal } = {},
): Promise<T> {
  return apiRequest<T>('/settings/runtime', options);
}
