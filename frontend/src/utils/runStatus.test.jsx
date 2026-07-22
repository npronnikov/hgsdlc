import { describe, expect, it } from 'vitest';
import {
  ACTIVE_RUN_STATUSES,
  FAILED_RUN_STATUSES,
  TERMINAL_RUN_STATUSES,
  isActiveRunStatus,
  isTerminalRunStatus,
} from './runStatus.js';
import { ACTIVE_RUN_STATUSES as RUN_CONSOLE_ACTIVE_RUN_STATUSES } from './runConsoleFormat.js';

describe('run status groups', () => {
  it('keeps UI active status handling centralized', () => {
    expect(ACTIVE_RUN_STATUSES).toEqual([
      'created',
      'running',
      'queued',
      'waiting_gate',
      'human_takeover',
      'waiting_publish',
      'publish_failed',
    ]);
    expect(TERMINAL_RUN_STATUSES).toEqual(['completed', 'failed', 'cancelled', 'crashed']);
    expect(FAILED_RUN_STATUSES).toEqual(['failed', 'publish_failed']);
    expect(isActiveRunStatus('queued')).toBe(true);
    expect(isActiveRunStatus('completed')).toBe(false);
    expect(isTerminalRunStatus('crashed')).toBe(true);
    expect(RUN_CONSOLE_ACTIVE_RUN_STATUSES).toBe(ACTIVE_RUN_STATUSES);
  });
});
