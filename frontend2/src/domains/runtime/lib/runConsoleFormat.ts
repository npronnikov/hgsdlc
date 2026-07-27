/**
 * Чистые форматтеры/резолверы для RunConsole. Перенос из
 * frontend/src/utils/runConsoleFormat.js (Шаг E.2 / F плана миграции).
 *
 * Все форматтеры дубликатов (formatDate/formatTokenCount/formatDuration) — единый
 * источник @shared/lib/format (R7). Здесь только RunConsole-специфичные резолверы
 * (run type, project name, workflow agent, polling payload compare).
 */

import {
  formatDateTimeRu,
  formatDuration as formatDurationShared,
  formatTokenCount as formatTokenCountShared,
} from '@shared/lib/format';

// Реэкспорт форматтеров из shared под локальными именами (R7: один источник).
// runConsoleFormat в v1 использовал ru-RU short/medium — это formatDateTimeRu.
export { formatDateTimeRu as formatDate };
export { formatTokenCountShared as formatTokenCount };
export { formatDurationShared as formatDuration };

export function resolveRunType(run: {
  flow_canonical_name?: string;
  debug_mode?: unknown;
} | null | undefined): 'benchmark' | 'debug' | 'production' {
  if (String(run?.flow_canonical_name || '').startsWith('benchmark:')) {
    return 'benchmark';
  }
  if (run?.debug_mode) {
    return 'debug';
  }
  return 'production';
}

export function formatRunIdLabel(run: { run_id?: string; flow_canonical_name?: string; debug_mode?: unknown } | null | undefined): string {
  const runId = run?.run_id || '—';
  return `[${resolveRunType(run)}]: ${runId}`;
}

export function resolveRunProjectName(
  run: { project_name?: string; project_id?: string } | null | undefined,
  projectName?: string,
): string {
  return projectName || run?.project_name || run?.project_id || '—';
}

type WorkflowConfigAgentSnapshot = {
  coding_agent?: string;
  codingAgent?: string;
};

export function resolveWorkflowConfigAgent(run: {
  flow_snapshot?: WorkflowConfigAgentSnapshot | string;
  coding_agent?: string;
} | null | undefined): string {
  const snapshot = run?.flow_snapshot;
  if (snapshot && typeof snapshot === 'object' && !Array.isArray(snapshot)) {
    return snapshot.coding_agent || snapshot.codingAgent || '—';
  }
  if (typeof snapshot === 'string' && snapshot.trim()) {
    try {
      const parsed = JSON.parse(snapshot) as WorkflowConfigAgentSnapshot;
      return parsed?.coding_agent || parsed?.codingAgent || '—';
    } catch {
      return '—';
    }
  }
  return run?.coding_agent || '—';
}

export function normalizeSearch(value: unknown): string {
  return String(value || '').trim().toLowerCase();
}

// Дешёвое сравнение двух payload'ов фонового поллинга по JSON-сигнатуре.
// Возвращает true, если значения структурно идентичны — тогда поллинг не дёргает
// setState и не вызывает лишний ре-рендер тяжёлого дерева (ReactFlow + Monaco).
// Порядок ключей стабилен (один и тот же сериализатор на бэке), так что
// строкового сравнения достаточно. JSON.stringify дешевле полного ре-рендера.
export function isSamePollPayload(a: unknown, b: unknown): boolean {
  if (a === b) {
    return true;
  }
  try {
    return JSON.stringify(a) === JSON.stringify(b);
  } catch {
    return false;
  }
}

export function nodeTimelineColor(status: string | null | undefined): string {
  if (status === 'succeeded') return '#16a34a';
  if (status === 'failed') return '#dc2626';
  if (status === 'running' || status === 'waiting_gate') return '#2563eb';
  if (status === 'created') return '#94a3b8';
  if (status === 'cancelled') return '#64748b';
  return '#d4d4d8';
}

interface NodeExecutionLike {
  started_at?: string | null;
  finished_at?: string | null;
}

export function formatNodeExecutionDuration(exec: NodeExecutionLike | null | undefined, nowTimestamp: number): string {
  const startedAt = exec?.started_at ? new Date(exec.started_at).getTime() : NaN;
  if (!Number.isFinite(startedAt)) {
    return '—';
  }
  const finishedAt = exec?.finished_at ? new Date(exec.finished_at).getTime() : NaN;
  const effectiveEnd = Number.isFinite(finishedAt) ? finishedAt : nowTimestamp;
  const diffMs = Math.max(0, effectiveEnd - startedAt);
  return formatDurationShared(diffMs / 1000);
}
