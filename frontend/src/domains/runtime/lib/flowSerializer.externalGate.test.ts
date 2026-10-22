import { describe, expect, it } from 'vitest';

import { toNodeData } from './flowSerializer';

/**
 * Раундтрип external_gate-узла: adapter-блок парсится в data.adapterType,
 * on_timeout попадает в customHandlers (резервированные имена его не
 * проглатывают), rework-поля читаются полностью.
 */
describe('flowSerializer external_gate node', () => {
  const rawNode = {
    id: 'N2NGate',
    title: 'Gate',
    type: 'external_gate',
    adapter: { type: 'jenkins' },
    on_success: { transition: 'deploy' },
    on_rework: {
      transition: 'coding-agent',
      max_loop_count: 3,
      keep_changes: true,
      session_policy: 'resume_previous_session',
    },
    on_timeout: { transition: 'failed-terminal' },
  };

  it('parses adapter type, three handlers and rework fields', () => {
    const data = toNodeData(rawNode as never, false);
    expect(data.adapterType).toBe('jenkins');
    expect(data.onSuccess).toBe('deploy');
    expect(data.onRework).toEqual({
      transition: 'coding-agent',
      maxLoopCount: 3,
      keepChanges: true,
      sessionPolicy: 'resume_previous_session',
    });
    const timeout = (data.customHandlers ?? []).find((handler) => handler.name === 'on_timeout');
    expect(timeout).toBeDefined();
    expect(timeout?.transition).toBe('failed-terminal');
  });

  it('treats missing adapter as empty type (validator reports it)', () => {
    const data = toNodeData({ ...rawNode, adapter: undefined } as never, false);
    expect(data.adapterType).toBe('');
  });
});
