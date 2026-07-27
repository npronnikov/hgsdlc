/**
 * API-граница кластера artifacts. Все GET (run / artifacts / nodes) идут через
 * apiRequest. В UI/hooks НИКАКИХ apiRequest напрямую (машинная граница ui→api).
 *
 * Перенос из frontend/src/pages/Artifacts.jsx и frontend/src/pages/DeltaSummary.jsx:
 * в v1 apiRequest звался прямо в теле компонента.
 */

import { apiRequest } from '@shared/index';

/** Артефакт run'а — подмножество полей, используемых UI артефактов. */
export interface Artifact {
  artifact_version_id: string;
  artifact_key: string;
  node_id: string;
  kind: string;
  [k: string]: unknown;
}

/** Минимальный契约 run'а для DeltaSummary. Расширен по мере надобности. */
export interface DeltaRun {
  status?: string;
  current_node_id?: string;
  [k: string]: unknown;
}

/** Узел исполнения run'а для DeltaSummary. */
export interface RunNode {
  [k: string]: unknown;
}

export function loadArtifacts(runId: string): Promise<Artifact[]> {
  return apiRequest<Artifact[]>(`/runs/${runId}/artifacts`);
}

export function loadRun(runId: string): Promise<DeltaRun> {
  return apiRequest<DeltaRun>(`/runs/${runId}`);
}

export function loadRunNodes(runId: string): Promise<RunNode[]> {
  return apiRequest<RunNode[]>(`/runs/${runId}/nodes`);
}
