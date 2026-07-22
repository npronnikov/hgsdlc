export const ACTIVE_RUN_STATUSES = [
  'created',
  'running',
  'queued',
  'waiting_gate',
  'human_takeover',
  'waiting_publish',
  'publish_failed',
];

export const TERMINAL_RUN_STATUSES = ['completed', 'failed', 'cancelled', 'crashed'];
export const FAILED_RUN_STATUSES = ['failed', 'publish_failed'];

export function isActiveRunStatus(status) {
  return ACTIVE_RUN_STATUSES.includes(String(status || '').toLowerCase());
}

export function isTerminalRunStatus(status) {
  return TERMINAL_RUN_STATUSES.includes(String(status || '').toLowerCase());
}
