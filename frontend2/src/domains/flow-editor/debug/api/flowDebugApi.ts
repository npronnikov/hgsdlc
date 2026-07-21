/**
 * API-слой debug'а flow: loadDebugRuns, startDebugRun (POST + idempotency),
 * saveFlow (POST + idempotency, делегирует в editor/api/flowApi по контракту),
 * applyVersionToDraft (загружает source + draft, затем POST /flows/:id/save
 * с publish=false — идемпотентен), publishDraft (POST /flows/:id/save с
 * publish=true/release — идемпотентен). Плюс run-management (retryRun/stopRun/
 * recoverRun) — это не flow-POST, но живут рядом для одной точки apiRequest.
 *
 * В UI/hooks — НЕТ apiRequest напрямую (только отсюда и из editor/api/flowApi).
 *
 * Порт сетевых вызовов из FlowDebugger.jsx: loadFlow/loadDebugRuns/runDraft/
 * publishDraft/applyVersionToDraft/retryRun/stopRun/recoverRun/refreshDebugRuns.
 */

import { apiRequest, withIdempotencyKey, fetchProjectsLookup } from '@shared/index';
import { buildEnvObject } from '@shared/lib/envVariables';
import { fetchFlowVersion, saveFlow as editorSaveFlow, type FlowApiResponse, type FlowVersionApiEntry } from '../../editor/api/flowApi';

/** GET /projects — список проектов для Select. */
export interface DebugProjectEntry {
  id: string;
  name: string;
}

/** GET /projects — обёртка над @shared/api/lookups для useFlowDebugger.
 *  Caller (loadFlowData в useFlowDebugger) уже обрабатывает пустой массив через
 *  `projectsData || []`, поэтому array-guard не дублируем — оставляем тонкий pass-through. */
export function listProjectsForDebug(): Promise<DebugProjectEntry[]> {
  return fetchProjectsLookup<DebugProjectEntry>();
}

/** GET /runs/debug — элемент списка runs. */
export interface DebugRunEntry {
  run_id: string;
  status?: string;
  started_at?: string | null;
  finished_at?: string | null;
  created_at?: string;
  project_id?: string;
}

/** Аргументы запуска debug-run. */
export interface StartDebugRunArgs {
  projectId: string;
  flowCanonicalName: string;
  featureRequest: string;
  publishMode: string;
  workBranch?: string;
  envValues?: Record<string, string>;
}

/** Создать debug-run (POST /runs + Idempotency-Key). */
export async function startDebugRun(args: StartDebugRunArgs): Promise<{ run_id: string }> {
  const normalizedPublishMode = (args.publishMode || 'local').trim().toLowerCase();
  const trimmedWorkBranch = (args.workBranch || '').trim();
  const resolvedWorkBranch = trimmedWorkBranch || `debug/${Date.now()}`;
  return apiRequest<{ run_id: string }>('/runs', {
    method: 'POST',
    headers: withIdempotencyKey(),
    body: JSON.stringify({
      project_id: args.projectId,
      flow_canonical_name: args.flowCanonicalName,
      feature_request: args.featureRequest.trim(),
      launch_source: 'run_console',
      ai_session_mode: 'isolated_attempt_sessions',
      publish_mode: normalizedPublishMode,
      pr_commit_strategy: normalizedPublishMode === 'pr' ? 'squash' : undefined,
      work_branch: resolvedWorkBranch,
      gate_mode: 'require_all_gates',
      debug_mode: true,
      env: buildEnvObject(args.envValues || {}),
    }),
  });
}

/** Загрузить список debug-runs (GET /runs/debug?canonicalName=...&limit=50). */
export async function loadDebugRuns(canonicalName: string | null): Promise<DebugRunEntry[]> {
  if (!canonicalName) {
    return [];
  }
  const data = await apiRequest<DebugRunEntry[]>(
    `/runs/debug?canonicalName=${encodeURIComponent(canonicalName)}&limit=50`,
  );
  return data || [];
}

/** Применить published-версию как новый draft-контент (POST /flows/:id/save, publish=false). */
export async function applyVersionToDraft(
  flowId: string,
  sourceVersion: string,
  draftVersion: string,
): Promise<FlowApiResponse> {
  const [sourceFlow, draftFlow] = await Promise.all([
    fetchFlowVersion(flowId, sourceVersion),
    fetchFlowVersion(flowId, draftVersion),
  ]);
  return editorSaveFlow(flowId, {
    flow_id: draftFlow.flow_id || '',
    flow_yaml: sourceFlow.flow_yaml || '',
    coding_agent: sourceFlow.coding_agent || draftFlow.coding_agent,
    team_code: sourceFlow.team_code ?? draftFlow.team_code,
    platform_code: sourceFlow.platform_code || draftFlow.platform_code,
    tags: sourceFlow.tags ?? draftFlow.tags ?? [],
    flow_kind: sourceFlow.flow_kind || draftFlow.flow_kind,
    risk_level: sourceFlow.risk_level ?? draftFlow.risk_level,
    scope: sourceFlow.scope || draftFlow.scope,
    lifecycle_status: sourceFlow.lifecycle_status || draftFlow.lifecycle_status,
    forked_from: sourceFlow.forked_from ?? draftFlow.forked_from,
    source_ref: sourceFlow.source_ref ?? draftFlow.source_ref,
    source_path: sourceFlow.source_path ?? draftFlow.source_path,
    resource_version: draftFlow.resource_version,
    publish: false,
  });
}

/** Опубликовать draft (POST /flows/:id/save, publish=true, optional release). Идемпотентна. */
export async function publishDraft(
  flowId: string,
  draftVersion: string,
  release: boolean,
): Promise<FlowApiResponse> {
  const draftFlow = await fetchFlowVersion(flowId, draftVersion);
  return editorSaveFlow(flowId, {
    flow_id: draftFlow.flow_id || '',
    flow_yaml: draftFlow.flow_yaml || '',
    coding_agent: draftFlow.coding_agent,
    platform_code: draftFlow.platform_code,
    scope: draftFlow.scope,
    flow_kind: draftFlow.flow_kind,
    team_code: draftFlow.team_code,
    tags: draftFlow.tags || [],
    risk_level: draftFlow.risk_level,
    lifecycle_status: draftFlow.lifecycle_status,
    forked_from: draftFlow.forked_from,
    source_ref: draftFlow.source_ref,
    source_path: draftFlow.source_path,
    resource_version: draftFlow.resource_version,
    publish: true,
    release,
    base_version: draftFlow.version,
  });
}

/**
 * Сохранить draft yaml через save-endpoint. Локальный wrapper, используется
 * DraftYamlEditor. Идемпотентна (POST + Idempotency-Key).
 *
 * Здесь намеренно отдельный POST-вызов (не делегирует в editorSaveFlow),
 * потому что DraftYamlEditor пишет в body именно те поля, что пришли из
 * GET /flows/:id/versions/:version (включая полные `flow_yaml`), без
 * какого-либо merge с source-версией. Контракт 1:1 с v1.
 */
export async function saveFlow(flowId: string, body: Record<string, unknown>): Promise<FlowApiResponse> {
  return apiRequest<FlowApiResponse>(`/flows/${flowId}/save`, {
    method: 'POST',
    headers: withIdempotencyKey(),
    body: JSON.stringify(body),
  });
}

/** POST /runs/:runId/retry — повторить неудачный узел. */
export async function retryRun(runId: string): Promise<void> {
  await apiRequest<void>(`/runs/${runId}/retry`, { method: 'POST' });
}

/** POST /runs/:runId/cancel — остановить активный run. */
export async function stopRun(runId: string): Promise<void> {
  await apiRequest<void>(`/runs/${runId}/cancel`, { method: 'POST' });
}

/** POST /runs/:runId/recover — восстановить crashed run. */
export async function recoverRun(runId: string): Promise<void> {
  await apiRequest<void>(`/runs/${runId}/recover`, { method: 'POST' });
}

/** Re-export for callers that want the same vocabulary across debug + editor. */
export type { FlowApiResponse, FlowVersionApiEntry };
