/**
 * API-граница кластера schedule. Все apiRequest — здесь; в ui/hooks их нет (R5).
 * Порт 1:1 из frontend/src/api/schedules.js + GET /projects|/flows|/settings/runtime из Schedule.jsx.
 *
 * Эндпоинты:
 *   - GET  /projects                                  — список активных проектов
 *   - GET  /flows                                     — список flow'ов
 *   - GET  /settings/runtime                          — runtime coding agent (фильтрация flows)
 *   - GET  /flows/:id                                 — детали flow'а (env-vars parsing)
 *   - GET  /run-schedules[?projectId=...]             — список расписаний
 *   - POST /run-schedules                             — создать (idempotency)
 *   - PATCH /run-schedules/:id                        — обновить (idempotency)
 *   - POST /run-schedules/:id/pause|/resume|/trigger  — действия
 *   - DELETE /run-schedules/:id                       — удалить
 */

import { apiRequest, withIdempotencyKey, fetchProjectsLookup, fetchFlowsLookup, fetchFlowDetailsLookup, fetchRuntimeSettingsLookup } from '@shared/index';
import { buildRepositoryLaunchPayload } from '@domains/project/pipeline';
import { buildEnvObject } from '@shared/lib/envVariables';
import type { PipelineFlow, PipelineProject } from '@domains/project/pipeline';
import type { ScheduleRecord, SchedulePayload, RepositoryAliasMapping } from '../model/types';

// ───────── GET (общие ресурсы — делегируют к @shared/api/lookups) ─────────
// Контракты (return type, .catch для runtime-settings) сохранены дословно.

export function fetchProjects(): Promise<PipelineProject[]> {
  return fetchProjectsLookup<PipelineProject>();
}

export function fetchFlows(): Promise<PipelineFlow[]> {
  return fetchFlowsLookup<PipelineFlow>();
}

export function fetchFlowDetails(flowId: string): Promise<PipelineFlow> {
  return fetchFlowDetailsLookup<PipelineFlow>(flowId);
}

export function fetchRuntimeSettings<T = unknown>(): Promise<T | null> {
  return fetchRuntimeSettingsLookup<T>().catch(() => null);
}

// ───────── GET /run-schedules ─────────

export function listSchedules(projectId?: string | null): Promise<ScheduleRecord[]> {
  const suffix = projectId ? `?projectId=${encodeURIComponent(projectId)}` : '';
  return apiRequest<ScheduleRecord[]>(`/run-schedules${suffix}`);
}

// ───────── POST/PATCH/DELETE ─────────

/** Фильтр overrides только по выбранным alias'ам. Порт из Schedule.jsx:111. */
function buildRepositoryBranchOverrides(
  overrides: Record<string, string> | undefined,
  selectedAliases: string[] | undefined,
): Record<string, unknown> {
  const selected = new Set(Array.isArray(selectedAliases) ? selectedAliases : []);
  const result = Object.fromEntries(
    Object.entries(overrides || {})
      .map(([alias, branch]) => [String(alias || '').trim(), String(branch || '').trim()])
      .filter(([alias, branch]) => alias && branch && selected.has(alias)),
  );
  return Object.keys(result).length > 0 ? { repository_branch_overrides: result } : {};
}

export interface CreateScheduleArgs {
  values: SchedulePayload;
  flowDetails: PipelineFlow | null;
  project: PipelineProject | null | undefined;
  repositoryAliasMapping: RepositoryAliasMapping;
}

/** POST /run-schedules — создать расписание. Порт из Schedule.jsx:427-451. */
export async function createSchedule(args: CreateScheduleArgs): Promise<ScheduleRecord> {
  const { values, flowDetails, project, repositoryAliasMapping } = args;
  const repositoryPayload = buildRepositoryLaunchPayload({
    flow: flowDetails,
    project,
    aliases: values.repository_aliases,
    repositoryAliasMapping,
    flowRepositoryAlias: values.flow_repository_alias,
  });
  const payload: SchedulePayload = {
    project_id: values.project_id,
    target_branch: values.target_branch,
    flow_canonical_name: values.flow_canonical_name,
    feature_request: values.feature_request,
    ai_session_mode: 'isolated_attempt_sessions',
    publish_mode: values.publish_mode,
    gate_mode: values.gate_mode,
    work_branch: values.work_branch?.trim() || undefined,
    pr_commit_strategy:
      values.publish_mode === 'pr' ? values.pr_commit_strategy || 'squash' : undefined,
    env: buildEnvObject(values.env || {}),
    debug_mode: Boolean(values.debug_mode),
    cron_expr: values.cron_expr,
    timezone: values.timezone,
    overlap_strategy: values.overlap_strategy,
    ...repositoryPayload,
    ...buildRepositoryBranchOverrides(
      values.repository_branch_overrides,
      values.repository_aliases,
    ),
  };
  return apiRequest<ScheduleRecord>('/run-schedules', {
    method: 'POST',
    headers: withIdempotencyKey(),
    body: JSON.stringify(payload),
  });
}

export interface UpdateScheduleArgs extends CreateScheduleArgs {
  id: string;
}

/** PATCH /run-schedules/:id — обновить расписание. Порт из Schedule.jsx:446. */
export async function updateSchedule(args: UpdateScheduleArgs): Promise<ScheduleRecord> {
  const { id, ...rest } = args;
  // Тело собирается той же логикой, что и для create.
  const body = await buildScheduleBody(rest);
  return apiRequest<ScheduleRecord>(`/run-schedules/${id}`, {
    method: 'PATCH',
    headers: withIdempotencyKey(),
    body: JSON.stringify(body),
  });
}

async function buildScheduleBody(args: CreateScheduleArgs): Promise<SchedulePayload> {
  const { values, flowDetails, project, repositoryAliasMapping } = args;
  const repositoryPayload = buildRepositoryLaunchPayload({
    flow: flowDetails,
    project,
    aliases: values.repository_aliases,
    repositoryAliasMapping,
    flowRepositoryAlias: values.flow_repository_alias,
  });
  return {
    project_id: values.project_id,
    target_branch: values.target_branch,
    flow_canonical_name: values.flow_canonical_name,
    feature_request: values.feature_request,
    ai_session_mode: 'isolated_attempt_sessions',
    publish_mode: values.publish_mode,
    gate_mode: values.gate_mode,
    work_branch: values.work_branch?.trim() || undefined,
    pr_commit_strategy:
      values.publish_mode === 'pr' ? values.pr_commit_strategy || 'squash' : undefined,
    env: buildEnvObject(values.env || {}),
    debug_mode: Boolean(values.debug_mode),
    cron_expr: values.cron_expr,
    timezone: values.timezone,
    overlap_strategy: values.overlap_strategy,
    ...repositoryPayload,
    ...buildRepositoryBranchOverrides(
      values.repository_branch_overrides,
      values.repository_aliases,
    ),
  };
}

/** POST /run-schedules/:id/pause. */
export function pauseSchedule(id: string): Promise<void> {
  return apiRequest<void>(`/run-schedules/${id}/pause`, {
    method: 'POST',
    headers: withIdempotencyKey(),
  });
}

/** POST /run-schedules/:id/resume. */
export function resumeSchedule(id: string): Promise<void> {
  return apiRequest<void>(`/run-schedules/${id}/resume`, {
    method: 'POST',
    headers: withIdempotencyKey(),
  });
}

/** POST /run-schedules/:id/trigger. */
export function triggerSchedule(id: string): Promise<void> {
  return apiRequest<void>(`/run-schedules/${id}/trigger`, {
    method: 'POST',
    headers: withIdempotencyKey(),
  });
}

/** DELETE /run-schedules/:id. */
export function deleteSchedule(id: string): Promise<void> {
  return apiRequest<void>(`/run-schedules/${id}`, {
    method: 'DELETE',
  });
}
