import test from 'node:test';
import assert from 'node:assert/strict';
import {
  formatTokenCount,
  resolveRunType,
  formatRunIdLabel,
  resolveRunProjectName,
  resolveWorkflowConfigAgent,
  normalizeSearch,
  nodeTimelineColor,
  formatDuration,
  formatNodeExecutionDuration,
  isSamePollPayload,
} from './runConsoleFormat.js';

test('runConsoleFormat helpers', async (t) => {
  await t.test('formatTokenCount', () => {
    assert.equal(formatTokenCount(1234), '1,234');
    assert.equal(formatTokenCount('not-a-number'), '—');
  });

  await t.test('resolveRunType', () => {
    assert.equal(resolveRunType({ flow_canonical_name: 'benchmark:foo' }), 'benchmark');
    assert.equal(resolveRunType({ debug_mode: true }), 'debug');
    assert.equal(resolveRunType({}), 'production');
  });

  await t.test('formatRunIdLabel', () => {
    assert.equal(formatRunIdLabel({ run_id: 'r1' }), '[production]: r1');
    assert.equal(formatRunIdLabel(null), '[production]: —');
  });

  await t.test('resolveRunProjectName precedence', () => {
    assert.equal(resolveRunProjectName({ project_name: 'P' }, 'explicit'), 'explicit');
    assert.equal(resolveRunProjectName({ project_name: 'P' }, null), 'P');
    assert.equal(resolveRunProjectName({}, null), '—');
  });

  await t.test('resolveWorkflowConfigAgent from object/string/fallback', () => {
    assert.equal(resolveWorkflowConfigAgent({ flow_snapshot: { coding_agent: 'claude' } }), 'claude');
    assert.equal(resolveWorkflowConfigAgent({ flow_snapshot: '{"codingAgent":"qwen"}' }), 'qwen');
    assert.equal(resolveWorkflowConfigAgent({ flow_snapshot: 'broken{', coding_agent: 'gc' }), '—');
    assert.equal(resolveWorkflowConfigAgent({ coding_agent: 'gc' }), 'gc');
  });

  await t.test('normalizeSearch', () => {
    assert.equal(normalizeSearch('  Hello World '), 'hello world');
    assert.equal(normalizeSearch(null), '');
  });

  await t.test('nodeTimelineColor', () => {
    assert.equal(nodeTimelineColor('succeeded'), '#16a34a');
    assert.equal(nodeTimelineColor('failed'), '#dc2626');
    assert.equal(nodeTimelineColor('running'), '#2563eb');
    assert.equal(nodeTimelineColor('unknown'), '#d4d4d8');
  });

  await t.test('formatDuration', () => {
    assert.equal(formatDuration(65), '1:05');
    assert.equal(formatDuration(3661), '1:01:01');
    assert.equal(formatDuration(-10), '0:00');
  });

  await t.test('formatNodeExecutionDuration', () => {
    const exec = { started_at: '2024-01-01T00:00:00Z', finished_at: '2024-01-01T00:01:05Z' };
    assert.equal(formatNodeExecutionDuration(exec, Date.now()), '1:05');
    assert.equal(formatNodeExecutionDuration({}, Date.now()), '—');
  });

  await t.test('isSamePollPayload', () => {
    // Идентичная ссылка.
    const ref = { a: 1 };
    assert.equal(isSamePollPayload(ref, ref), true);
    // Структурно равные, но разные ссылки → true (поллинг пропустит setState).
    assert.equal(isSamePollPayload({ a: 1, b: [1, 2] }, { a: 1, b: [1, 2] }), true);
    // Различающиеся значения → false (нужно обновить).
    assert.equal(isSamePollPayload({ status: 'running' }, { status: 'succeeded' }), false);
    // Массивы нод.
    assert.equal(isSamePollPayload([{ id: 1 }], [{ id: 1 }]), true);
    assert.equal(isSamePollPayload([{ id: 1 }], [{ id: 1 }, { id: 2 }]), false);
    // null/undefined и пустые значения.
    assert.equal(isSamePollPayload(null, null), true);
    assert.equal(isSamePollPayload([], []), true);
    assert.equal(isSamePollPayload(null, []), false);
  });
});
