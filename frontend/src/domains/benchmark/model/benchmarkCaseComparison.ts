import type { BenchmarkTokenUsage, Score } from './benchmarkTypes';

export const qualityMetrics = ['completeness', 'correctness', 'test_coverage'] as const;
export const criticalMetrics = ['critical_vulnerabilities', 'critical_errors'] as const;
export const processMetrics = ['rework_events', 'takeover_events', 'gate_instances'] as const;

const standardFields = new Set<string>([
  ...qualityMetrics, ...criticalMetrics, 'verdict', 'summary', 'findings',
]);

export function additionalJudgeFields(score: Score | null | undefined): string[] {
  return score ? Object.keys(score).filter((key) => !standardFields.has(key)) : [];
}

export function tokenDifference(reference: BenchmarkTokenUsage | null | undefined,
  challenger: BenchmarkTokenUsage | null | undefined): { tokens: number; percent: number | null } | null {
  if (!reference?.known || !challenger?.known
    || reference.missing_node_executions > 0 || challenger.missing_node_executions > 0
    || !Number.isFinite(reference.total_tokens) || !Number.isFinite(challenger.total_tokens)
    || reference.total_tokens < 0 || challenger.total_tokens < 0) return null;
  const tokens = challenger.total_tokens - reference.total_tokens;
  return { tokens, percent: reference.total_tokens > 0 ? tokens / reference.total_tokens * 100 : null };
}
