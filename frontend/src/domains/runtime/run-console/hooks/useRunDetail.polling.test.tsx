import { act, renderHook } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const testState = vi.hoisted(() => ({
  fetchRun: vi.fn(),
  fetchRunNodes: vi.fn(),
  fetchRuntimeSettings: vi.fn(),
  fetchRunAuditCount: vi.fn(),
  messageErrorFrom: vi.fn(),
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
  writeLastRunId: vi.fn(),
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

describe('useRunDetail with the real polling scheduler', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    vi.clearAllMocks();
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('does not let a failed immediate poll invalidate the pending successful initial load', async () => {
    const initialRun = deferred<Record<string, unknown>>();
    const initialNodes = deferred<Array<Record<string, unknown>>>();
    const initialSettings = deferred<Record<string, unknown>>();
    const initialAudit = deferred<{ count: number }>();
    const pollRun = deferred<Record<string, unknown>>();
    const pollNodes = deferred<Array<Record<string, unknown>>>();
    const pollAudit = deferred<{ count: number }>();
    testState.fetchRun
      .mockReturnValueOnce(initialRun.promise)
      .mockReturnValueOnce(pollRun.promise);
    testState.fetchRunNodes
      .mockReturnValueOnce(initialNodes.promise)
      .mockReturnValueOnce(pollNodes.promise);
    testState.fetchRuntimeSettings.mockReturnValue(initialSettings.promise);
    testState.fetchRunAuditCount
      .mockReturnValueOnce(initialAudit.promise)
      .mockReturnValueOnce(pollAudit.promise);

    const { result, unmount } = renderHook(() => useRunDetail({ runId: 'run-a' }));
    expect(testState.fetchRun).toHaveBeenCalledTimes(1);

    act(() => {
      vi.runOnlyPendingTimers();
    });
    expect(testState.fetchRun).toHaveBeenCalledTimes(2);
    await act(async () => {
      pollRun.reject(new Error('poll run failed'));
      pollNodes.reject(new Error('poll nodes failed'));
      pollAudit.reject(new Error('poll audit failed'));
      await Promise.allSettled([pollRun.promise, pollNodes.promise, pollAudit.promise]);
      await Promise.resolve();
    });

    expect(result.current.run).toBeNull();
    expect(result.current.loading).toBe(true);
    expect(testState.messageErrorFrom).not.toHaveBeenCalled();

    await act(async () => {
      initialRun.resolve({ id: 'initial-success', status: 'running' });
      initialNodes.resolve([{ id: 'initial-node' }]);
      initialSettings.resolve({ owner: 'initial' });
      initialAudit.resolve({ count: 1 });
      await Promise.all([
        initialRun.promise, initialNodes.promise, initialSettings.promise, initialAudit.promise,
      ]);
    });
    expect(result.current.run?.id).toBe('initial-success');
    expect(result.current.nodes).toEqual([{ id: 'initial-node' }]);
    expect(result.current.runtimeSettings).toEqual({ owner: 'initial' });
    expect(result.current.loading).toBe(false);

    unmount();
  });

  it('does not let a nodes-only immediate poll supersede the pending initial run owner', async () => {
    const initialRun = deferred<Record<string, unknown>>();
    const initialNodes = deferred<Array<Record<string, unknown>>>();
    const initialSettings = deferred<Record<string, unknown>>();
    const initialAudit = deferred<{ count: number }>();
    const pollRun = deferred<Record<string, unknown>>();
    const pollNodes = deferred<Array<Record<string, unknown>>>();
    const pollAudit = deferred<{ count: number }>();
    testState.fetchRun
      .mockReturnValueOnce(initialRun.promise)
      .mockReturnValueOnce(pollRun.promise);
    testState.fetchRunNodes
      .mockReturnValueOnce(initialNodes.promise)
      .mockReturnValueOnce(pollNodes.promise);
    testState.fetchRuntimeSettings.mockReturnValue(initialSettings.promise);
    testState.fetchRunAuditCount
      .mockReturnValueOnce(initialAudit.promise)
      .mockReturnValueOnce(pollAudit.promise);

    const { result, unmount } = renderHook(() => useRunDetail({ runId: 'run-a' }));
    act(() => {
      vi.runOnlyPendingTimers();
    });
    expect(testState.fetchRun).toHaveBeenCalledTimes(2);
    await act(async () => {
      pollRun.reject(new Error('poll run failed'));
      pollNodes.resolve([{ id: 'poll-node-only' }]);
      pollAudit.resolve({ count: 2 });
      await Promise.allSettled([pollRun.promise, pollNodes.promise, pollAudit.promise]);
      await Promise.resolve();
    });

    expect(result.current.run).toBeNull();
    expect(result.current.loading).toBe(true);

    await act(async () => {
      initialRun.resolve({ id: 'initial-success', status: 'running' });
      initialNodes.resolve([{ id: 'initial-node' }]);
      initialSettings.resolve({ owner: 'initial' });
      initialAudit.resolve({ count: 1 });
      await Promise.all([
        initialRun.promise, initialNodes.promise, initialSettings.promise, initialAudit.promise,
      ]);
    });

    expect(result.current.run?.id).toBe('initial-success');
    expect(result.current.nodes).toEqual([{ id: 'initial-node' }]);
    expect(result.current.auditEventsCount).toBe(1);
    expect(result.current.loading).toBe(false);
    unmount();
  });

  it('keeps pending initial nodes and audit viable after a newer terminal run-only poll', async () => {
    const initialRun = deferred<Record<string, unknown>>();
    const initialNodes = deferred<Array<Record<string, unknown>>>();
    const initialSettings = deferred<Record<string, unknown>>();
    const initialAudit = deferred<{ count: number }>();
    const pollRun = deferred<Record<string, unknown>>();
    const pollNodes = deferred<Array<Record<string, unknown>>>();
    const pollAudit = deferred<{ count: number }>();
    testState.fetchRun
      .mockReturnValueOnce(initialRun.promise)
      .mockReturnValueOnce(pollRun.promise);
    testState.fetchRunNodes
      .mockReturnValueOnce(initialNodes.promise)
      .mockReturnValueOnce(pollNodes.promise);
    testState.fetchRuntimeSettings.mockReturnValue(initialSettings.promise);
    testState.fetchRunAuditCount
      .mockReturnValueOnce(initialAudit.promise)
      .mockReturnValueOnce(pollAudit.promise);

    const { result, unmount } = renderHook(() => useRunDetail({ runId: 'run-a' }));
    act(() => {
      vi.runOnlyPendingTimers();
    });
    await act(async () => {
      pollRun.resolve({ id: 'run-a', status: 'completed' });
      pollNodes.reject(new Error('terminal poll nodes failed'));
      pollAudit.reject(new Error('terminal poll audit failed'));
      await Promise.allSettled([pollRun.promise, pollNodes.promise, pollAudit.promise]);
      await Promise.resolve();
    });

    expect(result.current.run).toEqual({ id: 'run-a', status: 'completed' });
    expect(result.current.nodes).toEqual([]);
    expect(result.current.auditEventsCount).toBe(0);
    expect(result.current.loading).toBe(false);

    await act(async () => {
      initialRun.resolve({ id: 'run-a', status: 'running' });
      initialNodes.resolve([{ id: 'initial-node' }]);
      initialSettings.resolve({ owner: 'initial' });
      initialAudit.resolve({ count: 7 });
      await Promise.all([
        initialRun.promise, initialNodes.promise, initialSettings.promise, initialAudit.promise,
      ]);
    });

    expect(result.current.run).toEqual({ id: 'run-a', status: 'completed' });
    expect(result.current.nodes).toEqual([{ id: 'initial-node' }]);
    expect(result.current.auditEventsCount).toBe(7);
    expect(result.current.loading).toBe(false);
    unmount();
  });
});
