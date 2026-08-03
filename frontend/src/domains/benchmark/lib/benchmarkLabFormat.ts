/**
 * Чистые форматтеры/резолверы для BenchmarkLab (H2). Порт подмножества
 * frontend/src/utils/benchmarkLabFormat.js — только benchmark-specific функции.
 *
 * detectLanguage НЕ дублируется — импортируется из @shared/index.
 * formatDate НЕ дублируется — импортируется из @shared/index (ru-RU).
 */

export const ACTIVE_BENCHMARK_RUN_STATUSES = [
  'CREATED',
  'RUNNING',
  'WAITING_COMPARISON',
  'WAITING_GATE',
  'WAITING_PUBLISH',
  'PUBLISH_FAILED',
];

interface RunLike {
  artifact_id?: string | null;
  artifact_id_b?: string | null;
}

export function formatBenchmarkVerdictLabel(
  verdict: string | null | undefined,
  run: RunLike | null | undefined,
): string {
  const hasArtifactB = Boolean(run?.artifact_id_b);
  if (verdict === 'SKILL_USEFUL') {
    return hasArtifactB ? `Run A better (${run?.artifact_id || 'A'})` : 'Skill useful';
  }
  if (verdict === 'SKILL_NOT_HELPFUL') {
    return hasArtifactB ? `Run B better (${run?.artifact_id_b || 'B'})` : 'Skill not helpful';
  }
  if (verdict === 'NEUTRAL') {
    return hasArtifactB ? 'Tie / Skip' : 'Neutral / Skip';
  }
  return verdict || '—';
}

export type BenchmarkVerdictColor = 'default' | 'success' | 'error';

export function verdictColor(verdict: string | null | undefined): BenchmarkVerdictColor {
  if (!verdict) return 'default';
  if (verdict === 'SKILL_USEFUL') return 'success';
  if (verdict === 'SKILL_NOT_HELPFUL') return 'error';
  return 'default';
}
