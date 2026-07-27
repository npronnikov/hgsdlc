/**
 * API-граница домена benchmark/lab. Все apiRequest — здесь; hooks/ui зовут только эти
 * функции. Машиная граница ui→api (R5).
 *
 * Порт дословный из frontend/src/pages/BenchmarkLab.jsx (все apiRequest-вызовы) +
 * frontend/src/components/benchmark/BenchmarkRunConfigDialog.jsx.
 *
 * Idempotency:
 *   - startRun (POST /benchmark/runs) и rerun (POST /benchmark/runs/:id/rerun) — обёрнуты
 *     idempotencyHeader(), чтобы двойной клик не породил 2 рана.
 *   - saveSkillDraft (POST /skills/:id/save) и submitVerdict (POST /benchmark/runs/:id/verdict)
 *     — мутации, идушие через idempotency.
 *
 * Общие с cases-кластером (listCases/listProjects/getRuntimeSettings) берём из
 * @domains/benchmark/cases/api, чтобы не дублировать машинную границу.
 */

import {
  apiRequest,
  withIdempotencyKey,
} from '@shared/index';
import {
  listCases as listCasesShared,
  listProjects as listProjectsShared,
  getRuntimeSettings as getRuntimeSettingsShared,
  type BenchCase,
  type ProjectRef,
  type RuntimeSettings,
} from '../../cases/api';
import type {
  LabBenchRun,
  LabSkillVersion,
  LabArtifactMeta,
  LabResultFile,
  StartLabRunPayload,
  SaveSkillDraftPayload,
  SubmitLabVerdictPayload,
  SaveSkillDraftResult,
} from '../model';

// ───────── shared (re-export из cases/api) ─────────

export const listCases = listCasesShared;
export const listProjects = listProjectsShared;
export const getRuntimeSettings = getRuntimeSettingsShared;
export type { BenchCase, ProjectRef, RuntimeSettings };

// ───────── GET: case + runs ─────────

/** GET /benchmark/cases/:id/runs — список ранов конкретного кейса. */
export async function listCaseRuns(caseId: string): Promise<LabBenchRun[]> {
  const data = await apiRequest<unknown>(`/benchmark/cases/${caseId}/runs`);
  return Array.isArray(data) ? (data as LabBenchRun[]) : [];
}

/** GET /benchmark/runs/:id — один run. */
export function getRun(runId: string): Promise<LabBenchRun> {
  return apiRequest<LabBenchRun>(`/benchmark/runs/${runId}`);
}

/** GET /benchmark/runs/:id/file-comparison — дифф файлов для Results-таба. */
export async function fetchFileComparison(
  runId: string,
): Promise<{ files: LabResultFile[] }> {
  const data = await apiRequest<{ files?: LabResultFile[] } | null>(
    `/benchmark/runs/${runId}/file-comparison`,
  );
  return { files: Array.isArray(data?.files) ? (data.files as LabResultFile[]) : [] };
}

// ───────── POST: start run / rerun (idempotency) ─────────

/** POST /benchmark/runs (idempotency). Старт нового рана с overrides. */
export function startRun(payload: StartLabRunPayload): Promise<LabBenchRun> {
  return apiRequest<LabBenchRun>('/benchmark/runs', {
    method: 'POST',
    headers: withIdempotencyKey(),
    body: JSON.stringify(payload),
  });
}

/** POST /benchmark/runs/:id/rerun (idempotency). Перестарт с overrides исходного рана. */
export function rerunRun(
  runId: string,
  payload: Omit<StartLabRunPayload, 'case_id'>,
): Promise<LabBenchRun> {
  return apiRequest<LabBenchRun>(`/benchmark/runs/${runId}/rerun`, {
    method: 'POST',
    headers: withIdempotencyKey(),
    body: JSON.stringify(payload),
  });
}

// ───────── POST: verdict (idempotency) ─────────

/** POST /benchmark/runs/:id/verdict (idempotency). Финальный verdict + comments. */
export function submitVerdict(
  runId: string,
  payload: SubmitLabVerdictPayload,
): Promise<LabBenchRun> {
  return apiRequest<LabBenchRun>(`/benchmark/runs/${runId}/verdict`, {
    method: 'POST',
    headers: withIdempotencyKey(),
    body: JSON.stringify(payload),
  });
}

// ───────── GET/POST: skill versions + content + draft ─────────

/** GET /skills/:id/versions — список версий скилла. */
export async function listSkillVersions(skillId: string): Promise<LabSkillVersion[]> {
  const data = await apiRequest<unknown>(`/skills/${encodeURIComponent(skillId)}/versions`);
  return Array.isArray(data) ? (data as LabSkillVersion[]) : [];
}

interface SkillContentResponse extends LabArtifactMeta {
  skill_markdown?: string;
  description?: string;
  resource_version?: number;
}

/** GET /skills/:id (latest) или /skills/:id/versions/:v — контент скилла для редактора. */
export function fetchSkillContent(
  skillId: string,
  versionLabel: string | null,
): Promise<SkillContentResponse> {
  const encodedId = encodeURIComponent(skillId);
  const endpoint = versionLabel
    ? `/skills/${encodedId}/versions/${encodeURIComponent(versionLabel)}`
    : `/skills/${encodedId}`;
  return apiRequest<SkillContentResponse>(endpoint);
}

/** POST /skills/:id/save (idempotency). Сохранение черновика скилла из A/B-редактора. */
export function saveSkillDraft(
  skillId: string,
  payload: SaveSkillDraftPayload,
): Promise<SaveSkillDraftResult> {
  return apiRequest<SaveSkillDraftResult>(`/skills/${encodeURIComponent(skillId)}/save`, {
    method: 'POST',
    headers: withIdempotencyKey(),
    body: JSON.stringify(payload),
  });
}
