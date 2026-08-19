/**
 * API-граница кластера run-launch. Все apiRequest — здесь; в ui/hooks их нет (R5).
 * Idempotency-Key идёт через @shared/api/idempotency (idempotencyHeader), не вручную.
 *
 * Порт 1:1 из frontend/src/pages/RunLaunch.jsx (4 apiRequest-вызова + Idempotency-Key в POST /runs).
 *
 * Эндпоинты:
 *   - GET /projects                       — список активных проектов
 *   - GET /flows                          — список flow'ов
 *   - GET /flows/:id                      — детали flow'а (для parsing env-vars/skills/subagents)
 *   - GET /settings/runtime               — runtime coding agent (для фильтрации flows)
 *   - GET /webhooks/outbound              — outbound hooks для селекта
 *   - POST /runs (idempotency)            — старт прогона
 */

import { apiRequest, withIdempotencyKey, fetchProjectsLookup, fetchFlowsLookup, fetchFlowDetailsLookup, fetchRuntimeSettingsLookup } from '@shared/index';
import { buildRepositoryLaunchPayload } from '@domains/project/pipeline';
import { buildEnvObject } from '@shared/lib/envVariables';
import type { PipelineFlow, PipelineProject } from '@domains/project/pipeline';
import type {
  OutboundHook,
  RunLaunchFormValues,
  RunLaunchParams,
  RepositoryAliasMapping,
  RunModelPreflightResponse,
  UnavailableModelNode,
} from '../model/types';

// ───────── GET (делегируют к @shared/api/lookups) ─────────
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

export function fetchOutboundHooks(): Promise<OutboundHook[]> {
  return apiRequest<OutboundHook[]>('/webhooks/outbound').catch(() => []);
}

/**
 * GET /runs/{runId}/launch-params — сохранённые параметры запуска прогона
 * (для префилла формы «Повторить запуск»).
 */
export function fetchRunLaunchParams(runId: string): Promise<RunLaunchParams> {
  return apiRequest<RunLaunchParams>(`/runs/${runId}/launch-params`);
}

export function preflightRunModels(
  projectId: string,
  flowCanonicalName: string,
  selectedModel: string | undefined,
  signal: AbortSignal,
): Promise<RunModelPreflightResponse> {
  return apiRequest<RunModelPreflightResponse>('/runs/model-preflight', {
    method: 'POST',
    body: JSON.stringify({
      project_id: projectId,
      flow_canonical_name: flowCanonicalName,
      selected_model: selectedModel,
    }),
    signal,
  });
}

// ───────── POST ─────────

export interface CreateRunArgs {
  values: RunLaunchFormValues;
  selectedFlowCanonical: string | null;
  launchFlow: PipelineFlow | null;
  project: PipelineProject | null | undefined;
  aliasMapping: RepositoryAliasMapping;
  confirmModelReplacements?: boolean;
  confirmedModelReplacements?: UnavailableModelNode[];
}

/**
 * POST /runs (idempotency) — старт прогона. Порт дословный из createRun (RunLaunch.jsx:270).
 * Возвращает { run_id }.
 */
export async function createRun(args: CreateRunArgs): Promise<{ run_id: string }> {
  const {
    values,
    selectedFlowCanonical,
    launchFlow,
    project,
    aliasMapping,
    confirmModelReplacements,
    confirmedModelReplacements,
  } = args;
  const response = await apiRequest<{ run_id: string }>('/runs', {
    method: 'POST',
    headers: withIdempotencyKey(),
    body: JSON.stringify({
      project_id: values.project_id,
      flow_canonical_name: selectedFlowCanonical,
      feature_request: values.feature_request,
      launch_source: 'run_console',
      ai_session_mode: values.ai_session_mode,
      gate_mode: values.gate_mode,
      publish_mode: values.publish_mode,
      work_branch: values.work_branch?.trim() || undefined,
      pr_commit_strategy:
        values.publish_mode === 'pr' ? values.pr_commit_strategy || 'squash' : undefined,
      env: buildEnvObject(values.env || {}),
      outbound_hooks: (values.outbound_hooks || []).map((hookId) => ({ hook_id: hookId })),
      run_model: values.run_model,
      confirm_model_replacements: Boolean(confirmModelReplacements),
      confirmed_model_replacements: confirmedModelReplacements || [],
      ...buildRepositoryLaunchPayload({
        flow: launchFlow,
        project: project ?? null,
        aliases: values.repository_aliases,
        repositoryAliasMapping: aliasMapping,
        flowRepositoryAlias: values.flow_repository_alias,
      }),
      ...buildRepositoryBranchOverrides(values),
    }),
  });
  return response;
}

/** Фильтр overrides только по выбранным alias'ам. */
function buildRepositoryBranchOverrides(values: RunLaunchFormValues): Record<string, unknown> {
  const selectedAliases = new Set(
    Array.isArray(values.repository_aliases) ? values.repository_aliases : [],
  );
  const overrides = Object.fromEntries(
    Object.entries(values.repository_branch_overrides || {})
      .map(([alias, branch]) => [String(alias || '').trim(), String(branch || '').trim()])
      .filter(([alias, branch]) => alias && branch && selectedAliases.has(alias)),
  );
  return Object.keys(overrides).length > 0 ? { repository_branch_overrides: overrides } : {};
}
