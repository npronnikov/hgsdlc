import { act, cleanup, renderHook } from '@testing-library/react';
import type { PropsWithChildren } from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { streamSseEvents } from '@shared/api/sse';
import { RunEventSessionContext } from '@shared/auth/RunEventSessionContext';
import type { RunProjection, RunSectionRevisions } from './runEventFeed';
import { useRunSectionRefresh, type RunSectionRefreshReason } from './useRunSectionRefresh';

vi.mock('@shared/api/sse', () => ({ streamSseEvents: vi.fn() }));

type StreamOptions = Parameters<typeof streamSseEvents>[0];
type Stream = { options: StreamOptions; close: (outcome: 'closed' | 'disabled') => void };
const streams: Stream[] = [];
const sectionValues = (patch: Partial<RunSectionRevisions> = {}): RunSectionRevisions => ({
  schemaVersion: 1, gate: 0, audit: 0, externalGate: 0, outboundHooks: 0, pullRequests: 0, ...patch,
});
let session: string;

const wrapper = ({ children }: PropsWithChildren) => <RunEventSessionContext.Provider value={session}>{children}</RunEventSessionContext.Provider>;

function projection(revision: number, sectionRevisions?: RunSectionRevisions): RunProjection {
  return {
    schemaVersion: 1, runId: 'run-1', projectId: 'p', projectName: 'Project', revision, resourceVersion: 1,
    status: 'WAITING_GATE', currentNodeId: 'gate', queuedReason: null, queuedGateId: null,
    createdAt: '2026-12-01T10:00:00Z', startedAt: null, finishedAt: null, clearedAt: null,
    createdBy: 'alice', flowCanonicalName: 'flow@1', launchSource: 'RUN_CONSOLE', debugMode: false,
    targetBranch: 'main', workBranch: 'run-1', publishMode: 'LOCAL', publishStatus: 'PENDING',
    publishErrorStep: null, errorCode: null, workerId: 'worker_solo', featureRequestPreview: 'Task',
    currentGate: null, repositories: [], repositoriesComplete: true, sectionRevisions, changes: ['GATE_CHANGED'],
  };
}

function emit(event: string, value: unknown): void {
  act(() => streams.at(-1)!.options.onEvent({ event, data: JSON.stringify(value) }));
}

function snapshot(value: RunProjection): void {
  emit('run.snapshot', { schemaVersion: 1, snapshotId: 'snapshot', complete: true, part: 0, runs: [value] });
}

async function tick(ms = 0): Promise<void> {
  await act(async () => { await vi.advanceTimersByTimeAsync(ms); });
}

function pendingReads() {
  const pending: Array<{ signal: AbortSignal; reason: RunSectionRefreshReason; resolve: () => void }> = [];
  const fetcher = vi.fn((signal: AbortSignal, reason: RunSectionRefreshReason) =>
    new Promise<void>((resolve) => pending.push({ signal, reason, resolve })));
  return { pending, fetcher };
}

beforeEach(() => {
  streams.length = 0;
  session = 'session-1';
  vi.useFakeTimers();
  vi.spyOn(Math, 'random').mockReturnValue(0.5);
  vi.mocked(streamSseEvents).mockReset().mockImplementation((options) => new Promise((resolve) => {
    streams.push({ options, close: resolve });
    options.signal.addEventListener('abort', () => resolve('closed'), { once: true });
  }));
});

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
  vi.useRealTimers();
});

describe('shared Run section refresh', () => {
  it('coalesces revisions during a slow read, then reloads the latest section once and stops polling', async () => {
    const { pending, fetcher } = pendingReads();
    renderHook(() => useRunSectionRefresh(fetcher, {
      runId: 'run-1', section: 'gate', intervalMs: 1_000,
    }), { wrapper });
    snapshot(projection(1, sectionValues({ gate: 1 })));
    await tick();
    expect(pending).toHaveLength(1);
    emit('run.updated', projection(2, sectionValues({ gate: 2 })));
    emit('run.updated', projection(4, sectionValues({ gate: 3, audit: 4 })));
    emit('run.updated', projection(3, sectionValues({ gate: 3 })));
    await tick(8_000);
    expect(pending).toHaveLength(1);
    expect(pending[0]!.signal.aborted).toBe(false);
    await act(async () => pending[0]!.resolve());
    await tick();
    expect(pending).toHaveLength(2);
    expect(pending[1]!.reason).toBe('event');
    await act(async () => pending[1]!.resolve());
    emit('run.updated', projection(5, sectionValues({ gate: 3, audit: 5 })));
    await tick(3_000);
    expect(pending).toHaveLength(2);
    expect(streams).toHaveLength(1);
  });

  it('keeps polling after an old snapshot or invalid update until another complete snapshot', async () => {
    const fetcher = vi.fn(async () => {});
    renderHook(() => useRunSectionRefresh(fetcher, { runId: 'run-1', section: 'audit', intervalMs: 1_000 }), { wrapper });
    snapshot(projection(1));
    await tick();
    await tick(1_000);
    expect(fetcher).toHaveBeenCalledTimes(2);
    emit('run.updated', projection(2, sectionValues({ audit: 2 })));
    await tick(1_000);
    expect(fetcher).toHaveBeenCalledTimes(3);
    snapshot(projection(2, sectionValues({ audit: 2 })));
    await tick();
    expect(fetcher).toHaveBeenCalledTimes(4);
    await tick(2_000);
    expect(fetcher).toHaveBeenCalledTimes(4);
    emit('run.updated', projection(3, sectionValues({ audit: 4 })));
    await tick();
    await tick(1_000);
    expect(fetcher).toHaveBeenCalledTimes(6);
  });

  it('queues manual refresh behind an in-flight read even without a new revision', async () => {
    const { pending, fetcher } = pendingReads();
    const { result } = renderHook(() => useRunSectionRefresh(fetcher, {
      runId: 'run-1', section: 'gate', intervalMs: 1_000,
    }), { wrapper });
    snapshot(projection(1, sectionValues()));
    await tick();
    let completed = false;
    let manual!: Promise<void>;
    act(() => {
      manual = result.current();
      expect(result.current()).toBe(manual);
      void manual.then(() => { completed = true; });
    });
    expect(pending).toHaveLength(1);
    await act(async () => pending[0]!.resolve());
    expect(pending).toHaveLength(2);
    expect(pending[1]!.reason).toBe('manual');
    expect(completed).toBe(false);
    await act(async () => { pending[1]!.resolve(); await manual; });
    expect(completed).toBe(true);
    await tick(4_000);
    expect(pending).toHaveLength(2);
  });

  it('retries a failed healthy read at the existing interval and stops after success', async () => {
    const fetcher = vi.fn<() => Promise<void>>().mockRejectedValueOnce(new Error('temporary error')).mockResolvedValue(undefined);
    renderHook(() => useRunSectionRefresh(fetcher, {
      runId: 'run-1', section: 'gate', intervalMs: 1_000, repeat: false,
    }), { wrapper });
    snapshot(projection(1, sectionValues({ gate: 1 })));
    await tick();
    expect(fetcher).toHaveBeenCalledTimes(1);
    await tick(999);
    expect(fetcher).toHaveBeenCalledTimes(1);
    await tick(1);
    expect(fetcher).toHaveBeenCalledTimes(2);
    await tick(4_000);
    expect(fetcher).toHaveBeenCalledTimes(2);
  });

  it('cancels the previous resource on selection changes, and clears read state on authorization invalidation', async () => {
    const { pending, fetcher } = pendingReads();
    const onInvalidate = vi.fn();
    const { rerender } = renderHook(({ resourceKey }) => useRunSectionRefresh(fetcher, {
      runId: 'run-1', section: 'gate', resourceKey, intervalMs: 1_000, onInvalidate,
    }), { initialProps: { resourceKey: 'gate-1' }, wrapper });
    snapshot(projection(1, sectionValues()));
    await tick();
    rerender({ resourceKey: 'gate-2' });
    expect(pending[0]!.signal.aborted).toBe(true);
    expect(onInvalidate).not.toHaveBeenCalled();
    await tick();
    expect(pending).toHaveLength(2);
    session = 'session-2';
    rerender({ resourceKey: 'gate-2' });
    expect(onInvalidate).toHaveBeenCalledTimes(1);
    expect(pending[1]!.signal.aborted).toBe(true);
    expect(streams).toHaveLength(2);
    await tick();
    expect(pending).toHaveLength(3);
    await act(async () => { pending[0]!.resolve(); pending[1]!.resolve(); });
    expect(pending).toHaveLength(3);
  });

  it('falls back when a stream closes, invalidates on a following 204, then restores event mode', async () => {
    const { fetcher, pending } = pendingReads();
    const onInvalidate = vi.fn();
    renderHook(() => useRunSectionRefresh(fetcher, {
      runId: 'run-1', section: 'outboundHooks', intervalMs: 2_000, onInvalidate,
    }), { wrapper });
    snapshot(projection(1, sectionValues()));
    await tick();
    await act(async () => { streams[0]!.close('closed'); });
    expect(pending[0]!.signal.aborted).toBe(true);
    await tick();
    expect(pending).toHaveLength(2);
    await tick(1_000);
    expect(streams).toHaveLength(2);
    await act(async () => { streams[1]!.close('disabled'); });
    expect(onInvalidate).toHaveBeenCalledTimes(1);
    expect(pending[1]!.signal.aborted).toBe(true);
    await tick();
    expect(pending).toHaveLength(3);
    await tick(60_000);
    expect(streams).toHaveLength(3);
    snapshot(projection(2, sectionValues({ outboundHooks: 2 })));
    expect(pending[2]!.signal.aborted).toBe(true);
    await tick();
    expect(pending).toHaveLength(4);
    await act(async () => pending[3]!.resolve());
    await tick(8_000);
    expect(pending).toHaveLength(4);
    expect(onInvalidate).toHaveBeenCalledTimes(1);
  });

  it('preserves one initial read with no Run or SSE session, and allows manual refresh when fallback repeat is stopped', async () => {
    const fetcher = vi.fn(async () => {});
    const { result } = renderHook(() => useRunSectionRefresh(fetcher, { section: 'gate', repeat: false, intervalMs: 1_000 }));
    await tick();
    expect(fetcher).toHaveBeenCalledTimes(1);
    await tick(3_000);
    expect(fetcher).toHaveBeenCalledTimes(1);
    await act(async () => { await result.current(); });
    expect(fetcher).toHaveBeenCalledTimes(2);
    expect(streams).toHaveLength(0);
  });
});
