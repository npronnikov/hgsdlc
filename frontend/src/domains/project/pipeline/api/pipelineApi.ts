/**
 * Api-слой product pipeline (MVP). Порт дословный из pages/ProductPipelineMvp.jsx:
 *   - loadProjectPipeline — Promise.allSettled([/projects, /product-pipeline/flows]);
 *   - startProfileRun — POST /projects/:id/launch-profiles/:profileId/runs (idempotency) + /flows/:id;
 *   - cancelRun — POST /runs/:id/cancel;
 *   - getRun / getRunNodes — polling.
 *
 * Idempotency: запуск конфигурации передаёт ключ через withIdempotencyKey.
 */

import { apiRequest, withIdempotencyKey, fetchProjectsLookup, fetchFlowDetailsLookup } from '@shared/index';
import { i18n } from '@shared/i18n';
import type { ProjectLaunchProfile } from '@domains/runtime/run-launch';

export interface PipelineProject {
  id: string;
  name?: string;
  repositories?: { repo_url?: string; alias?: string; default_branch?: string }[] | null;
  [key: string]: unknown;
}

export interface PipelineFlow {
  flow_id: string;
  canonical_name?: string;
  version?: string;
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
  queued_gate_id?: string | null;
  current_gate?: {
    gate_id?: string;
    gate_kind?: string;
    assignee_role?: string;
    payload?: { user_instructions?: string; human_input_artifacts?: unknown };
    resource_version?: number;
    event_payload_pending?: boolean;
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

export interface StartProfileRunArgs {
  projectId: string;
  profile: ProjectLaunchProfile;
  task: string;
  flow?: PipelineFlow;
}

/**
 * POST /projects/:id/launch-profiles/:profileId/runs — старт прогона.
 * Возвращает { runResponse, flowDetails } — UI нужно для построения flow node meta.
 *
 * Режимы запуска сервер берёт из сохранённой конфигурации.
 */
export async function startProfileRun(args: StartProfileRunArgs): Promise<{
  runResponse: StartRunResponse;
  flowDetails: PipelineFlow;
}> {
  const { projectId, profile, task, flow } = args;
  const flowDetails = flow?.flow_id
    ? await fetchFlowDetailsLookup<PipelineFlow>(flow.flow_id).catch(() => flow)
    : { flow_id: '', flow_yaml: '' };
  const runResponse = await apiRequest<StartRunResponse>(
    `/projects/${projectId}/launch-profiles/${profile.id}/runs`, {
    method: 'POST',
    headers: withIdempotencyKey(),
    body: JSON.stringify({
      feature_request: task.trim(),
      expected_resource_version: profile.resource_version,
    }),
  });
  if (!runResponse?.run_id) {
    throw new Error(i18n.t('pipeline.runIdMissing'));
  }
  return { runResponse, flowDetails };
}

/** POST /runs/:id/cancel — best-effort отмена; необязательный комментарий уходит в журнал действий. */
export async function cancelRun(runId: string, comment?: string): Promise<void> {
  const text = (comment || '').trim();
  await apiRequest(`/runs/${runId}/cancel`, text
    ? { method: 'POST', body: JSON.stringify({ comment: text }) }
    : { method: 'POST' });
}

/** GET /runs/:id. */
export async function getRun(runId: string, signal?: AbortSignal): Promise<RunRecord> {
  return apiRequest<RunRecord>(`/runs/${runId}`, signal ? { signal } : undefined);
}

/** GET /runs/:id/nodes. */
export async function getRunNodes(runId: string, signal?: AbortSignal): Promise<RunNode[]> {
  const data = await apiRequest<unknown>(`/runs/${runId}/nodes`, signal ? { signal } : undefined);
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
    headers: withIdempotencyKey(),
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
