/**
 * Api-слой benchmark cases. Все apiRequest — здесь; hooks/ui зовут только эти функции.
 *
 * Порт дословный из frontend/src/pages/Benchmark.jsx (load/handleCreateCase/handleDeleteCase/
 * handleStartRun) + frontend/src/utils/benchmarkRunInfo.js (resolveBenchmarkRunInstruction).
 *
 * Idempotency:
 *   - submitVerdict/saveDraft идут как POST/PUT verdict/draft — обёрнуты idempotencyHeader();
 *   - startRun = POST /benchmark/runs (idempotency, чтобы двойной клик не породил 2 рана);
 *   - createCase = POST /benchmark/cases (idempotency).
 */

import { apiRequest, withIdempotencyKey, fetchProjectsLookup, fetchRuntimeSettingsLookup } from '@shared/index';

/** Bench case (сырой ответ API). */
export interface BenchCase {
  id: string;
  name?: string | null;
  instruction: string;
  project_id?: string | null;
  artifact_type?: string | null;
  artifact_id?: string | null;
  artifact_id_b?: string | null;
  created_at?: string | null;
  [key: string]: unknown;
}

export interface BenchRun {
  id: string;
  case_id: string;
  status: string;
  artifact_type?: string | null;
  artifact_id?: string | null;
  artifact_id_b?: string | null;
  human_verdict?: string | null;
  created_at?: string | null;
  [key: string]: unknown;
}

export interface ProjectRef {
  id: string;
  name?: string;
  repositories?: Array<{ repo_url?: string }> | null;
  [key: string]: unknown;
}

export interface SkillRef {
  skill_id: string;
  name?: string;
  canonical_name?: string;
  coding_agent?: string | null;
  [key: string]: unknown;
}

export interface RuntimeSettings {
  coding_agent?: string | null;
  [key: string]: unknown;
}

export interface CreateCasePayload {
  instruction: string;
  project_id: string;
  name?: string | null;
  artifact_type?: string | null;
  artifact_id?: string | null;
  artifact_type_b?: string | null;
  artifact_id_b?: string | null;
}

export interface StartRunPayload {
  case_id: string;
  instruction_override?: string | null;
  project_id_override?: string | null;
  coding_agent?: string | null;
}

export interface SubmitVerdictPayload {
  verdict: string;
  comment?: string | null;
  line_comments?: unknown;
}

export interface SaveDraftPayload {
  instruction?: string | null;
  selected_artifact_version_id_a?: string | null;
  selected_artifact_version_id_b?: string | null;
  draft_verdict?: string | null;
  draft_comment?: string | null;
  draft_line_comments?: unknown;
  [key: string]: unknown;
}

/** GET /benchmark/cases. */
export async function listCases(): Promise<BenchCase[]> {
  const data = await apiRequest<unknown>('/benchmark/cases');
  return Array.isArray(data) ? (data as BenchCase[]) : [];
}

/** GET /benchmark/cases/:id. */
export async function getCase(caseId: string): Promise<BenchCase> {
  return apiRequest<BenchCase>(`/benchmark/cases/${caseId}`);
}

/** DELETE /benchmark/cases/:id. */
export async function deleteCase(caseId: string): Promise<void> {
  await apiRequest(`/benchmark/cases/${caseId}`, { method: 'DELETE' });
}

/** POST /benchmark/cases (idempotency). */
export async function createCase(payload: CreateCasePayload): Promise<BenchCase> {
  return apiRequest<BenchCase>('/benchmark/cases', {
    method: 'POST',
    headers: withIdempotencyKey(),
    body: JSON.stringify(payload),
  });
}

/** GET /benchmark/runs. */
export async function listLabRuns(): Promise<BenchRun[]> {
  const data = await apiRequest<unknown>('/benchmark/runs');
  return Array.isArray(data) ? (data as BenchRun[]) : [];
}

/** POST /benchmark/runs (idempotency). */
export async function startRun(payload: StartRunPayload): Promise<BenchRun> {
  return apiRequest<BenchRun>('/benchmark/runs', {
    method: 'POST',
    headers: withIdempotencyKey(),
    body: JSON.stringify(payload),
  });
}

/** POST /benchmark/runs/:id/verdict (idempotency). */
export async function submitVerdict(
  runId: string,
  payload: SubmitVerdictPayload,
): Promise<BenchRun> {
  return apiRequest<BenchRun>(`/benchmark/runs/${runId}/verdict`, {
    method: 'POST',
    headers: withIdempotencyKey(),
    body: JSON.stringify(payload),
  });
}

/** PUT /benchmark/runs/:id/draft (idempotency). */
export async function saveDraft(
  runId: string,
  payload: SaveDraftPayload,
): Promise<BenchRun> {
  return apiRequest<BenchRun>(`/benchmark/runs/${runId}/draft`, {
    method: 'PUT',
    headers: withIdempotencyKey(),
    body: JSON.stringify(payload),
  });
}

/** GET /projects — список проектов для выбора в форме кейса.
 *  Делегирует к @shared/api/lookups; array-guard сохранён. */
export async function listProjects(): Promise<ProjectRef[]> {
  const data = await fetchProjectsLookup<ProjectRef>();
  return Array.isArray(data) ? data : [];
}

/** GET /skills — для artifact picker (SKILL). */
export async function listSkills(): Promise<SkillRef[]> {
  const data = await apiRequest<unknown>('/skills');
  return Array.isArray(data) ? (data as SkillRef[]) : [];
}

/** GET /settings/runtime — coding_agent, актуальный для runtime.
 *  Делегирует к @shared/api/lookups. */
export async function getRuntimeSettings(): Promise<RuntimeSettings> {
  return fetchRuntimeSettingsLookup<RuntimeSettings>();
}
