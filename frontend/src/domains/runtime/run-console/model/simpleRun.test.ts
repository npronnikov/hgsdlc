import { describe, expect, it } from 'vitest';
import { availableRunActions, cause, doneSteps, failureLine, logRows } from './simpleRun';

describe('Simple Mode', () => {
  it('orders steps by instant with subsecond and time zone precision', () => {
    const attempts = ['10:00:00.001Z', '13:00:00+03:00', '10:00:00Z'].map((time, index) => ({
      node_id: String(index), status: 'succeeded', started_at: '2026-02-01T' + time,
    }));
    expect(doneSteps({}, attempts)).toEqual(['1', '2', '0']);
  });

  it('only lists successful actions on the current path', () => {
    const run = { flow_snapshot: { nodes: [{ id: 'check', title: 'Verify' }] } };
    expect(doneSteps(run, [
      { status: 'failed', node_id: 'failed' },
      { status: 'succeeded', current_line: false, node_id: 'old' },
      { status: 'succeeded', node_id: 'first', step_summary_json: '{"actions":["Added CSV"]}' },
      { status: 'succeeded', node_id: 'check', step_summary_json: 'legacy' },
      { status: 'succeeded', node_id: 'check', step_summary_json: { actions: ['password="fake phrase"'] } },
    ])).toEqual(['Added CSV', 'Verify', 'Verify']);
  });

  it.each([
    ['COMMAND_EXECUTION_FAILED', 'Expected length: 2\nReceived length: 12', 'length'],
    ['COMMAND_EXECUTION_FAILED', 'Expected length: 2  ·  Received length: 12', 'length'],
    ['MISSING_EXECUTION_CONTEXT', '', 'missing'],
    ['MISSING_EXECUTION_CONTEXT', 'artifact_ref glob is ambiguous', 'ambiguous'],
    ['MISSING_EXECUTION_CONTEXT', 'artifact_ref glob matched multiple DB records', 'ambiguous'],
    ['COMMAND_EXECUTION_FAILED', 'Expected length: 1 Received length: 3\nExpected length: 2 Received length: 12', 'unknown'],
    ['NODE_VALIDATION_FAILED', 'Required produced artifact missing: main/report.md', 'missingOutput'],
    ['NODE_VALIDATION_FAILED', 'Required produced artifact missing (glob): *.csv', 'missingOutput'],
    ['NODE_VALIDATION_FAILED', 'Required expected_mutation not detected: report.md', 'validation'],
    ['AGENT_SESSION_RESUME_FAILED', '', 'session'],
    ['RUNTIME_CRASHED', 'worker_restart_reconciliation', 'restart'],
    ['WORKSPACE_PREPARATION_FAILED', 'No space left on device', 'disk'],
    ['PUBLISH_REMOTE_CHANGED', '', 'remote'],
    ['PR_CLOSED_WITHOUT_MERGE', '', 'closed'],
    ['COMMAND_EXECUTION_FAILED', '0 tests failed\nError: Permission denied', 'denied'],
    ['RUNTIME_CRASHED', 'Prior ENOSPC issue solved\nworker_restart_reconciliation', 'restart'],
    ['COMMAND_EXECUTION_FAILED', 'Permission denied\nNo space left on device', 'unknown'],
    ['COMMAND_EXECUTION_FAILED', 'Command exited with code 1', 'unknown'],
  ])('classifies %s from confirmed output %s', (code, text, expected) => {
    expect(cause(code, text)).toEqual(expected);
  });

  it.each([
    'bash: line 1: ./sm-local-check/vessels-schema-check: No such file or directory',
    'bash: orders-schema-check: command not found',
    'spawn schema-check ENOENT',
  ])('shows the specific missing file or command in the collapsed error: %s', message => {
    const lines = ['Checking export', 'Error running validator', message];
    const reason = cause('COMMAND_EXECUTION_FAILED', lines.join('\n'));
    expect(reason).toBe('tool');
    expect(failureLine(lines, reason)).toBe(message);
  });

  it('keeps internal blank lines but ignores a trailing delimiter', () => {
    expect(logRows('a\r\n\r\nb\n')).toEqual(['a', '', 'b']);
    expect(logRows('a\r\rb\r')).toEqual(['a', '', 'b']);
    expect(logRows('')).toEqual([]);
  });

  it('keeps recovery primary while busy and never falls back to launching a run without permission', () => {
    const run = { status: 'crashed' };
    const opts = { recovering: true, snapshotBusy: false, canOperate: true };
    const diagnosis = { recoverable: true, retryable: false };
    const { actions, primary } = availableRunActions(run, diagnosis, opts);
    expect(primary).toBe(actions[0]);
    expect(primary).toEqual({ key: 'recover-run', disabled: true });
    expect(availableRunActions(run, diagnosis, { ...opts, canOperate: false }).actions).toEqual([]);
    expect(availableRunActions(run, undefined, opts).primary?.key).toBe('repeat-run');
    expect(availableRunActions({ ...run, debug_mode: true }, undefined, opts).primary).toBeUndefined();
    expect(availableRunActions(run, { recoverable: false, retryable: false }, opts).primary?.key).toBe('repeat-run');
  });
});
