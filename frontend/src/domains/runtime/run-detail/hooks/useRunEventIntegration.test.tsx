import { act, renderHook } from '@testing-library/react';
import type { PropsWithChildren } from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { apiRequest } from '@shared/index';
import { RunEventSessionContext } from '@shared/auth/RunEventSessionContext';
import { streamSseEvents } from '@shared/api/sse';
import type { RunProjection } from '@shared/lib/runEventFeed';
import { useRunSectionRefresh } from '@shared/lib/useRunSectionRefresh';
import { useRunPolling } from './useRunPolling';

vi.mock('@shared/index', async () => ({ ...await vi.importActual('@shared/index'), apiRequest: vi.fn() }));
vi.mock('@shared/api/sse', async () => ({ ...await vi.importActual('@shared/api/sse'), streamSseEvents: vi.fn() }));

function projection(revision: number, patch: Partial<RunProjection> = {}): RunProjection {
  return { schemaVersion: 1, runId: 'run-1', projectId: 'p', projectName: 'Project', revision,
    resourceVersion: revision, status: 'RUNNING', currentNodeId: 'node-1', queuedReason: null, queuedGateId: null,
    createdAt: '2026-12-01T10:00:00Z', startedAt: null, finishedAt: null, clearedAt: null,
    createdBy: 'alice', flowCanonicalName: 'flow@1', launchSource: 'RUN_CONSOLE', debugMode: false,
    targetBranch: 'main', workBranch: 'run-1', publishMode: 'LOCAL', publishStatus: 'PENDING',
    publishErrorStep: null, errorCode: null, workerId: 'worker_solo', featureRequestPreview: 'Task',
    currentGate: null, attempts: [], attemptsComplete: true, repositories: [], repositoriesComplete: true, ...patch };
}

const wrapper = ({ children }: PropsWithChildren) => <RunEventSessionContext.Provider value="session">{children}</RunEventSessionContext.Provider>;

async function tick(ms: number): Promise<void> {
  await act(async () => { await vi.advanceTimersByTimeAsync(ms); });
}

let connect: Parameters<typeof streamSseEvents>[0];
let disconnect: () => void;
function emit(event: string, value: unknown): void {
  act(() => connect.onEvent({ event, data: JSON.stringify(value) }));
}
function snapshot(run: RunProjection, complete = true, part = 0): void {
  emit('run.snapshot', { schemaVersion: 1, snapshotId: 'snapshot', complete, part, runs: [run] });
}

beforeEach(() => {
  vi.useFakeTimers();
  vi.mocked(apiRequest).mockReset();
  vi.mocked(streamSseEvents).mockReset().mockImplementation((options) => {
    connect = options;
    return new Promise((resolve) => {
      disconnect = () => resolve('closed');
      options.signal.addEventListener('abort', disconnect, { once: true });
    });
  });
});
afterEach(() => vi.useRealTimers());

describe('live Run detail subscription', () => {
  it('uses compatibility polling until the complete snapshot, then updates directly with no Run GETs and resumes on connection loss', async () => {
    vi.mocked(apiRequest).mockImplementation(async (path) => path.endsWith('/nodes') ? [] : {
      run_id: 'run-1', status: 'running', resource_version: 1, flow_snapshot: { nodes: ['node'] },
    });
    const { result, unmount } = renderHook(() => useRunPolling('run-1'), { wrapper });
    await tick(0);
    expect(vi.mocked(apiRequest)).toHaveBeenCalledTimes(2);
    snapshot(projection(2), false);
    await tick(5_000);
    expect(vi.mocked(apiRequest)).toHaveBeenCalledTimes(4);
    snapshot(projection(2), true, 1);
    emit('run.updated', projection(3, { status: 'QUEUED', changes: ['RUN_CHANGED'] }));
    expect(result.current.run).toMatchObject({ status: 'queued', flow_snapshot: { nodes: ['node'] } });
    await tick(10_000);
    expect(vi.mocked(apiRequest)).toHaveBeenCalledTimes(4);
    await act(async () => { disconnect(); await Promise.resolve(); });
    await tick(5_100);
    expect(vi.mocked(apiRequest).mock.calls.length).toBeGreaterThan(4);
    unmount();
  });

  it('overlays newer SSE state on an in-flight older REST response while preserving rich graph and gate metadata', async () => {
    let resolveRun!: (value: unknown) => void;
    const pending = new Promise((resolve) => { resolveRun = resolve; });
    vi.mocked(apiRequest).mockImplementation(async (path) => path.endsWith('/nodes') ? [] : pending);
    const { result, unmount } = renderHook(() => useRunPolling('run-1'), { wrapper });
    await tick(0);
    const gate = { gateId: 'gate-1', nodeExecutionId: 'a', nodeId: 'gate', gateKind: 'HUMAN_INPUT',
      status: 'AWAITING_INPUT', assigneeRole: 'QA', openedAt: 'now', closedAt: null, resourceVersion: 2 };
    snapshot(projection(5, { status: 'WAITING_GATE', currentGate: gate }));
    await act(async () => { resolveRun({ run_id: 'run-1', status: 'running', resource_version: 1,
      flow_snapshot: { nodes: ['rich'] }, current_gate: { gate_id: 'gate-1', payload: { user_instructions: 'Answer' }, resource_version: 1 } }); await Promise.resolve(); });
    expect(result.current.run).toMatchObject({ status: 'waiting_gate', resource_version: 5,
      flow_snapshot: { nodes: ['rich'] }, current_gate: { gate_id: 'gate-1', resource_version: 2, payload: { user_instructions: 'Answer' } } });
    emit('run.removed', { schemaVersion: 1, runId: 'run-1', revision: 6 });
    expect(result.current.run).toBeNull();
    expect(result.current.nodeExecutions).toEqual([]);
    emit('run.updated', projection(5));
    expect(result.current.run).toBeNull();
    unmount();
  });

  it('shares the selected Run stream with a PR section and only refreshes the PR endpoint on new observations', async () => {
    vi.mocked(apiRequest).mockImplementation(async (path) => path.endsWith('/nodes') ? [] : {
      run_id: 'run-1', status: 'running', resource_version: 1, flow_snapshot: { nodes: ['node'] },
    });
    const fetchPr = vi.fn(async () => {});
    const { unmount } = renderHook(() => {
      useRunPolling('run-1');
      return useRunSectionRefresh(fetchPr, { runId: 'run-1', section: 'pullRequests', intervalMs: 2_000 });
    }, { wrapper });
    await tick(0);
    const sectionRevisions = { schemaVersion: 1 as const, gate: 0, audit: 0, externalGate: 0, outboundHooks: 0, pullRequests: 1 };
    snapshot(projection(1, { sectionRevisions }));
    await tick(0);
    const calls = fetchPr.mock.calls.length;
    expect(vi.mocked(streamSseEvents)).toHaveBeenCalledTimes(1);
    emit('run.updated', projection(2, { resourceVersion: 1, changes: ['REPOSITORY_CHANGED'],
      sectionRevisions: { ...sectionRevisions, pullRequests: 2 } }));
    await tick(2_000);
    expect(fetchPr).toHaveBeenCalledTimes(calls + 1);
    expect(vi.mocked(apiRequest)).toHaveBeenCalledTimes(2);
    unmount();
  });
});
