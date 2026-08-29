import { act, renderHook, waitFor } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';

const testState = vi.hoisted(() => ({
  fetchRun: vi.fn(),
  fetchRunNodes: vi.fn(),
  fetchRuntimeSettings: vi.fn(),
  fetchRunAuditCount: vi.fn(),
  messageErrorFrom: vi.fn(),
  writeLastRunId: vi.fn(),
  t: (key: string) => key,
}));

vi.mock('../api', () => ({
  fetchRun: testState.fetchRun,
  fetchRunNodes: testState.fetchRunNodes,
  fetchRuntimeSettings: testState.fetchRuntimeSettings,
  fetchRunAuditCount: testState.fetchRunAuditCount,
}));

vi.mock('@shared/index', () => ({
  message: { errorFrom: testState.messageErrorFrom },
  writeLastRunId: testState.writeLastRunId,
}));

vi.mock('@shared/lib/useRunPolling', () => ({
  useRunPolling: vi.fn(),
}));

vi.mock('@domains/runtime/lib', () => ({
  isSamePollPayload: (left: unknown, right: unknown) => JSON.stringify(left) === JSON.stringify(right),
}));

vi.mock('react-i18next', () => ({
  useTranslation: () => ({ t: testState.t }),
}));

import { useRunDetail } from './useRunDetail';

type Deferred<T> = {
  promise: Promise<T>;
  resolve: (value: T) => void;
  reject: (error: unknown) => void;
};

function deferred<T>(): Deferred<T> {
  let resolve!: (value: T) => void;
  let reject!: (error: unknown) => void;
  const promise = new Promise<T>((resolvePromise, rejectPromise) => {
    resolve = resolvePromise;
    reject = rejectPromise;
  });
  return { promise, resolve, reject };
}

interface RunBundle {
  run: Deferred<Record<string, unknown>>;
  nodes: Deferred<Array<Record<string, unknown>>>;
  settings: Deferred<Record<string, unknown>>;
  audit: Deferred<{ count: number }>;
}

function bundle(): RunBundle {
  return {
    run: deferred(),
    nodes: deferred(),
    settings: deferred(),
    audit: deferred(),
  };
}

function resolveBundle(value: RunBundle, id: string): void {
  value.run.resolve({ id, status: 'running' });
  value.nodes.resolve([{ id: `${id}-node` }]);
  value.settings.resolve({ owner: id });
  value.audit.resolve({ count: id === 'run-b' ? 2 : 1 });
}

describe('useRunDetail request ownership', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it('lets route B own all state when pending route A resolves last', async () => {
    const runA = bundle();
    const runB = bundle();
    testState.fetchRun.mockImplementation((id: string) => id === 'run-a' ? runA.run.promise : runB.run.promise);
    testState.fetchRunNodes.mockImplementation((id: string) => id === 'run-a' ? runA.nodes.promise : runB.nodes.promise);
    testState.fetchRuntimeSettings
      .mockReturnValueOnce(runA.settings.promise)
      .mockReturnValueOnce(runB.settings.promise);
    testState.fetchRunAuditCount.mockImplementation((id: string) => id === 'run-a' ? runA.audit.promise : runB.audit.promise);
    const { result, rerender } = renderHook(
      ({ runId }) => useRunDetail({ runId }),
      { initialProps: { runId: 'run-a' } },
    );
    await waitFor(() => expect(testState.fetchRun).toHaveBeenCalledWith('run-a', undefined));

    rerender({ runId: 'run-b' });
    await waitFor(() => expect(testState.fetchRun).toHaveBeenCalledWith('run-b', undefined));
    expect(result.current.run).toBeNull();
    expect(result.current.nodes).toEqual([]);
    expect(result.current.loading).toBe(true);

    await act(async () => {
      resolveBundle(runB, 'run-b');
      await Promise.all([runB.run.promise, runB.nodes.promise, runB.settings.promise, runB.audit.promise]);
    });
    await waitFor(() => expect(result.current.run?.id).toBe('run-b'));
    expect(result.current.nodes).toEqual([{ id: 'run-b-node' }]);
    expect(result.current.runtimeSettings).toEqual({ owner: 'run-b' });
    expect(result.current.auditEventsCount).toBe(2);

    await act(async () => {
      resolveBundle(runA, 'run-a');
      await Promise.all([runA.run.promise, runA.nodes.promise, runA.settings.promise, runA.audit.promise]);
    });
    expect(result.current.run?.id).toBe('run-b');
    expect(result.current.nodes).toEqual([{ id: 'run-b-node' }]);
    expect(result.current.runtimeSettings).toEqual({ owner: 'run-b' });
    expect(result.current.auditEventsCount).toBe(2);
    expect(testState.messageErrorFrom).not.toHaveBeenCalled();
  });

  it('does not expose loaded route A data during the route B load', async () => {
    const runA = bundle();
    const runB = bundle();
    testState.fetchRun.mockImplementation((id: string) => id === 'run-a' ? runA.run.promise : runB.run.promise);
    testState.fetchRunNodes.mockImplementation((id: string) => id === 'run-a' ? runA.nodes.promise : runB.nodes.promise);
    testState.fetchRuntimeSettings
      .mockReturnValueOnce(runA.settings.promise)
      .mockReturnValueOnce(runB.settings.promise);
    testState.fetchRunAuditCount.mockImplementation((id: string) => id === 'run-a' ? runA.audit.promise : runB.audit.promise);
    const { result, rerender } = renderHook(
      ({ runId }) => useRunDetail({ runId }),
      { initialProps: { runId: 'run-a' } },
    );
    await act(async () => {
      resolveBundle(runA, 'run-a');
      await Promise.all([runA.run.promise, runA.nodes.promise, runA.settings.promise, runA.audit.promise]);
    });
    await waitFor(() => expect(result.current.run?.id).toBe('run-a'));

    rerender({ runId: 'run-b' });

    expect(result.current.run).toBeNull();
    expect(result.current.nodes).toEqual([]);
    expect(result.current.runtimeSettings).toBeNull();
    expect(result.current.auditEventsCount).toBe(0);
  });

  it('lets the latest same-run reload win and suppresses the older error', async () => {
    const initial = bundle();
    const older = bundle();
    const newer = bundle();
    const queue = [initial, older, newer];
    testState.fetchRun.mockImplementation(() => queue[testState.fetchRun.mock.calls.length - 1]?.run.promise);
    testState.fetchRunNodes.mockImplementation(() => queue[testState.fetchRunNodes.mock.calls.length - 1]?.nodes.promise);
    testState.fetchRuntimeSettings.mockImplementation(() => queue[testState.fetchRuntimeSettings.mock.calls.length - 1]?.settings.promise);
    testState.fetchRunAuditCount.mockImplementation(() => queue[testState.fetchRunAuditCount.mock.calls.length - 1]?.audit.promise);
    const { result } = renderHook(() => useRunDetail({ runId: 'run-a' }));
    await act(async () => {
      resolveBundle(initial, 'initial');
      await Promise.all([initial.run.promise, initial.nodes.promise, initial.settings.promise, initial.audit.promise]);
    });
    await waitFor(() => expect(result.current.run?.id).toBe('initial'));

    let olderCompletion!: Promise<void>;
    let newerCompletion!: Promise<void>;
    act(() => {
      olderCompletion = result.current.reload();
      newerCompletion = result.current.reload();
    });
    await act(async () => {
      resolveBundle(newer, 'newest');
      await newerCompletion;
    });
    expect(result.current.run?.id).toBe('newest');

    await act(async () => {
      older.run.reject(new Error('stale run error'));
      older.nodes.reject(new Error('stale nodes error'));
      older.settings.reject(new Error('stale settings error'));
      older.audit.reject(new Error('stale audit error'));
      await olderCompletion;
    });
    expect(result.current.run?.id).toBe('newest');
    expect(result.current.nodes).toEqual([{ id: 'newest-node' }]);
    expect(testState.messageErrorFrom).not.toHaveBeenCalled();
    expect(result.current.loading).toBe(false);
  });

  it('suppresses completion and errors after unmount', async () => {
    const pending = bundle();
    testState.fetchRun.mockReturnValue(pending.run.promise);
    testState.fetchRunNodes.mockReturnValue(pending.nodes.promise);
    testState.fetchRuntimeSettings.mockReturnValue(pending.settings.promise);
    testState.fetchRunAuditCount.mockReturnValue(pending.audit.promise);
    const { unmount } = renderHook(() => useRunDetail({ runId: 'run-a' }));
    await waitFor(() => expect(testState.fetchRun).toHaveBeenCalledTimes(1));

    unmount();
    await act(async () => {
      pending.run.reject(new Error('stale run error'));
      pending.nodes.reject(new Error('stale nodes error'));
      pending.settings.reject(new Error('stale settings error'));
      pending.audit.reject(new Error('stale audit error'));
      await Promise.allSettled([
        pending.run.promise, pending.nodes.promise, pending.settings.promise, pending.audit.promise,
      ]);
    });

    expect(testState.messageErrorFrom).not.toHaveBeenCalled();
  });

  it('ignores a reload callback captured by an old route without invalidating the new route load', async () => {
    const runA = bundle();
    const runB = bundle();
    testState.fetchRun.mockImplementation((id: string) => id === 'run-a' ? runA.run.promise : runB.run.promise);
    testState.fetchRunNodes.mockImplementation((id: string) => id === 'run-a' ? runA.nodes.promise : runB.nodes.promise);
    testState.fetchRuntimeSettings
      .mockReturnValueOnce(runA.settings.promise)
      .mockReturnValueOnce(runB.settings.promise);
    testState.fetchRunAuditCount.mockImplementation((id: string) => id === 'run-a' ? runA.audit.promise : runB.audit.promise);
    const { result, rerender } = renderHook(
      ({ runId }) => useRunDetail({ runId }),
      { initialProps: { runId: 'run-a' } },
    );
    const staleReload = result.current.reload;
    rerender({ runId: 'run-b' });
    await waitFor(() => expect(testState.fetchRun).toHaveBeenCalledWith('run-b', undefined));

    let staleCompletion!: Promise<void>;
    act(() => {
      staleCompletion = staleReload();
    });

    await act(async () => {
      resolveBundle(runB, 'run-b');
      resolveBundle(runA, 'run-a');
      await Promise.all([
        runB.run.promise, runB.nodes.promise, runB.settings.promise, runB.audit.promise,
        staleCompletion,
      ]);
    });
    expect(testState.fetchRun.mock.calls.filter(([id]) => id === 'run-a')).toHaveLength(1);
    await waitFor(() => expect(result.current.run?.id).toBe('run-b'));
    expect(result.current.loading).toBe(false);
  });

  it('lets a newer silent refresh finish initial loading without losing its full settings request', async () => {
    const initial = bundle();
    const silent = bundle();
    const queue = [initial, silent];
    testState.fetchRun.mockImplementation(() => queue[testState.fetchRun.mock.calls.length - 1]?.run.promise);
    testState.fetchRunNodes.mockImplementation(() => queue[testState.fetchRunNodes.mock.calls.length - 1]?.nodes.promise);
    testState.fetchRuntimeSettings.mockReturnValue(initial.settings.promise);
    testState.fetchRunAuditCount.mockImplementation(() => queue[testState.fetchRunAuditCount.mock.calls.length - 1]?.audit.promise);
    const { result } = renderHook(() => useRunDetail({ runId: 'run-a' }));
    await waitFor(() => expect(testState.fetchRun).toHaveBeenCalledTimes(1));

    let silentCompletion!: Promise<void>;
    act(() => {
      silentCompletion = result.current.reload({ silent: true, includeRuntimeSettings: false });
    });
    await act(async () => {
      resolveBundle(silent, 'silent-latest');
      await silentCompletion;
    });
    expect(result.current.run?.id).toBe('silent-latest');
    expect(result.current.loading).toBe(false);

    await act(async () => {
      resolveBundle(initial, 'initial-stale');
      await Promise.all([initial.run.promise, initial.nodes.promise, initial.settings.promise, initial.audit.promise]);
    });
    expect(result.current.run?.id).toBe('silent-latest');
    expect(result.current.runtimeSettings).toEqual({ owner: 'initial-stale' });
    expect(result.current.loading).toBe(false);
  });

  it('keeps a pending initial full load viable when a newer silent refresh fully fails', async () => {
    const initial = bundle();
    const silent = bundle();
    const queue = [initial, silent];
    testState.fetchRun.mockImplementation(() => queue[testState.fetchRun.mock.calls.length - 1]?.run.promise);
    testState.fetchRunNodes.mockImplementation(() => queue[testState.fetchRunNodes.mock.calls.length - 1]?.nodes.promise);
    testState.fetchRuntimeSettings.mockReturnValue(initial.settings.promise);
    testState.fetchRunAuditCount.mockImplementation(() => queue[testState.fetchRunAuditCount.mock.calls.length - 1]?.audit.promise);
    const { result } = renderHook(() => useRunDetail({ runId: 'run-a' }));
    await waitFor(() => expect(testState.fetchRun).toHaveBeenCalledTimes(1));

    let silentCompletion!: Promise<void>;
    act(() => {
      silentCompletion = result.current.reload({ silent: true, includeRuntimeSettings: false });
    });
    await act(async () => {
      silent.run.reject(new Error('silent run failed'));
      silent.nodes.reject(new Error('silent nodes failed'));
      silent.audit.reject(new Error('silent audit failed'));
      await silentCompletion;
    });

    expect(result.current.run).toBeNull();
    expect(result.current.loading).toBe(true);
    expect(testState.messageErrorFrom).not.toHaveBeenCalled();

    await act(async () => {
      resolveBundle(initial, 'initial-success');
      await Promise.all([initial.run.promise, initial.nodes.promise, initial.settings.promise, initial.audit.promise]);
    });
    expect(result.current.run?.id).toBe('initial-success');
    expect(result.current.runtimeSettings).toEqual({ owner: 'initial-success' });
    expect(result.current.loading).toBe(false);
  });
});
