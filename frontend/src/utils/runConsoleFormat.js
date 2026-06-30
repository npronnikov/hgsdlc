// Чистые форматтеры/резолверы для RunConsole (вынесены из pages/RunConsole.jsx, H2).
// Без JSX и состояния — легко тестируются изолированно.

export const ACTIVE_NODE_EXEC_STATUSES = ['running', 'waiting_gate'];

// Статусы Run, при которых прогон считается «активным» (идёт поллинг).
export const ACTIVE_RUN_STATUSES = ['created', 'running', 'waiting_gate', 'human_takeover', 'waiting_publish', 'publish_failed'];

export function formatDate(value) {
  if (!value) {
    return '—';
  }
  return new Intl.DateTimeFormat('ru-RU', {
    dateStyle: 'short',
    timeStyle: 'medium',
  }).format(new Date(value));
}

export function formatTokenCount(value) {
  const numeric = Number(value);
  if (!Number.isFinite(numeric)) {
    return '—';
  }
  return new Intl.NumberFormat('en-US').format(numeric);
}

export function resolveRunType(run) {
  if (String(run?.flow_canonical_name || '').startsWith('benchmark:')) {
    return 'benchmark';
  }
  if (run?.debug_mode) {
    return 'debug';
  }
  return 'production';
}

export function formatRunIdLabel(run) {
  const runId = run?.run_id || '—';
  return `[${resolveRunType(run)}]: ${runId}`;
}

export function resolveRunProjectName(run, projectName) {
  return projectName || run?.project_name || run?.project_id || '—';
}

export function resolveWorkflowConfigAgent(run) {
  const snapshot = run?.flow_snapshot;
  if (snapshot && typeof snapshot === 'object' && !Array.isArray(snapshot)) {
    return snapshot.coding_agent || snapshot.codingAgent || '—';
  }
  if (typeof snapshot === 'string' && snapshot.trim()) {
    try {
      const parsed = JSON.parse(snapshot);
      return parsed?.coding_agent || parsed?.codingAgent || '—';
    } catch (_) {
      return '—';
    }
  }
  return run?.coding_agent || '—';
}

export function normalizeSearch(value) {
  return String(value || '').trim().toLowerCase();
}

// Дешёвое сравнение двух payload'ов фонового поллинга по JSON-сигнатуре.
// Возвращает true, если значения структурно идентичны — тогда поллинг не дёргает
// setState и не вызывает лишний ре-рендер тяжёлого дерева (ReactFlow + Monaco).
// Порядок ключей стабилен (один и тот же сериализатор на бэке), так что
// строкового сравнения достаточно. JSON.stringify дешевле полного ре-рендера.
export function isSamePollPayload(a, b) {
  if (a === b) {
    return true;
  }
  try {
    return JSON.stringify(a) === JSON.stringify(b);
  } catch (_) {
    return false;
  }
}

export function nodeTimelineColor(status) {
  if (status === 'succeeded') return '#16a34a';
  if (status === 'failed') return '#dc2626';
  if (ACTIVE_NODE_EXEC_STATUSES.includes(status)) return '#2563eb';
  if (status === 'created') return '#94a3b8';
  if (status === 'cancelled') return '#64748b';
  return '#d4d4d8';
}

export function formatDuration(totalSeconds) {
  const safeSeconds = Math.max(0, Number.isFinite(totalSeconds) ? Math.floor(totalSeconds) : 0);
  const hours = Math.floor(safeSeconds / 3600);
  const minutes = Math.floor((safeSeconds % 3600) / 60);
  const seconds = safeSeconds % 60;
  if (hours > 0) {
    return `${hours}:${String(minutes).padStart(2, '0')}:${String(seconds).padStart(2, '0')}`;
  }
  return `${minutes}:${String(seconds).padStart(2, '0')}`;
}

export function formatNodeExecutionDuration(exec, nowTimestamp) {
  const startedAt = exec?.started_at ? new Date(exec.started_at).getTime() : NaN;
  if (!Number.isFinite(startedAt)) {
    return '—';
  }
  const finishedAt = exec?.finished_at ? new Date(exec.finished_at).getTime() : NaN;
  const effectiveEnd = Number.isFinite(finishedAt) ? finishedAt : nowTimestamp;
  const diffMs = Math.max(0, effectiveEnd - startedAt);
  return formatDuration(diffMs / 1000);
}
