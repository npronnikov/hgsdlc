/**
 * Статусы Run, при которых прогон считается «активным» (поллинг идёт).
 * Перенесено из 4 копий v1: utils/runConsoleFormat.js, components/run/NodeDetailPanel.jsx,
 * pages/FlowDebugger.jsx, hooks/useRunPolling.js. Один источник (R7).
 */
export const ACTIVE_RUN_STATUSES = [
  'created',
  'running',
  'waiting_gate',
  'human_takeover',
  'waiting_publish',
  'publish_failed',
] as const;

export type ActiveRunStatus = (typeof ACTIVE_RUN_STATUSES)[number];

export function isRunActive(status: string | null | undefined): boolean {
  return status != null && (ACTIVE_RUN_STATUSES as readonly string[]).includes(status);
}

export const ACTIVE_NODE_EXEC_STATUSES = ['running', 'waiting_gate'] as const;
