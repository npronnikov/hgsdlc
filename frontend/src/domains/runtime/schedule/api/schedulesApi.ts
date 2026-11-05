/**
 * API-граница кластера schedule. Все apiRequest — здесь; в ui/hooks их нет (R5).
 * Порт 1:1 из frontend/src/api/schedules.js + GET /projects|/flows|/settings/runtime из Schedule.jsx.
 *
 * Эндпоинты:
 *   - GET  /projects|/flows|/flows/:id|/settings/runtime — общие lookup-ресурсы,
 *     реэкспортируются из @domains/runtime/run-launch (владелец launch-form данных)
 *   - GET  /run-schedules[?projectId=...]             — список расписаний
 *   - POST /run-schedules                             — создать (idempotency)
 *   - PATCH /run-schedules/:id                        — обновить (idempotency)
 *   - POST /run-schedules/:id/pause|/resume|/trigger  — действия
 *   - DELETE /run-schedules/:id                       — удалить
 */

import { apiRequest, withIdempotencyKey } from '@shared/index';
import { buildRepositoryBranchOverrides } from '@domains/runtime/lib';
import { buildRepositoryLaunchPayload } from '@domains/project/pipeline';
import { buildEnvObject } from '@shared/lib/envVariables';
import type { PipelineFlow, PipelineProject } from '@domains/project/pipeline';
import type { ScheduleRecord, SchedulePayload, RepositoryAliasMapping } from '../model/types';

// ───────── GET (общие ресурсы) ─────────
// fetchProjects/fetchFlows/fetchFlowDetails/fetchRuntimeSettings — байт-идентичные
// обёртки run-launch/api: реэкспортируем из витрины run-launch (единый владелец).

export { fetchProjects, fetchFlows, fetchFlowDetails, fetchRuntimeSettings } from '@domains/runtime/run-launch';

export interface ScheduleGatePreflightNode {
  node_id: string;
  adapter_type: string;
  status: 'ok' | 'choice_required' | 'missing';
  active_adapters: { id: string; display_name: string }[];
}

export function fetchScheduleGatePreflight(projectId: string, flowName: string, signal?: AbortSignal) {
  return apiRequest<ScheduleGatePreflightNode[]>(
    `/runs/external-gate-preflight?project_id=${encodeURIComponent(projectId)}`
      + `&flow_canonical_name=${encodeURIComponent(flowName)}`, { signal });
}

// ───────── GET /run-schedules ─────────

export function listSchedules(projectId?: string | null): Promise<ScheduleRecord[]> {
  const suffix = projectId ? `?projectId=${encodeURIComponent(projectId)}` : '';
  return apiRequest<ScheduleRecord[]>(`/run-schedules${suffix}`);
}

// ───────── POST/PATCH/DELETE ─────────

export interface CreateScheduleArgs {
  values: SchedulePayload;
  flowDetails: PipelineFlow | null;
  project: PipelineProject | null | undefined;
  repositoryAliasMapping: RepositoryAliasMapping;
}

/** POST /run-schedules — создать расписание. Порт из Schedule.jsx:427-451. */
export async function createSchedule(args: CreateScheduleArgs): Promise<ScheduleRecord> {
  const payload: SchedulePayload = buildScheduleBody(args);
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
  const body = buildScheduleBody(rest);
  return apiRequest<ScheduleRecord>(`/run-schedules/${id}`, {
    method: 'PATCH',
    headers: withIdempotencyKey(),
    body: JSON.stringify(body),
  });
}

function buildScheduleBody(args: CreateScheduleArgs): SchedulePayload {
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
    env: buildEnvObject(values.env || {}),
    debug_mode: Boolean(values.debug_mode),
    cron_expr: values.cron_expr,
    timezone: values.timezone,
    overlap_strategy: values.overlap_strategy,
    external_gate_bindings: values.external_gate_bindings || {},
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

/**
 * POST /run-schedules/:id/trigger. HTTP 2xx означает доставленный
 * trigger_result, не подтверждённый запуск (O01): success только для
 * trigger_result.status === 'created'. Старый backend может не вернуть
 * trigger_result — вызывающий обязан обработать undefined.
 */
export function triggerSchedule(id: string): Promise<ScheduleRecord> {
  return apiRequest<ScheduleRecord>(`/run-schedules/${id}/trigger`, {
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
