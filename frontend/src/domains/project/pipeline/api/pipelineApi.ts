/**
 * Api-слой product pipeline (MVP). Порт дословный из pages/ProductPipelineMvp.jsx:
 *   - loadProjectPipeline — Promise.allSettled([/projects, /product-pipeline/flows]);
 *   - startRun — POST /projects/:id/runs (idempotency) + /flows/:id + /runs/:id + /runs/:id/nodes;
 *   - cancelRun — POST /runs/:id/cancel;
 *   - getRun / getRunNodes — polling.
 *
 * Idempotency: POST /projects/:id/runs обёрнут idempotencyHeader.
 */

import { apiRequest, withIdempotencyKey, fetchProjectsLookup, fetchFlowDetailsLookup } from '@shared/index';
import { i18n } from '@shared/i18n';
import { buildRepositoryLaunchPayload } from './repositoryLaunch';

export interface PipelineProject {
  id: string;
  name?: string;
  repositories?: { repo_url?: string; alias?: string; default_branch?: string }[] | null;
  [key: string]: unknown;
}

export interface PipelineFlow {
  flow_id: string;
  canonical_name?: string;
  title?: string;
  coding_agent?: string | null;
  status?: string;
  lifecycle_status?: string;
  flow_yaml?: string;
  multirepository?: boolean;
  [key: string]: unknown;
}

export interface RunNode {
  node_id: string;
  node_title?: string;
  title?: string;
  status?: string;
  [key: string]: unknown;
}

export interface RunRecord {
  id?: string;
  run_id?: string;
  status?: string;
  publish_status?: string;
  project_id?: string;
  started_at?: string | null;
  created_at?: string | null;
  current_node_id?: string | null;
  current_gate?: {
    gate_id?: string;
    gate_kind?: string;
    assignee_role?: string;
    payload?: { user_instructions?: string; human_input_artifacts?: unknown };
    resource_version?: number;
  } | null;
  flow_snapshot?: { nodes?: RunNode[] } | null;
  [key: string]: unknown;
}

export interface StartRunResponse {
  run_id: string;
  [key: string]: unknown;
}

export interface LoadProjectPipelineResult {
  projects: PipelineProject[];
  flows: PipelineFlow[];
  loadError: unknown;
}

/** GET /product-pipeline/flows — dedicated серверный список launchable flow'ов (v1-контракт). */
export async function fetchProductPipelineFlows(): Promise<PipelineFlow[]> {
  return apiRequest<PipelineFlow[]>('/product-pipeline/flows');
}

/** GET /projects + /product-pipeline/flows — порт loadProjectAndFlowOptions.
 *  Launchable-множество определяется сервером (dedicated-эндпоинт, как в v1);
 *  клиентская фильтрация по coding_agent и фетч /settings/runtime не нужны. */
export async function loadProjectPipeline(): Promise<LoadProjectPipelineResult> {
  const [projectResult, flowResult] = await Promise.allSettled([
    fetchProjectsLookup<PipelineProject>(),
    fetchProductPipelineFlows(),
  ]);
  const projectList =
    projectResult.status === 'fulfilled' && Array.isArray(projectResult.value)
      ? projectResult.value
      : [];
  const flows =
    flowResult.status === 'fulfilled' && Array.isArray(flowResult.value)
      ? flowResult.value
      : [];
  const loadError =
    projectResult.status === 'rejected'
      ? projectResult.reason
      : flowResult.status === 'rejected'
        ? flowResult.reason
        : null;
  return { projects: projectList, flows, loadError };
}

export interface StartRunPayloadArgs {
  projectId: string;
  flow: PipelineFlow;
  project: PipelineProject | undefined;
  task: string;
  /** Алиасы репозиториев проекта для не-multirepo flow (порт repository_aliases из v1). */
  repositoryAliases?: string[];
}

/**
 * POST /projects/:id/runs (idempotency) — старт прогона с polling.
 * Возвращает { runResponse, flowDetails } — UI нужно для построения flow node meta.
 *
 * Продакт-пайплайн всегда запускается с publish_mode='branch' и
 * gate_mode='require_po_gates_only' (feat(product-pipeline): constrain product owner
 * launches) — как в pages/ProductPipelineMvp.jsx:616-624.
 */
export async function startRun(args: StartRunPayloadArgs): Promise<{
  runResponse: StartRunResponse;
  flowDetails: PipelineFlow;
}> {
  const { projectId, flow, project, task, repositoryAliases } = args;
  if (!flow.canonical_name) {
    throw new Error(i18n.t('pipeline.flowCanonicalNameMissing'));
  }
  const flowDetails = await fetchFlowDetailsLookup<PipelineFlow>(flow.flow_id);
  const runResponse = await apiRequest<StartRunResponse>(`/projects/${projectId}/runs`, {
    method: 'POST',
    headers: withIdempotencyKey(),
    body: JSON.stringify({
      flow_canonical_name: flow.canonical_name,
      feature_request: task.trim(),
      ai_session_mode: 'isolated_attempt_sessions',
      publish_mode: 'branch',
      gate_mode: 'require_po_gates_only',
      ...buildRepositoryLaunchPayload({
        flow: flowDetails,
        project,
        aliases: repositoryAliases,
      }),
    }),
  });
  if (!runResponse?.run_id) {
    throw new Error(i18n.t('pipeline.runIdMissing'));
  }
  return { runResponse, flowDetails };
}

/** POST /runs/:id/cancel — best-effort отмена. */
export async function cancelRun(runId: string): Promise<void> {
  await apiRequest(`/runs/${runId}/cancel`, { method: 'POST' });
}

/** GET /runs/:id. */
export async function getRun(runId: string): Promise<RunRecord> {
  return apiRequest<RunRecord>(`/runs/${runId}`);
}

/** GET /runs/:id/nodes. */
export async function getRunNodes(runId: string): Promise<RunNode[]> {
  const data = await apiRequest<unknown>(`/runs/${runId}/nodes`);
  return Array.isArray(data) ? (data as RunNode[]) : [];
}

export interface GateSubmitInputArtifact {
  artifact_key: string;
  path: string;
  scope?: string;
  content_base64: string;
}

/** POST /gates/:id/submit-input. */
export async function submitGateInput(
  gateId: string,
  payload: {
    expected_gate_version: number;
    artifacts: GateSubmitInputArtifact[];
    comment: string;
  },
): Promise<void> {
  await apiRequest(`/gates/${gateId}/submit-input`, {
    method: 'POST',
    body: JSON.stringify(payload),
  });
}

/** POST /gates/:id/approve. */
export async function approveGate(
  gateId: string,
  payload: {
    expected_gate_version: number;
    comment: string;
    reviewed_artifact_version_ids: string[];
  },
  idempotencyKey: string,
): Promise<void> {
  await apiRequest(`/gates/${gateId}/approve`, {
    method: 'POST',
    headers: { 'Idempotency-Key': idempotencyKey },
    body: JSON.stringify(payload),
  });
}

// Реэкспортируем хелперы фильтрации/launch'а, чтобы держать domain surface компактным.
export { normalizeCodingAgent, filterScheduleFlowsByRuntimeAgent } from './scheduleFlows';
export { buildRepositoryLaunchPayload } from './repositoryLaunch';
