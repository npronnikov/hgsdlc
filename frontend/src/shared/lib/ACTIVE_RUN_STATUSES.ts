/**
 * Статусы Run, при которых прогон считается «активным» (поллинг идёт).
 * Перенесено из 4 копий v1: utils/runConsoleFormat.js, components/run/NodeDetailPanel.jsx,
 * pages/FlowDebugger.jsx, hooks/useRunPolling.js. Один источник (R7).
 */
export const ACTIVE_RUN_STATUSES = [
  'created',
  'running',
  'queued',
  'waiting_gate',
  'human_takeover',
  'waiting_publish',
  'publish_failed',
  // awaiting_merge: все PR открыты, ран ждёт мёрджа человеком в GitVerse —
  // поллинг продолжается, серверный шедулер финализирует ран в completed.
  'awaiting_merge',
  // waiting_external_gate: ран припаркован на узле external_gate и ждёт результата
  // внешней системы (polling/callback) — поллинг продолжается.
  'waiting_external_gate',
  'stopping',
] as const;

export type ActiveRunStatus = (typeof ACTIVE_RUN_STATUSES)[number];

export function isRunActive(status: string | null | undefined): boolean {
  return status != null && (ACTIVE_RUN_STATUSES as readonly string[]).includes(status);
}

// Терминальные статусы Run — зеркало RunStatus.isTerminal() на бэкенде.
const TERMINAL_RUN_STATUSES = ['completed', 'failed', 'cancelled', 'crashed'] as const;

// Все статусы Run — зеркало enum RunStatus на бэкенде (опции фильтра списка ранов).
export const ALL_RUN_STATUSES = [
  'created',
  'running',
  'queued',
  'waiting_gate',
  'human_takeover',
  'waiting_publish',
  'publish_failed',
  'awaiting_merge',
  'waiting_external_gate',
  'stopping',
  'crashed',
  'completed',
  'failed',
  'cancelled',
] as const;

export function isRunTerminal(status: string | null | undefined): boolean {
  return status != null && (TERMINAL_RUN_STATUSES as readonly string[]).includes(status);
}

export const ACTIVE_NODE_EXEC_STATUSES = ['running', 'waiting_gate', 'waiting_external_gate'] as const;
