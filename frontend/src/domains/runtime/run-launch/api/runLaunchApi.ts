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
 *   - POST /runs (idempotency)            — старт прогона
 */

import { apiRequest, fetchProjectsLookup, fetchFlowsLookup, fetchFlowDetailsLookup, fetchRuntimeSettingsLookup } from '@shared/index';
import { buildRepositoryBranchOverrides, postRun } from '@domains/runtime/lib';
import { buildRepositoryLaunchPayload } from '@domains/project/pipeline';
import { buildEnvObject } from '@shared/lib/envVariables';
import type { PipelineFlow, PipelineProject } from '@domains/project/pipeline';
import type {
  RunLaunchFormValues,
  RunLaunchParams,
  RepositoryAliasMapping,
  RunModelPreflightResponse,
  ModelCatalogConfirmation,
  UnavailableModelNode,
  McpRefIssue,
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
  debugMode = false,
): Promise<RunModelPreflightResponse> {
  return apiRequest<RunModelPreflightResponse>('/runs/model-preflight', {
    method: 'POST',
    body: JSON.stringify({
      project_id: projectId,
      flow_canonical_name: flowCanonicalName,
      selected_model: selectedModel,
      debug_mode: debugMode,
    }),
    signal,
  });
}

export function preflightMcpRefs(
  projectId: string,
  flowCanonicalName: string,
  signal: AbortSignal,
  debugMode = false,
): Promise<McpRefIssue[]> {
  return apiRequest<McpRefIssue[]>('/runs/mcp-preflight', {
    method: 'POST',
    body: JSON.stringify({
      project_id: projectId,
      flow_canonical_name: flowCanonicalName,
      debug_mode: debugMode,
    }),
    signal,
  });
}

// ───────── POST ─────────

/** File → base64 без data-URL префикса (FileReader.readAsDataURL → split(',')[1]). */
export function fileToBase64(file: File | Blob): Promise<string> {
  return new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => resolve(String(reader.result).split(',')[1] || '');
    reader.onerror = () => reject(reader.error);
    reader.readAsDataURL(file);
  });
}

export interface ExternalGatePreflightAdapter {
  id: string;
  display_name: string;
  referenced_env_keys?: string[];
  parameter_locations?: ('body' | 'header' | 'query')[];
}

export interface ExternalGatePreflightNode {
  node_id: string;
  adapter_type: string;
  status: 'ok' | 'choice_required' | 'missing';
  active_adapters: ExternalGatePreflightAdapter[];
}

/** GET /runs/external-gate-preflight — late binding внешних гейтов выбранного флоу. */
export function fetchExternalGatePreflight(
  projectId: string | null,
  flowCanonicalName: string,
  signal: AbortSignal,
  debugMode = false,
): Promise<ExternalGatePreflightNode[]> {
  return apiRequest<ExternalGatePreflightNode[]>(
    `/runs/external-gate-preflight?flow_canonical_name=${encodeURIComponent(flowCanonicalName)}`
      + (projectId ? `&project_id=${encodeURIComponent(projectId)}` : '')
      + (debugMode ? '&debug_mode=true' : ''),
    { signal },
  );
}

export interface RunLaunchSubmission {
  requestKey: string;
  body?: string;
}

export interface CreateRunArgs {
  values: RunLaunchFormValues;
  selectedFlowCanonical: string | null;
  launchFlow: PipelineFlow | null;
  project: PipelineProject | null | undefined;
  aliasMapping: RepositoryAliasMapping;
  confirmModelReplacements?: boolean;
  confirmedModelReplacements?: UnavailableModelNode[];
  modelCatalogConfirmation?: ModelCatalogConfirmation;
}

/**
 * POST /runs (idempotency) — старт прогона. Порт дословный из createRun (RunLaunch.jsx:270).
 * Возвращает { run_id }.
 */
export async function createRun(args: CreateRunArgs, submission?: RunLaunchSubmission): Promise<{ run_id: string }> {
  if (submission?.body !== undefined) {
    return postRun(submission.body, submission.requestKey);
  }
  const {
    values,
    selectedFlowCanonical,
    launchFlow,
    project,
    aliasMapping,
    confirmModelReplacements,
    confirmedModelReplacements,
    modelCatalogConfirmation,
  } = args;
  const files = values.user_files || [];
  const payload = {
    project_id: values.project_id,
    flow_canonical_name: selectedFlowCanonical,
    feature_request: values.feature_request,
    launch_source: 'run_console',
    ai_session_mode: values.ai_session_mode,
    gate_mode: values.gate_mode,
    publish_mode: values.publish_mode,
    work_branch: values.work_branch?.trim() || undefined,
    env: buildEnvObject(values.env || {}),
    run_model: values.run_model,
    external_gate_bindings: values.external_gate_bindings || undefined,
    confirm_model_replacements: Boolean(confirmModelReplacements),
    confirmed_model_replacements: confirmedModelReplacements || [],
    ...(modelCatalogConfirmation && { model_catalog_confirmation: modelCatalogConfirmation }),
    ...buildRepositoryLaunchPayload({
      flow: launchFlow,
      project: project ?? null,
      aliases: values.repository_aliases,
      repositoryAliasMapping: aliasMapping,
      flowRepositoryAlias: values.flow_repository_alias,
    }),
    ...buildRepositoryBranchOverrides(values.repository_branch_overrides, values.repository_aliases),
  };
  const userFiles = await Promise.all(files.map(async (file) => ({
    name: file.name,
    content_base64: await fileToBase64(file.originFileObj ?? (file as unknown as File)),
  })));
  const body = { ...payload, user_files: userFiles };
  if (!submission) return postRun(body);

  submission.body = JSON.stringify(body);
  return postRun(submission.body, submission.requestKey);
}
