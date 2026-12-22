import { afterEach, describe, expect, it, vi } from 'vitest';
import { streamSseEvents } from '@shared/api/sse';
import { ApiRequestError } from '@shared/api/request';
import { EMPTY_RUN_FEED, RunFeedReducer, runEventPath, subscribeRunFeed, type RunFeedState, type RunProjection } from './runEventFeed';
import { mergeAttemptProjections, mergeRunPage, mergeRunProjection, runDetailChanged } from './runEventProjection';

vi.mock('@shared/api/sse', () => ({ streamSseEvents: vi.fn() }));

const projection = (revision: number, patch: Partial<RunProjection> = {}): RunProjection => ({
  schemaVersion: 1, runId: 'run-1', projectId: 'project', projectName: 'Project', revision,
  status: 'RUNNING', currentNodeId: 'node-1', queuedReason: null, queuedGateId: null,
  createdAt: '2026-12-01T10:00:00Z', startedAt: null, finishedAt: null, clearedAt: null,
  createdBy: 'alice', flowCanonicalName: 'flow@1', launchSource: 'RUN_CONSOLE', debugMode: false,
  targetBranch: 'main', workBranch: 'run-1', publishMode: 'LOCAL', publishStatus: 'PENDING',
  publishErrorStep: null, errorCode: null, workerId: 'worker_solo', featureRequestPreview: 'Task',
  resourceVersion: revision, currentGate: null, repositories: [], repositoriesComplete: true, ...patch,
});
const frame = (event: string, data: unknown) => ({ event, data: JSON.stringify(data) });
const sections = (patch: Partial<NonNullable<RunProjection['sectionRevisions']>> = {}):
NonNullable<RunProjection['sectionRevisions']> => ({
  schemaVersion: 1, gate: 0, audit: 0, externalGate: 0, outboundHooks: 0, pullRequests: 0, ...patch,
});
const snapshot = (runs: RunProjection[], extra: Record<string, unknown> = {}) => frame('run.snapshot', {
  schemaVersion: 1, snapshotId: 'snap', part: 0, complete: true, runs, ...extra,
});

const unsubscribe: Array<() => void> = [];
afterEach(() => {
  unsubscribe.splice(0).forEach((close) => close());
  vi.restoreAllMocks();
  vi.useRealTimers();
});

function subscriber(session: string, path: string, states: RunFeedState[]) {
  const close = subscribeRunFeed(session, path, true, (state) => states.push(state));
  unsubscribe.push(close);
  return close;
}

function pendingStreams() {
  const calls: Parameters<typeof streamSseEvents>[0][] = [];
  vi.mocked(streamSseEvents).mockReset().mockImplementation((options) => {
    calls.push(options);
    return new Promise((resolve) => options.signal.addEventListener('abort', () => resolve('closed'), { once: true }));
  });
  return calls;
}

describe('Run event reducer', () => {
  it('only applies a complete multipart snapshot and ignores duplicate and stale revisions', () => {
    const reducer = new RunFeedReducer(true);
    expect(reducer.accept(snapshot([projection(2)], { complete: false }))).toBe(EMPTY_RUN_FEED);
    const ready = reducer.accept(snapshot([projection(1, { runId: 'run-2' })], { part: 1 }));
    expect(ready.ready).toBe(true);
    expect(ready.runs.map((run) => run.runId)).toEqual(['run-1', 'run-2']);
    const updated = reducer.accept(frame('run.updated', projection(3, { status: 'WAITING_GATE' })));
    expect(updated.runs[0]?.status).toBe('WAITING_GATE');
    expect(reducer.accept(frame('run.updated', projection(2)))).toBe(updated);
    expect(reducer.accept(frame('run.updated', projection(3)))).toBe(updated);
    expect(reducer.accept(frame('run.removed', { schemaVersion: 1, runId: 'run-1', revision: 4 })).runs.map((r) => r.runId)).toEqual(['run-2']);
    expect(reducer.accept(frame('run.updated', projection(3))).runs.map((r) => r.runId)).toEqual(['run-2']);
    expect(reducer.accept(snapshot([projection(3)])).runs).toEqual([]);
  });

  it('preserves ordered page membership and counts from grouped snapshots', () => {
    const reducer = new RunFeedReducer(false);
    const first = reducer.accept(snapshot([projection(1)], { counts: { total: 12, byStatus: { RUNNING: 12 } } }));
    expect(first.counts?.total).toBe(12);
    expect(reducer.accept(frame('run.updated', projection(2, { runId: 'outside' })))).toBe(first);
    const page = reducer.accept(snapshot([projection(3, { runId: 'run-2' })], {
      snapshotId: 'next', counts: { total: 11, byStatus: { RUNNING: 11 } },
    }));
    expect(page.runs.map((r) => r.runId)).toEqual(['run-2']);
    expect(page.counts?.total).toBe(11);
  });

  it('rejects deltas during an incomplete snapshot and accepts an authoritative overview', () => {
    const reducer = new RunFeedReducer(true);
    reducer.accept(snapshot([], { complete: false }));
    expect(() => reducer.accept(frame('run.updated', projection(1)))).toThrow('before snapshot');
    expect(() => reducer.accept(snapshot([], { part: 2 }))).toThrow('Incomplete Run snapshot');
    const overview = { metrics: { active_runs: 3 }, recent_runs: [], gate_inbox: [] };
    expect(new RunFeedReducer(false).accept(snapshot([], { overview })).overview).toEqual(overview);
    expect(() => reducer.accept(frame('run.resync-required', { schemaVersion: 1 }))).toThrow('resynchronization');
  });

  it('creates consistent query paths for equivalent scopes', () => {
    expect(runEventPath({ runIds: ['b', 'a', 'a'], statuses: ['failed', 'completed'], projectIds: ['p'] }))
      .toBe('/events/runs?runId=a&runId=b&projectId=p&status=completed%2Cfailed');
    expect(runEventPath({ view: 'overview' })).toBe('/events/runs?view=overview');
  });

  it('uses the complete section projection to retain coalesced changes and ignores older updates', () => {
    const reducer = new RunFeedReducer(true);
    expect(reducer.accept(snapshot([projection(2, { sectionRevisions: sections({ gate: 2 }) })],
      { complete: false }))).toBe(EMPTY_RUN_FEED);
    const ready = reducer.accept(snapshot([], { part: 1 }));
    expect(ready.sectionReadyRunIds).toEqual(['run-1']);
    const next = reducer.accept(frame('run.updated', projection(4, { changes: ['GATE_CHANGED'],
      sectionRevisions: sections({ gate: 3, audit: 4 }) })));
    expect(next.sectionReadyRunIds).toEqual(['run-1']);
    expect(next.runs[0]?.sectionRevisions).toMatchObject({ gate: 3, audit: 4 });
    expect(reducer.accept(frame('run.updated', projection(3, { sectionRevisions: sections({ gate: 3 }) })))).toBe(next);
  });

  it('does not trust sections in old or malformed projections until another complete snapshot', () => {
    const reducer = new RunFeedReducer(true);
    expect(reducer.accept(snapshot([projection(1)])).sectionReadyRunIds).toEqual([]);
    expect(reducer.accept(frame('run.updated', projection(2, { sectionRevisions: sections({ gate: 2 }) })))
      .sectionReadyRunIds).toEqual([]);
    expect(reducer.accept(snapshot([projection(2, { sectionRevisions: sections({ gate: 2 }) })]))
      .sectionReadyRunIds).toEqual(['run-1']);
    const invalid = reducer.accept(frame('run.updated', projection(3, { sectionRevisions: sections({ audit: 4 }) })));
    expect(invalid.ready).toBe(true);
    expect(invalid.runs[0]?.sectionRevisions).toBeUndefined();
    expect(invalid.sectionReadyRunIds).toEqual([]);
    expect(reducer.accept(frame('run.updated', projection(4, { sectionRevisions: sections({ gate: 2, audit: 4 }) })))
      .sectionReadyRunIds).toEqual([]);
    expect(reducer.accept(snapshot([projection(4, { sectionRevisions: sections({ gate: 2, audit: 4 }) })]))
      .sectionReadyRunIds).toEqual(['run-1']);
    const regressed = reducer.accept(frame('run.updated', projection(5, { sectionRevisions: sections({ gate: 1, audit: 4 }) })));
    expect(regressed.ready).toBe(true);
    expect(regressed.sectionReadyRunIds).toEqual([]);
  });
});

describe('Run projection merging', () => {
  it('keeps rich fields while updating safe Run/Gate/attempt representations', () => {
    const p = projection(4, { currentGate: { gateId: 'gate-1', nodeExecutionId: 'attempt', nodeId: 'node',
      gateKind: 'HUMAN_INPUT', status: 'AWAITING_INPUT', assigneeRole: 'QA', openedAt: 'now', closedAt: null, resourceVersion: 3 },
      repositories: [{ alias: 'main', publishStatus: 'SUCCEEDED', pushStatus: 'SUCCEEDED', prStatus: null,
        publishCommitSha: 'sha', prNumber: null, resourceVersion: 1 }], attemptsComplete: true,
      attempts: [{ nodeExecutionId: 'attempt', nodeId: 'node', nodeKind: 'ai', attemptNo: 1,
        status: 'SUCCEEDED', currentLine: true, startedAt: 'now', finishedAt: 'later', errorCode: null,
        requestedModel: 'm', effectiveModel: 'm', resourceVersion: 3 }] });
    const merged = mergeRunProjection({ run_id: 'run-1', status: 'queued', resource_version: 2,
      feature_request: 'Full task', flow_snapshot: { nodes: ['node'] },
      current_gate: { gate_id: 'gate-1', payload: { user_instructions: 'Answer' }, resource_version: 2 },
      repositories: [{ alias: 'main', repo_url: 'https://repo' }] }, p);
    expect(merged).toMatchObject({ status: 'running', feature_request: 'Full task', flow_snapshot: { nodes: ['node'] },
      current_gate: { gate_id: 'gate-1', status: 'awaiting_input', resource_version: 3, payload: { user_instructions: 'Answer' } },
      repositories: [{ repo_url: 'https://repo', publish_status: 'succeeded' }] });
    expect(mergeAttemptProjections([{ node_execution_id: 'attempt', status: 'queued', step_summary_json: 'detail' }], p))
      .toMatchObject([{ status: 'succeeded', step_summary_json: 'detail' }]);
    expect(mergeRunProjection(merged, projection(5, { currentGate: null })).current_gate).toBeNull();
  });

  it('does not drop older history in a capped attempt projection or overwrite newer REST versions', () => {
    const old = [{ node_execution_id: 'old', status: 'succeeded', resource_version: 5 }];
    expect(mergeAttemptProjections(old, projection(6, { attempts: [], attemptsComplete: false }))).toEqual(old);
    const rest = { run_id: 'run-1', status: 'completed', resource_version: 8 };
    expect(mergeRunProjection(rest, projection(6))).toBe(rest);
    expect(mergeRunPage([rest], [projection(10)])).toHaveLength(1);
    expect(runDetailChanged(projection(5), projection(6, { resourceVersion: 5, changes: ['RUN_CHANGED'] }))).toBe(true);
    expect(runDetailChanged(projection(5), projection(6, { changes: ['AUDIT_CHANGED'] }))).toBe(false);
  });

  it('refreshes real repository changes but skips an observation-only PR event', () => {
    const first = projection(1, { sectionRevisions: sections({ pullRequests: 1 }), resourceVersion: 1,
      repositories: [{ alias: 'main', publishStatus: 'SUCCEEDED', pushStatus: 'SUCCEEDED', prStatus: 'CREATED',
        publishCommitSha: 'sha', prNumber: 1, resourceVersion: 1 }] });
    const observed = { ...first, revision: 2, changes: ['REPOSITORY_CHANGED'],
      sectionRevisions: sections({ pullRequests: 2 }) };
    expect(runDetailChanged(first, observed)).toBe(false);
    expect(runDetailChanged(first, { ...observed, sectionRevisions: undefined })).toBe(true);
    expect(runDetailChanged(first, { ...observed, changes: ['RUN_CHANGED'] })).toBe(true);
    // The local change kind may be from an earlier notification than the actual projection.
    expect(runDetailChanged(first, { ...observed, changes: ['GATE_CHANGED'],
      repositories: [{ ...first.repositories[0]!, prNumber: 3, resourceVersion: 2 }] })).toBe(true);
  });
});

describe('shared stream subscriptions', () => {
  it('shares an authorized scope and aborts when its last consumer leaves', async () => {
    const calls = pendingStreams();
    const first: RunFeedState[] = [], second: RunFeedState[] = [];
    const closeFirst = subscriber('session', '/events/runs?runId=run-1', first);
    const closeSecond = subscriber('session', '/events/runs?runId=run-1', second);
    expect(calls).toHaveLength(1);
    calls[0]!.onEvent(snapshot([projection(1)], { complete: false }));
    expect(first.at(-1)?.ready).toBe(false);
    calls[0]!.onEvent(snapshot([], { part: 1 }));
    expect(first.at(-1)?.runs[0]?.revision).toBe(1);
    expect(second.at(-1)).toBe(first.at(-1));
    closeFirst();
    expect(calls[0]!.signal.aborted).toBe(false);
    closeSecond();
    expect(calls[0]!.signal.aborted).toBe(true);
    const renewed: RunFeedState[] = [];
    subscriber('new-session', '/events/runs?runId=run-1', renewed);
    expect(renewed.at(-1)).toBe(EMPTY_RUN_FEED);
    expect(calls).toHaveLength(2);
    await Promise.resolve();
  });

  it('invalidates previously delivered protected data when the server revokes the scope', async () => {
    let deliver!: (message: Parameters<Parameters<typeof streamSseEvents>[0]['onEvent']>[0]) => void;
    vi.mocked(streamSseEvents).mockReset().mockImplementation((options) => new Promise((resolve, reject) => {
      deliver = (message) => {
        try { options.onEvent(message); } catch (error) { reject(error); }
      };
      options.signal.addEventListener('abort', () => resolve('closed'), { once: true });
    }));
    const states: RunFeedState[] = [];
    subscriber('session', '/events/runs?runId=run-1', states);
    deliver(snapshot([projection(2)]));
    expect(states.at(-1)?.runs).toHaveLength(1);
    deliver(frame('run.resync-required', { schemaVersion: 1, reason: 'SCOPE_CHANGED' }));
    await Promise.resolve();
    await Promise.resolve();
    expect(states.at(-1)).toMatchObject({ ready: false, invalidated: true, runs: [] });
  });

  it('keeps compatibility mode on a disabled response and checks again with jitter', async () => {
    vi.useFakeTimers();
    vi.spyOn(Math, 'random').mockReturnValue(0.5);
    vi.mocked(streamSseEvents).mockReset().mockResolvedValue('disabled');
    const states: RunFeedState[] = [];
    subscriber('session', '/events/runs?runId=run-1', states);
    await vi.advanceTimersByTimeAsync(59_999);
    expect(vi.mocked(streamSseEvents)).toHaveBeenCalledTimes(1);
    expect(states.at(-1)?.ready).toBe(false);
    await vi.advanceTimersByTimeAsync(1);
    expect(vi.mocked(streamSseEvents)).toHaveBeenCalledTimes(2);
  });

  it('clears previously authorized data on 204 after a healthy connection', async () => {
    vi.useFakeTimers();
    vi.spyOn(Math, 'random').mockReturnValue(0.5);
    let deliver!: Parameters<typeof streamSseEvents>[0]['onEvent'];
    let disconnect!: () => void;
    vi.mocked(streamSseEvents).mockReset()
      .mockImplementationOnce((options) => new Promise((resolve) => {
        deliver = options.onEvent;
        disconnect = () => resolve('closed');
      }))
      .mockResolvedValue('disabled');
    const states: RunFeedState[] = [];
    subscriber('session', '/events/runs?runId=run-1', states);
    deliver(snapshot([projection(2, { sectionRevisions: sections({ gate: 2 }) })]));
    expect(states.at(-1)?.sectionReadyRunIds).toEqual(['run-1']);
    disconnect();
    await vi.advanceTimersByTimeAsync(1_000);
    expect(states.at(-1)).toMatchObject({ ready: false, invalidated: true, runs: [] });
  });

  it('invalidates protected data on a forbidden reconnect response', async () => {
    vi.useFakeTimers();
    vi.spyOn(Math, 'random').mockReturnValue(0.5);
    let deliver!: Parameters<typeof streamSseEvents>[0]['onEvent'];
    let disconnect!: () => void;
    vi.mocked(streamSseEvents).mockReset()
      .mockImplementationOnce((options) => new Promise((resolve) => {
        deliver = options.onEvent;
        disconnect = () => resolve('closed');
      }))
      .mockRejectedValue(new ApiRequestError('Forbidden', undefined, [], 403));
    const states: RunFeedState[] = [];
    subscriber('session', '/events/runs?runId=run-1', states);
    deliver(snapshot([projection(2)]));
    disconnect();
    await vi.advanceTimersByTimeAsync(1_000);
    expect(states.at(-1)).toMatchObject({ ready: false, invalidated: true, accessDenied: true, runs: [] });
    await vi.advanceTimersByTimeAsync(10_000);
    expect(streamSseEvents).toHaveBeenCalledTimes(2);
  });
});
