import { describe, it, expect } from 'vitest';

import {
  formatDuration,
  formatNodeExecutionDuration,
  formatRunIdLabel,
  formatTokenCount,
  isSamePollPayload,
  nodeTimelineColor,
  normalizeSearch,
  resolveRunProjectName,
  resolveRunType,
  resolveWorkflowConfigAgent,
} from './runConsoleFormat';

describe('runConsoleFormat helpers', () => {
  it('formatTokenCount', () => {
    expect(formatTokenCount(1234)).toBe('1,234');
    expect(formatTokenCount('not-a-number')).toBe('—');
  });

  it('resolveRunType', () => {
    expect(resolveRunType({ flow_canonical_name: 'benchmark:foo' })).toBe('benchmark');
    expect(resolveRunType({ debug_mode: true })).toBe('debug');
    expect(resolveRunType({})).toBe('production');
  });

  it('formatRunIdLabel', () => {
    expect(formatRunIdLabel({ run_id: 'r1' })).toBe('[production]: r1');
    expect(formatRunIdLabel(null)).toBe('[production]: —');
  });

  it('resolveRunProjectName precedence', () => {
    expect(resolveRunProjectName({ project_name: 'P' }, 'explicit')).toBe('explicit');
    expect(resolveRunProjectName({ project_name: 'P' }, undefined)).toBe('P');
    expect(resolveRunProjectName({}, undefined)).toBe('—');
  });

  it('resolveWorkflowConfigAgent from object/string/fallback', () => {
    expect(resolveWorkflowConfigAgent({ flow_snapshot: { coding_agent: 'claude' } })).toBe('claude');
    expect(resolveWorkflowConfigAgent({ flow_snapshot: '{"codingAgent":"qwen"}' })).toBe('qwen');
    expect(resolveWorkflowConfigAgent({ flow_snapshot: 'broken{', coding_agent: 'gc' })).toBe('—');
    expect(resolveWorkflowConfigAgent({ coding_agent: 'gc' })).toBe('gc');
  });

  it('normalizeSearch', () => {
    expect(normalizeSearch('  Hello World ')).toBe('hello world');
    expect(normalizeSearch(null)).toBe('');
  });

  it('nodeTimelineColor', () => {
    expect(nodeTimelineColor('succeeded')).toBe('#16a34a');
    expect(nodeTimelineColor('failed')).toBe('#dc2626');
    expect(nodeTimelineColor('running')).toBe('#2563eb');
    expect(nodeTimelineColor('unknown')).toBe('#d4d4d8');
  });

  it('formatDuration', () => {
    expect(formatDuration(65)).toBe('1:05');
    expect(formatDuration(3661)).toBe('1:01:01');
    expect(formatDuration(-10)).toBe('0:00');
  });

  it('formatNodeExecutionDuration', () => {
    const exec = { started_at: '2024-01-01T00:00:00Z', finished_at: '2024-01-01T00:01:05Z' };
    expect(formatNodeExecutionDuration(exec, Date.now())).toBe('1:05');
    expect(formatNodeExecutionDuration({}, Date.now())).toBe('—');
  });

  it('isSamePollPayload', () => {
    // Идентичная ссылка.
    const ref = { a: 1 };
    expect(isSamePollPayload(ref, ref)).toBe(true);
    // Структурно равные, но разные ссылки → true (поллинг пропустит setState).
    expect(isSamePollPayload({ a: 1, b: [1, 2] }, { a: 1, b: [1, 2] })).toBe(true);
    // Различающиеся значения → false (нужно обновить).
    expect(isSamePollPayload({ status: 'running' }, { status: 'succeeded' })).toBe(false);
    // Массивы нод.
    expect(isSamePollPayload([{ id: 1 }], [{ id: 1 }])).toBe(true);
    expect(isSamePollPayload([{ id: 1 }], [{ id: 1 }, { id: 2 }])).toBe(false);
    // null/undefined и пустые значения.
    expect(isSamePollPayload(null, null)).toBe(true);
    expect(isSamePollPayload([], [])).toBe(true);
    expect(isSamePollPayload(null, [])).toBe(false);
  });
});
