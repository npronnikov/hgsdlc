/**
 * API-слой debug'а flow: loadDebugRuns, startDebugRun (POST + idempotency),
 * saveFlow (POST + idempotency, делегирует в editor/api/flowApi по контракту),
 * applyVersionToDraft (загружает source + draft, затем POST /flows/:id/save
 * с publish=false — идемпотентен), publishDraft (POST /flows/:id/save с
 * publish=true/release — идемпотентен). Run-management (retryRun/cancelRun/
 * recoverRun) и список проектов — из соседних фич домена runtime
 * (run-console/api, run-launch/api), здесь копий нет.
 *
 * В UI/hooks — НЕТ apiRequest напрямую (только отсюда и из editor/api/flowApi).
 */

import { apiRequest, idempotencyHeader } from '@shared/index';
import { buildEnvObject } from '@shared/lib/envVariables';
import { buildRepositoryBranchOverrides, postRun } from '@domains/runtime/lib';
import { fileToBase64, type ModelCatalogConfirmation } from '@domains/runtime/run-launch';
import { buildDraftSaveBody, fetchFlowVersion, saveFlow as editorSaveFlow, type FlowApiResponse, type FlowVersionApiEntry, type SaveFlowBody } from '@domains/runtime/flow-editor';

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
  envValues?: Record<string, string>;
  repositoryAliases?: string[];
  /** Маппинг flow alias → project alias; только для multirepo-драфта (effectiveMapping). */
  repositoryAliasMapping?: Record<string, string>;
  /** Репозиторий флоу; нужен только single-repo драфту при >1 выбранном репо. */
  flowRepositoryAlias?: string | null;
  repositoryBranchOverrides?: Record<string, string>;
  gateMode?: string;
  runModel?: string;
  externalGateBindings?: Record<string, string>;
  confirmedModelReplacements?: Array<{ node_id: string; configured_model: string; effective_model: string }>;
  userFiles?: Array<{ name: string; originFileObj?: Blob }>;
  expectedDraftResourceVersion?: number;
  modelCatalogConfirmation?: ModelCatalogConfirmation;
}

/**
 * Создать debug-run (POST /runs + Idempotency-Key). Сервер назначает local
 * publication и локальную рабочую ветку debug/<runId>.
 *
 * Репозитории: мультирепо-проект требует явных repository_aliases
 * (RunRepositorySelectionService); mapping шлём полным (ключи = flow aliases,
 * без дублей таргетов — иначе бэкенд validateAliasMapping отвергнет);
 * flow_repository_alias нужен single-repo флоу при мультивыборе, multirepo
 * флоу его игнорирует.
 */
export async function startDebugRun(args: StartDebugRunArgs): Promise<{ run_id: string }> {
  const repositoryAliases = (args.repositoryAliases || [])
    .map((alias) => alias.trim())
    .filter(Boolean);
  const repositoryAliasMapping = args.repositoryAliasMapping
    && Object.keys(args.repositoryAliasMapping).length > 0
    ? args.repositoryAliasMapping
    : undefined;
  const flowRepositoryAlias = String(args.flowRepositoryAlias ?? '').trim() || undefined;
  return postRun({
    project_id: args.projectId,
    flow_canonical_name: args.flowCanonicalName,
    feature_request: args.featureRequest.trim(),
    ai_session_mode: 'isolated_attempt_sessions',
    publish_mode: 'local',
    gate_mode: args.gateMode || 'require_all_gates',
    debug_mode: true,
    repository_aliases: repositoryAliases.length > 0 ? repositoryAliases : undefined,
    repository_alias_mapping: repositoryAliasMapping,
    flow_repository_alias: flowRepositoryAlias,
    ...buildRepositoryBranchOverrides(args.repositoryBranchOverrides, repositoryAliases),
    env: buildEnvObject(args.envValues || {}),
    run_model: args.runModel,
    external_gate_bindings: args.externalGateBindings,
    confirm_model_replacements: (args.confirmedModelReplacements?.length || 0) > 0,
    confirmed_model_replacements: args.confirmedModelReplacements || [],
    ...(args.modelCatalogConfirmation && { model_catalog_confirmation: args.modelCatalogConfirmation }),
    user_files: await Promise.all((args.userFiles || []).map(async (file) => {
      if (!file.originFileObj) throw new Error(`File content unavailable: ${file.name}`);
      return { name: file.name, content_base64: await fileToBase64(file.originFileObj) };
    })),
    expected_draft_resource_version: args.expectedDraftResourceVersion,
  });
}

/** Загрузить список debug-runs (GET /runs/debug?canonicalName=...&limit=50). */
export async function loadDebugRuns(canonicalName: string | null, signal?: AbortSignal): Promise<DebugRunEntry[]> {
  if (!canonicalName) {
    return [];
  }
  const path = `/runs/debug?canonicalName=${encodeURIComponent(canonicalName)}&limit=50`;
  const data = await (signal ? apiRequest<DebugRunEntry[]>(path, { signal }) : apiRequest<DebugRunEntry[]>(path));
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
  // По-полевая резолюция source→draft — микс || и ?? сохранён дословно (это и есть поведение).
  return editorSaveFlow(
    flowId,
    buildDraftSaveBody(draftFlow, {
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
      publish: false,
    }),
  );
}

/** Опубликовать draft (POST /flows/:id/save, publish=true, optional release). Идемпотентна. */
export async function publishDraft(
  flowId: string,
  draftVersion: string,
  release: boolean,
): Promise<FlowApiResponse> {
  const draftFlow = await fetchFlowVersion(flowId, draftVersion);
  return editorSaveFlow(
    flowId,
    buildDraftSaveBody(draftFlow, {
      flow_yaml: draftFlow.flow_yaml || '',
      publish: true,
      release,
      tags: draftFlow.tags || [],
    }),
  );
}

/** Сохранить draft yaml (POST /flows/:id/save). Делегирует editor/api/flowApi. Идемпотентна. */
export async function saveFlow(flowId: string, body: SaveFlowBody): Promise<FlowApiResponse> {
  return editorSaveFlow(flowId, body);
}

/** Re-export for callers that want the same vocabulary across debug + editor. */
export type { FlowApiResponse, FlowVersionApiEntry };

export interface DebugContinuationAttempt {
  node_execution_id: string;
  attempt_no: number;
  status: string;
  started_at: string | null;
  pre_attempt_sha: string | null;
  available: boolean;
  reason: string | null;
}

export interface DebugContinuationOptions {
  compatible: boolean;
  reason: string | null;
  changed_paths: string[];
  draft_resource_version: number | null;
  run_resource_version: number;
  attempts?: DebugContinuationAttempt[];
}

export interface DebugContinuationOperation {
  operation_id: string;
  checkpoint_node_execution_id: string;
  status: 'PREPARED' | 'RESTORING' | 'NEEDS_RESTORE' | 'NEEDS_DISPATCH' | 'COMMITTED';
  error: string | null;
}

export function getDebugContinuationOptions(runId: string, nodeId?: string): Promise<DebugContinuationOptions> {
  const query = nodeId ? `?node_id=${encodeURIComponent(nodeId)}` : '';
  return apiRequest<DebugContinuationOptions>(`/runs/${encodeURIComponent(runId)}/debug-continuation/options${query}`);
}

export function getCurrentDebugContinuation(runId: string): Promise<DebugContinuationOperation | null> {
  return apiRequest<DebugContinuationOperation | null>(`/runs/${encodeURIComponent(runId)}/debug-continuations/current`);
}

export function postDebugContinuation(
  runId: string, checkpointNodeExecutionId: string, draftResourceVersion: number, runResourceVersion: number,
): Promise<DebugContinuationOperation> {
  return apiRequest<DebugContinuationOperation>(`/runs/${encodeURIComponent(runId)}/debug-continuations`, {
    method: 'POST', headers: { 'Idempotency-Key': idempotencyHeader() },
    body: {
      checkpoint_node_execution_id: checkpointNodeExecutionId,
      expected_draft_resource_version: draftResourceVersion,
      expected_run_resource_version: runResourceVersion,
    },
  });
}

export function retryDebugContinuation(runId: string, operationId: string): Promise<DebugContinuationOperation> {
  return apiRequest<DebugContinuationOperation>(`/runs/${encodeURIComponent(runId)}/debug-continuations/${encodeURIComponent(operationId)}/retry`, {
    method: 'POST',
  });
}
