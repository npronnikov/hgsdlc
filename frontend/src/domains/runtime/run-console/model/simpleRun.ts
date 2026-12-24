import type { NodeExecutionLike, RunLike } from '@domains/runtime/run-detail';
import { isRunActive, isRunTerminal } from '@shared/lib/ACTIVE_RUN_STATUSES';

export interface RunAction {
  key: 'retry-node' | 'recover-run' | 'retry-publish' | 'repeat-run' | 'failure-snapshot' | 'stop';
  disabled?: boolean;
}

interface Continuation {
  retryable: boolean;
  recoverable: boolean;
  republishable?: boolean;
}

export function availableRunActions(run: RunLike, diagnosis: Continuation | undefined,
  { recovering, snapshotBusy, canOperate }: { recovering: boolean; snapshotBusy: boolean; canOperate: boolean }) {
  const actions: RunAction[] = [];
  if (canOperate) {
    if (!run.cleared_at) {
      if (run.status === 'publish_failed' && diagnosis?.republishable) actions.push({ key: 'retry-publish' });
      if (run.status === 'crashed' && diagnosis?.recoverable) actions.push({ key: 'recover-run', disabled: recovering });
      if (run.status === 'failed' && diagnosis?.retryable) actions.push({ key: 'retry-node' });
    }
    if (run.status === 'failed' && !run.cleared_at && (run.failure_snapshot_available === true || run.failure_snapshot_available === null)) {
      actions.push({ key: 'failure-snapshot', disabled: snapshotBusy || run.failure_snapshot_available === null });
    }
    if (isRunTerminal(run.status) && !run.debug_mode) {
      actions.push({ key: 'repeat-run' });
    }
    if (isRunActive(run.status) && run.status !== 'stopping') actions.push({ key: 'stop' });
  }
  // Keep the intended recovery visible while it is busy. Never promote a new launch in its place.
  return { actions, primary: actions.find(action => action.key !== 'failure-snapshot' && action.key !== 'stop') };
}

export type Attempt = NodeExecutionLike;
export function nodeTitle(run: RunLike, id?: string) {
  const node = run.flow_snapshot?.nodes?.find(item => item.id === id);
  return String(node?.title || id || '');
}

export function doneSteps(run: RunLike, nodes: Attempt[]) {
  return nodes.filter(n => n.status === 'succeeded' && n.current_line !== false && n.node_kind !== 'terminal')
    .sort((a, b) => (Date.parse(a.started_at ?? '') || 0) - (Date.parse(b.started_at ?? '') || 0))
    .flatMap(n => {
      if (['human_input', 'human_approval'].includes(n.node_kind || '')) return [nodeTitle(run, n.node_id)];
      try {
        const summary = typeof n.step_summary_json === 'string' ? JSON.parse(n.step_summary_json) : n.step_summary_json;
        const actions = Array.isArray(summary?.actions) ? summary.actions.filter((a: unknown) => typeof a === 'string' && a) : [];
        // Older servers can still return unredacted actions. Suppress the whole action on a credential binding.
        // Adjacent entries can be continuations of a quoted value. In that case use the node title.
        const sensitive = /(?:password|passwd|secret|token|api[_-]?key|authorization|cookie)["']?\s*[:=]|-----BEGIN .*PRIVATE KEY-----/i;
        if (actions.length && !actions.some((action: string) => sensitive.test(action))) return actions as string[];
      } catch { /* Older agents sometimes wrote plain text instead of a JSON summary. */ }
      return [nodeTitle(run, n.node_id)];
    }).filter(Boolean);
}

export function logRows(text: string) {
  return text ? text.replace(/(?:\r\n|[\r\n])$/, '').split(/\r\n|[\r\n]/) : [];
}

const missingTool = /command not found|: not found\b|no such file or directory|\bENOENT\b/i;

export function confirmedCause(code: string | null | undefined, text: string) {
  if (code === 'NODE_VALIDATION_FAILED') {
    return /Required produced artifact missing\b/i.test(text) ? 'missingOutput' : 'validation';
  }
  if (code === 'MISSING_EXECUTION_CONTEXT') return /glob (?:matched multiple|is ambiguous)/i.test(text) ? 'ambiguous' : 'missing';
  if (code === 'RUNTIME_CRASHED' && /^(?:reason\s*=\s*)?(?:worker|backend)_restart_reconciliation$/m.test(text)) return 'restart';
  if (code === 'WORKSPACE_PREPARATION_FAILED' && /no space left on device/i.test(text)) return 'disk';
  const known: Record<string, string> = {
    AGENT_SESSION_RESUME_FAILED: 'session',
    PR_CLOSED_WITHOUT_MERGE: 'closed', PUBLISH_REMOTE_CHANGED: 'remote',
    CHECKOUT_FAILED: 'checkout', WORKSPACE_PREPARATION_FAILED: 'workspace', RUN_WORKSPACE_UNUSABLE: 'workspace',
    RUN_START_REJECTED: 'workspace', RUN_START_INTERRUPTED: 'workspace',
    RUNTIME_CRASHED: 'crash', PUBLISH_PUSH_UNKNOWN: 'push', PUBLISH_PUSH_UNCONFIRMED: 'push',
  };
  return code && Object.hasOwn(known, code) ? known[code] : undefined;
}

export function lengthFailure(text: string) {
  const relevant = logRows(text).filter(line => !/\b(solved|resolved|prior|warning)\b/i.test(line)).join('\n');
  const matches = [...relevant.matchAll(/expected length:\s*(\d+)\s+(?:·\s+)?received length:\s*(\d+)/gi)];
  const first = matches[0];
  if (!first || matches.some(m => m[1] !== first[1] || m[2] !== first[2])) return;
  return { expected: first[1], actual: first[2], sample: first[0] };
}

export function cause(code: string | null | undefined, text: string) {
  const confirmed = confirmedCause(code, text);
  if (confirmed) return confirmed;
  const relevant = logRows(text).filter(line => !/(?:\bsolved\b|\bresolved\b|\bprior\b|\bwarning\b)/i.test(line))
    .map(line => line.replace(/\b(?:(?:0|no)\s+tests?\s+failed|tests?\s+failed\s*[:=]\s*0)\b/gi, '')).join('\n');
  const matches = [
    /no space left on device|\bENOSPC\b/i.test(relevant) && 'disk',
    missingTool.test(relevant) && 'tool',
    /permission denied/i.test(relevant) && 'denied',
    lengthFailure(relevant) ? 'length'
      : /tests? failed|AssertionError|\bFAIL\s+\S/i.test(relevant) && 'test',
  ].filter(Boolean);
  if (matches.length === 1) return String(matches[0]);
  return 'unknown';
}

export function failureLine(lines: string[], reason: ReturnType<typeof cause>) {
  const pattern = reason === 'tool' ? missingTool : reason === 'denied' ? /permission denied/i
    : reason === 'disk' ? /ENOSPC|no space left/i : reason === 'restart' ? /restart_reconciliation/
    : reason === 'length' ? /expected length:/i : /error|fail|expected|denied|not found|missing/i;
  return lines.find(line => pattern.test(line) && !/\b(solved|resolved|prior|warning)\b/i.test(line)) || lines[0] || '';
}
