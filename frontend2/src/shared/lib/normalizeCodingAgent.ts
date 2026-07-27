/**
 * Канон нормализации идентификатора coding-agent: trim + lowercase + `_`→`-`.
 *
 * Единственный источник истины для этого правила (R7). Раньше дублировался в
 * `domains/project/pipeline/api/scheduleFlows.ts` и
 * `domains/benchmark/cases/hooks/useBenchmarkCases.ts` — оба теперь реэкспортят отсюда.
 *
 * `null`/`undefined` → `null`; пустая строка после нормализации → `null`.
 */
export function normalizeCodingAgent(value: unknown): string | null {
  if (value == null) return null;
  const normalized = String(value).trim().toLowerCase().replace(/_/g, '-');
  return normalized || null;
}
