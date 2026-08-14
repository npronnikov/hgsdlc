/**
 * Чистые форматтеры/резолверы для BenchmarkLab (H2). Порт подмножества
 * frontend/src/utils/benchmarkLabFormat.js — только benchmark-specific функции.
 *
 * detectLanguage НЕ дублируется — импортируется из @shared/index.
 * formatDate НЕ дублируется — импортируется из @shared/index (ru-RU).
 */

import type { TFunction } from 'i18next';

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
  t: TFunction,
): string {
  const hasArtifactB = Boolean(run?.artifact_id_b);
  if (verdict === 'SKILL_USEFUL') {
    return hasArtifactB
      ? t('benchmark.verdictRunABetter', { artifact: run?.artifact_id || 'A' })
      : t('benchmark.verdictSkillUseful');
  }
  if (verdict === 'SKILL_NOT_HELPFUL') {
    return hasArtifactB
      ? t('benchmark.verdictRunBBetter', { artifact: run?.artifact_id_b || 'B' })
      : t('benchmark.verdictSkillNotHelpful');
  }
  if (verdict === 'NEUTRAL') {
    return hasArtifactB ? t('benchmark.verdictTieSkip') : t('benchmark.verdictNeutralSkip');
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
