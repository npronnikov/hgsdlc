// Слитный сьют: 5 исходных файлов (рецепт merge-suites v2 + канонический мок-харнесс).

import { act, renderHook, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { Modal } from 'antd';
import type { PropsWithChildren } from 'react';
import { ApiRequestError, apiRequest } from '@shared/api/request';
import { streamSseEvents } from '@shared/api/sse';
import { RunEventSessionContext } from '@shared/auth/RunEventSessionContext';
import { fetchRuntimeSettingsLookup, i18n, message } from '@shared/index';
import { useRunPolling } from '@shared/lib/useRunPolling';
import { isSamePollPayload } from '@domains/runtime/lib';
import { ACTIVE_RUN_STATUSES } from '@shared/lib/ACTIVE_RUN_STATUSES';
import {
  cancelRun, fetchProjects, fetchRun, fetchRunAuditCount, fetchRunCreators, fetchRunListCounts,
  fetchRunNodes, fetchRuns, fetchRuntimeSettings, createFailureSnapshot,
  recoverRun, retryPublish, retryRun,
} from '../api';
import { useRunDetail } from './useRunDetail';
import { useRunDetailActions } from './useRunDetailActions';
import { FAILED_GROUP_STATUSES, RUN_LIST_PAGE_SIZE, useRunList } from './useRunList';

// Канонический мок-харнесс run-console-хуков: '../api' и '@domains/runtime/lib' —
// importActual-spread с делегированием реалу по умолчанию (describe переопределяет
// семантику через mockImplementation в своём beforeEach); '@shared/index' — spread с
// перегружаемыми message/writeLastRunId/lookup; antd — spread с перегружаемым Modal.confirm.
// react-i18next НЕ мокается (ассерты переписаны с сырых ключей на i18n.t).

const apiActual = vi.hoisted(() => ({
  fetchRuns: null as null | typeof import('../api')['fetchRuns'],
  fetchRunListCounts: null as null | typeof import('../api')['fetchRunListCounts'],
  fetchRunCreators: null as null | typeof import('../api')['fetchRunCreators'],
  fetchProjects: null as null | typeof import('../api')['fetchProjects'],
  fetchRuntimeSettings: null as null | typeof import('../api')['fetchRuntimeSettings'],
  fetchRun: null as null | typeof import('../api')['fetchRun'],
  fetchRunNodes: null as null | typeof import('../api')['fetchRunNodes'],
  fetchRunAuditCount: null as null | typeof import('../api')['fetchRunAuditCount'],
  cancelRun: null as null | typeof import('../api')['cancelRun'],
  retryPublish: null as null | typeof import('../api')['retryPublish'],
  createFailureSnapshot: null as null | typeof import('../api')['createFailureSnapshot'],
  recoverRun: null as null | typeof import('../api')['recoverRun'],
  retryRun: null as null | typeof import('../api')['retryRun'],
}));
vi.mock('../api', async () => {
  const actual = await vi.importActual<typeof import('../api')>('../api');
  apiActual.fetchRuns = actual.fetchRuns;
  apiActual.fetchRunListCounts = actual.fetchRunListCounts;
  apiActual.fetchRunCreators = actual.fetchRunCreators;
  apiActual.fetchProjects = actual.fetchProjects;
  apiActual.fetchRuntimeSettings = actual.fetchRuntimeSettings;
  apiActual.fetchRun = actual.fetchRun;
  apiActual.fetchRunNodes = actual.fetchRunNodes;
  apiActual.fetchRunAuditCount = actual.fetchRunAuditCount;
  apiActual.cancelRun = actual.cancelRun;
  apiActual.retryPublish = actual.retryPublish;
  apiActual.createFailureSnapshot = actual.createFailureSnapshot;
  apiActual.recoverRun = actual.recoverRun;
  apiActual.retryRun = actual.retryRun;
  return {
    ...actual,
    fetchRuns: vi.fn(),
    fetchRunListCounts: vi.fn(),
    fetchRunCreators: vi.fn(),
    fetchProjects: vi.fn(),
    fetchRuntimeSettings: vi.fn(),
    fetchRun: vi.fn(),
    fetchRunNodes: vi.fn(),
    fetchRunAuditCount: vi.fn(),
    cancelRun: vi.fn(),
    retryPublish: vi.fn(),
    createFailureSnapshot: vi.fn(),
    recoverRun: vi.fn(),
    retryRun: vi.fn(),
  };
});

vi.mock('@shared/api/request', async () => ({ ...await vi.importActual('@shared/api/request'), apiRequest: vi.fn() }));
vi.mock('@shared/api/sse', async () => ({ ...await vi.importActual('@shared/api/sse'), streamSseEvents: vi.fn() }));

vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  return {
    ...actual,
    message: { ...actual.message, error: vi.fn(), errorFrom: vi.fn(), info: vi.fn(), success: vi.fn(), warning: vi.fn() },
    writeLastRunId: vi.fn(),
    fetchRuntimeSettingsLookup: vi.fn(),
  };
});

// useRunPolling: дефолт файла — noop (как в исходных сьютах useRunDetail/adapter:
// реальный планировщик делает немедленный тик и менял бы счётчики вызовов);
// polling-describe делегирует настоящей реализации в своём beforeEach.
const useRunPollingActual = vi.hoisted(() => ({
  useRunPolling: null as null | typeof import('@shared/lib/useRunPolling')['useRunPolling'],
}));
vi.mock('@shared/lib/useRunPolling', async () => {
  const actual = await vi.importActual<typeof import('@shared/lib/useRunPolling')>('@shared/lib/useRunPolling');
  useRunPollingActual.useRunPolling = actual.useRunPolling;
  return { ...actual, useRunPolling: vi.fn() };
});

// @domains/runtime/lib — чужой баррель: spread обязателен (runTransports/формatters
// нужны настоящими); isSamePollPayload по умолчанию делегирует реалу.
const runtimeLibActual = vi.hoisted(() => ({
  isSamePollPayload: null as null | typeof import('@domains/runtime/lib')['isSamePollPayload'],
}));
vi.mock('@domains/runtime/lib', async () => {
  const actual = await vi.importActual<typeof import('@domains/runtime/lib')>('@domains/runtime/lib');
  runtimeLibActual.isSamePollPayload = actual.isSamePollPayload;
  return { ...actual, isSamePollPayload: vi.fn() };
});

// antd мокается только ради Modal.confirm (usePermissionModal в useRunDetailActions
// падает на статический Modal.confirm); остальной antd остаётся настоящим.
const antdActual = vi.hoisted(() => ({ Modal: null as null | typeof import('antd')['Modal'] }));
vi.mock('antd', async () => {
  const actual = await vi.importActual<typeof import('antd')>('antd');
  antdActual.Modal = actual.Modal;
  return { ...actual, Modal: { ...actual.Modal, confirm: vi.fn() } };
});

// Короткие типизированные псевдонимы моков (vi.mocked — чистый каст, runtime no-op).
const apiRequestMock = vi.mocked(apiRequest);
const messageErrorFromMock = vi.mocked(message.errorFrom);
const messageErrorMock = vi.mocked(message.error);
const messageInfoMock = vi.mocked(message.info);
const messageSuccessMock = vi.mocked(message.success);
const messageWarningMock = vi.mocked(message.warning);
const fetchRuntimeSettingsLookupMock = vi.mocked(fetchRuntimeSettingsLookup);
const useRunPollingMock = vi.mocked(useRunPolling);
const isSamePollPayloadMock = vi.mocked(isSamePollPayload);
const modalConfirmMock = vi.mocked(Modal.confirm);
const fetchRunMock = vi.mocked(fetchRun);
const fetchRunNodesMock = vi.mocked(fetchRunNodes);
const fetchRuntimeSettingsMock = vi.mocked(fetchRuntimeSettings);
const fetchRunAuditCountMock = vi.mocked(fetchRunAuditCount);
const fetchRunsMock = vi.mocked(fetchRuns);
const fetchRunListCountsMock = vi.mocked(fetchRunListCounts);
const fetchRunCreatorsMock = vi.mocked(fetchRunCreators);
const fetchProjectsMock = vi.mocked(fetchProjects);
const cancelRunMock = vi.mocked(cancelRun);
const retryPublishMock = vi.mocked(retryPublish);
const createFailureSnapshotMock = vi.mocked(createFailureSnapshot);
const recoverRunMock = vi.mocked(recoverRun);
const retryRunMock = vi.mocked(retryRun);

// Дефолт каждого теста — делегирование настоящим реализациям '../api' и чистых утилит
// (adapter-сьют гоняет настоящий api-адаптер). mockReset тут не годится: он стирает
// реализацию в noop, а не восстанавливает делегирование. useRunPolling — намеренный
// noop-дефолт (см. комментарий у мока).
beforeEach(async () => {
  await i18n.changeLanguage('en');
  fetchRunsMock.mockImplementation((...args) => apiActual.fetchRuns!(...args));
  fetchRunListCountsMock.mockImplementation((...args) => apiActual.fetchRunListCounts!(...args));
  fetchRunCreatorsMock.mockImplementation((...args) => apiActual.fetchRunCreators!(...args));
  fetchProjectsMock.mockImplementation((...args) => apiActual.fetchProjects!(...args));
  fetchRuntimeSettingsMock.mockImplementation((...args) => apiActual.fetchRuntimeSettings!(...args));
  fetchRunMock.mockImplementation((...args) => apiActual.fetchRun!(...args));
  fetchRunNodesMock.mockImplementation((...args) => apiActual.fetchRunNodes!(...args));
  fetchRunAuditCountMock.mockImplementation((...args) => apiActual.fetchRunAuditCount!(...args));
  cancelRunMock.mockImplementation((...args) => apiActual.cancelRun!(...args));
  retryPublishMock.mockImplementation((...args) => apiActual.retryPublish!(...args));
  createFailureSnapshotMock.mockImplementation((...args) => apiActual.createFailureSnapshot!(...args));
  recoverRunMock.mockImplementation((...args) => apiActual.recoverRun!(...args));
  retryRunMock.mockImplementation((...args) => apiActual.retryRun!(...args));
  isSamePollPayloadMock.mockImplementation((...args) => runtimeLibActual.isSamePollPayload!(...args));
  modalConfirmMock.mockImplementation((...args) => antdActual.Modal!.confirm(...args));
  useRunPollingMock.mockImplementation(() => async () => {});
});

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

describe('useRunDetail.adapter.test', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it('reports a total required-data failure when optional settings is swallowed to null', async () => {
    fetchRuntimeSettingsLookupMock.mockRejectedValue(new Error('settings unavailable'));
    apiRequestMock.mockRejectedValue(new Error('required run data unavailable'));

    const { result } = renderHook(() => useRunDetail({ runId: 'run-a' }));
    await act(async () => {
      await vi.waitFor(() => expect(messageErrorFromMock).toHaveBeenCalledTimes(1));
    });

    expect(fetchRuntimeSettingsLookupMock).toHaveBeenCalledTimes(1);
    expect(result.current.run).toBeNull();
    expect(result.current.nodes).toEqual([]);
    expect(result.current.loading).toBe(false);
  });
});

describe('useRunDetail.polling.test', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    vi.clearAllMocks();
    // Реальный планировщик поллинга (в исходном polling-сьюте useRunPolling не мокался).
    useRunPollingMock.mockImplementation((...args) => useRunPollingActual.useRunPolling!(...args));
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it.each(['run', 'nodes', 'audit'] as const)('aborts the subscription and rejects late SSE after a 403 from %s', async endpoint => {
    let feed!: Parameters<typeof streamSseEvents>[0];
    vi.mocked(streamSseEvents).mockImplementationOnce(options => {
      feed = options;
      return new Promise(resolve => options.signal.addEventListener('abort', () => resolve('closed')));
    });
    const wrapper = ({ children }: PropsWithChildren) =>
      <RunEventSessionContext.Provider value="detail-session">{children}</RunEventSessionContext.Provider>;
    fetchRunMock.mockResolvedValue({ run_id: 'private' });
    fetchRunNodesMock.mockResolvedValue([]);
    fetchRunAuditCountMock.mockResolvedValue({ count: 1 });
    const endpoints = { run: fetchRunMock, nodes: fetchRunNodesMock, audit: fetchRunAuditCountMock };
    endpoints[endpoint].mockRejectedValueOnce({ status: 403 });
    const { result } = renderHook(() => useRunDetail({ runId: 'private' }), { wrapper });
    await act(() => vi.advanceTimersByTimeAsync(1));
    expect(feed.signal.aborted).toBe(true);
    act(() => feed.onEvent({ event: 'run.snapshot', data: JSON.stringify({ schemaVersion: 1,
      snapshotId: 'snapshot', complete: true, part: 0, runs: [{ runId: 'private', revision: 1, resourceVersion: 1,
        status: 'RUNNING', featureRequestPreview: 'hidden', repositories: [] }] }) }));
    expect(result.current.run).toBeNull();
    expect(result.current.denied).toBe(true);
  });

  it.each([404, 410])('rechecks Run access on a child %i while retaining older-server compatibility', async status => {
    fetchRunMock.mockResolvedValue({ run_id: 'r', status: 'failed' });
    fetchRunNodesMock.mockResolvedValue([]);
    fetchRunAuditCountMock.mockResolvedValue({ count: 1 });
    const { result } = renderHook(() => useRunDetail({ runId: 'r' }));
    await act(() => vi.advanceTimersByTimeAsync(10));
    await act(async () => result.current.onReadError({ status }));
    expect(result.current.run.status).toBe('failed');
    fetchRunMock.mockRejectedValue({ status });
    await act(async () => result.current.onReadError({ status }));
    expect(result.current.denied).toBe(true);
    expect(result.current.run).toBeNull();
  });

  it('does not attach a stale attempt to a newer Run and keeps retrying after termination', async () => {
    fetchRunMock.mockResolvedValue({ run_id: 'r', status: 'running' });
    fetchRunNodesMock.mockResolvedValue([{ node_execution_id: 'old' }]);
    fetchRunAuditCountMock.mockResolvedValue({ count: 1 });
    const { result } = renderHook(() => useRunDetail({ runId: 'r' }));
    await act(() => vi.advanceTimersByTimeAsync(10));
    expect(result.current.nodes).toEqual([{ node_execution_id: 'old' }]);
    fetchRunMock.mockResolvedValue({ run_id: 'r', status: 'failed' });
    fetchRunNodesMock.mockRejectedValue({ status: 503 });
    await act(async () => result.current.reload());
    expect(result.current.staleSince).toBeDefined();
    expect(result.current.nodesStale).toBe(true);
    fetchRunNodesMock.mockResolvedValue([{ node_execution_id: 'new' }]);
    await act(() => vi.advanceTimersByTimeAsync(5100));
    expect(result.current.nodes).toEqual([{ node_execution_id: 'new' }]);
    expect(result.current.staleSince).toBeUndefined();
  });

  it('stops polling and ignores late data when access is revoked', async () => {
    const initial = deferred<Record<string, unknown>>();
    fetchRunMock.mockReturnValueOnce(initial.promise).mockRejectedValueOnce({ status: 403 });
    fetchRunNodesMock.mockResolvedValue([]);
    fetchRunAuditCountMock.mockResolvedValue({ count: 1 });
    const { result } = renderHook(() => useRunDetail({ runId: 'denied-run' }));
    await act(() => vi.advanceTimersByTimeAsync(10_500));
    await act(async () => { initial.resolve({ run_id: 'denied-run', feature_request: 'private' }); });
    expect(result.current.denied).toBe(true);
    expect(result.current.run).toBeNull();
    expect(result.current.nodes).toEqual([]);
    expect(fetchRunMock).toHaveBeenCalledTimes(2);
  });

  it('keeps the timestamp of the last successful read through a transient failure', async () => {
    fetchRunMock.mockResolvedValue({ run_id: 'r', status: 'running', feature_request: 'original' });
    fetchRunNodesMock.mockResolvedValue([]);
    fetchRunAuditCountMock.mockResolvedValue({ count: 1 });
    const { result } = renderHook(() => useRunDetail({ runId: 'r' }));
    await act(() => vi.advanceTimersByTimeAsync(10));
    const beforeFailure = Date.now();
    fetchRunMock.mockRejectedValue({ status: 503 });
    await act(() => vi.advanceTimersByTimeAsync(10_000));
    expect(result.current.run.feature_request).toBe('original');
    expect(result.current.denied).toBe(false);
    expect(result.current.staleSince).toBeLessThanOrEqual(beforeFailure);
    fetchRunMock.mockResolvedValue({ run_id: 'r', status: 'completed', feature_request: 'complete' });
    await act(() => vi.advanceTimersByTimeAsync(5000));
    expect(result.current.staleSince).toBeUndefined();
    expect(result.current.run.feature_request).toBe('complete');
  });

  it('only resumes after a new session and ignores old denial and reload callbacks', async () => {
    let session = 'expired';
    const wrapper = ({ children }: PropsWithChildren) =>
      <RunEventSessionContext.Provider value={session}>{children}</RunEventSessionContext.Provider>;
    vi.mocked(streamSseEvents).mockImplementation(options =>
      new Promise(resolve => options.signal.addEventListener('abort', () => resolve('closed'))));
    fetchRunMock.mockRejectedValue({ status: 403 });
    fetchRunNodesMock.mockResolvedValue([]);
    fetchRunAuditCountMock.mockResolvedValue({ count: 1 });
    const { result, rerender } = renderHook(() => useRunDetail({ runId: 'private' }), { wrapper });
    const first = result.current;
    await act(() => vi.advanceTimersByTimeAsync(1));
    expect(result.current.denied).toBe(true);
    fetchRunMock.mockResolvedValue({ run_id: 'private', status: 'completed', feature_request: 'authorized' });
    await act(async () => first.reload());
    expect(result.current.run).toBeNull();
    session = 'reauthorized';
    rerender();
    await act(() => vi.advanceTimersByTimeAsync(1));
    const reads = fetchRunMock.mock.calls.length;
    await act(async () => { first.revoke(); await first.reload(); });
    expect(fetchRunMock).toHaveBeenCalledTimes(reads);
    expect(result.current.denied).toBe(false);
    expect(result.current.run.feature_request).toBe('authorized');
  });

  it('does not let a failed immediate poll invalidate the pending successful initial load', async () => {
    const initialRun = deferred<Record<string, unknown>>();
    const initialNodes = deferred<Array<Record<string, unknown>>>();
    const initialSettings = deferred<Record<string, unknown>>();
    const initialAudit = deferred<{ count: number }>();
    const pollRun = deferred<Record<string, unknown>>();
    const pollNodes = deferred<Array<Record<string, unknown>>>();
    const pollAudit = deferred<{ count: number }>();
    fetchRunMock
      .mockReturnValueOnce(initialRun.promise)
      .mockReturnValueOnce(pollRun.promise);
    fetchRunNodesMock
      .mockReturnValueOnce(initialNodes.promise)
      .mockReturnValueOnce(pollNodes.promise);
    fetchRuntimeSettingsMock.mockReturnValue(initialSettings.promise as unknown as ReturnType<typeof fetchRuntimeSettings>);
    fetchRunAuditCountMock
      .mockReturnValueOnce(initialAudit.promise)
      .mockReturnValueOnce(pollAudit.promise);

    const { result, unmount } = renderHook(() => useRunDetail({ runId: 'run-a' }));
    expect(fetchRunMock).toHaveBeenCalledTimes(1);

    act(() => {
      vi.runOnlyPendingTimers();
    });
    expect(fetchRunMock).toHaveBeenCalledTimes(2);
    await act(async () => {
      pollRun.reject(new Error('poll run failed'));
      pollNodes.reject(new Error('poll nodes failed'));
      pollAudit.reject(new Error('poll audit failed'));
      await Promise.allSettled([pollRun.promise, pollNodes.promise, pollAudit.promise]);
      await Promise.resolve();
    });

    expect(result.current.run).toBeNull();
    expect(result.current.loading).toBe(true);
    expect(messageErrorFromMock).not.toHaveBeenCalled();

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
    fetchRunMock
      .mockReturnValueOnce(initialRun.promise)
      .mockReturnValueOnce(pollRun.promise);
    fetchRunNodesMock
      .mockReturnValueOnce(initialNodes.promise)
      .mockReturnValueOnce(pollNodes.promise);
    fetchRuntimeSettingsMock.mockReturnValue(initialSettings.promise as unknown as ReturnType<typeof fetchRuntimeSettings>);
    fetchRunAuditCountMock
      .mockReturnValueOnce(initialAudit.promise)
      .mockReturnValueOnce(pollAudit.promise);

    const { result, unmount } = renderHook(() => useRunDetail({ runId: 'run-a' }));
    act(() => {
      vi.runOnlyPendingTimers();
    });
    expect(fetchRunMock).toHaveBeenCalledTimes(2);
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
    fetchRunMock
      .mockReturnValueOnce(initialRun.promise)
      .mockReturnValueOnce(pollRun.promise);
    fetchRunNodesMock
      .mockReturnValueOnce(initialNodes.promise)
      .mockReturnValueOnce(pollNodes.promise);
    fetchRuntimeSettingsMock.mockReturnValue(initialSettings.promise as unknown as ReturnType<typeof fetchRuntimeSettings>);
    fetchRunAuditCountMock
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

describe('useRunDetail.test', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    // Семантика исходного сьюта: JSON-equality вместо реального isSamePollPayload.
    isSamePollPayloadMock.mockImplementation((left: unknown, right: unknown) => JSON.stringify(left) === JSON.stringify(right));
  });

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

  it('lets route B own all state when pending route A resolves last', async () => {
    const runA = bundle();
    const runB = bundle();
    fetchRunMock.mockImplementation((id: string) => id === 'run-a' ? runA.run.promise : runB.run.promise);
    fetchRunNodesMock.mockImplementation((id: string) => id === 'run-a' ? runA.nodes.promise : runB.nodes.promise);
    fetchRuntimeSettingsMock
      .mockReturnValueOnce(runA.settings.promise as unknown as ReturnType<typeof fetchRuntimeSettings>)
      .mockReturnValueOnce(runB.settings.promise as unknown as ReturnType<typeof fetchRuntimeSettings>);
    fetchRunAuditCountMock.mockImplementation((id: string) => id === 'run-a' ? runA.audit.promise : runB.audit.promise);
    const { result, rerender } = renderHook(
      ({ runId }) => useRunDetail({ runId }),
      { initialProps: { runId: 'run-a' } },
    );
    await waitFor(() => expect(fetchRunMock).toHaveBeenCalledWith('run-a', expect.any(AbortSignal)));

    rerender({ runId: 'run-b' });
    await waitFor(() => expect(fetchRunMock).toHaveBeenCalledWith('run-b', expect.any(AbortSignal)));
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
    expect(messageErrorFromMock).not.toHaveBeenCalled();
  });

  it('does not expose loaded route A data during the route B load', async () => {
    const runA = bundle();
    const runB = bundle();
    fetchRunMock.mockImplementation((id: string) => id === 'run-a' ? runA.run.promise : runB.run.promise);
    fetchRunNodesMock.mockImplementation((id: string) => id === 'run-a' ? runA.nodes.promise : runB.nodes.promise);
    fetchRuntimeSettingsMock
      .mockReturnValueOnce(runA.settings.promise as unknown as ReturnType<typeof fetchRuntimeSettings>)
      .mockReturnValueOnce(runB.settings.promise as unknown as ReturnType<typeof fetchRuntimeSettings>);
    fetchRunAuditCountMock.mockImplementation((id: string) => id === 'run-a' ? runA.audit.promise : runB.audit.promise);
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
    fetchRunMock.mockImplementation(() => queue[fetchRunMock.mock.calls.length - 1]!.run.promise);
    fetchRunNodesMock.mockImplementation(() => queue[fetchRunNodesMock.mock.calls.length - 1]!.nodes.promise);
    fetchRuntimeSettingsMock.mockImplementation(() => queue[fetchRuntimeSettingsMock.mock.calls.length - 1]?.settings.promise as unknown as ReturnType<typeof fetchRuntimeSettings>);
    fetchRunAuditCountMock.mockImplementation(() => queue[fetchRunAuditCountMock.mock.calls.length - 1]!.audit.promise);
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
    expect(messageErrorFromMock).not.toHaveBeenCalled();
    expect(result.current.loading).toBe(false);
  });

  it('suppresses completion and errors after unmount', async () => {
    const pending = bundle();
    fetchRunMock.mockReturnValue(pending.run.promise);
    fetchRunNodesMock.mockReturnValue(pending.nodes.promise);
    fetchRuntimeSettingsMock.mockReturnValue(pending.settings.promise as unknown as ReturnType<typeof fetchRuntimeSettings>);
    fetchRunAuditCountMock.mockReturnValue(pending.audit.promise);
    const { unmount } = renderHook(() => useRunDetail({ runId: 'run-a' }));
    await waitFor(() => expect(fetchRunMock).toHaveBeenCalledTimes(1));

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

    expect(messageErrorFromMock).not.toHaveBeenCalled();
  });

  it('ignores a reload callback captured by an old route without invalidating the new route load', async () => {
    const runA = bundle();
    const runB = bundle();
    fetchRunMock.mockImplementation((id: string) => id === 'run-a' ? runA.run.promise : runB.run.promise);
    fetchRunNodesMock.mockImplementation((id: string) => id === 'run-a' ? runA.nodes.promise : runB.nodes.promise);
    fetchRuntimeSettingsMock
      .mockReturnValueOnce(runA.settings.promise as unknown as ReturnType<typeof fetchRuntimeSettings>)
      .mockReturnValueOnce(runB.settings.promise as unknown as ReturnType<typeof fetchRuntimeSettings>);
    fetchRunAuditCountMock.mockImplementation((id: string) => id === 'run-a' ? runA.audit.promise : runB.audit.promise);
    const { result, rerender } = renderHook(
      ({ runId }) => useRunDetail({ runId }),
      { initialProps: { runId: 'run-a' } },
    );
    const staleReload = result.current.reload;
    rerender({ runId: 'run-b' });
    await waitFor(() => expect(fetchRunMock).toHaveBeenCalledWith('run-b', expect.any(AbortSignal)));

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
    expect(fetchRunMock.mock.calls.filter(([id]) => id === 'run-a')).toHaveLength(1);
    await waitFor(() => expect(result.current.run?.id).toBe('run-b'));
    expect(result.current.loading).toBe(false);
  });

  it('lets a newer silent refresh finish initial loading without losing its full settings request', async () => {
    const initial = bundle();
    const silent = bundle();
    const queue = [initial, silent];
    fetchRunMock.mockImplementation(() => queue[fetchRunMock.mock.calls.length - 1]!.run.promise);
    fetchRunNodesMock.mockImplementation(() => queue[fetchRunNodesMock.mock.calls.length - 1]!.nodes.promise);
    fetchRuntimeSettingsMock.mockReturnValue(initial.settings.promise as unknown as ReturnType<typeof fetchRuntimeSettings>);
    fetchRunAuditCountMock.mockImplementation(() => queue[fetchRunAuditCountMock.mock.calls.length - 1]!.audit.promise);
    const { result } = renderHook(() => useRunDetail({ runId: 'run-a' }));
    await waitFor(() => expect(fetchRunMock).toHaveBeenCalledTimes(1));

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
    fetchRunMock.mockImplementation(() => queue[fetchRunMock.mock.calls.length - 1]!.run.promise);
    fetchRunNodesMock.mockImplementation(() => queue[fetchRunNodesMock.mock.calls.length - 1]!.nodes.promise);
    fetchRuntimeSettingsMock.mockReturnValue(initial.settings.promise as unknown as ReturnType<typeof fetchRuntimeSettings>);
    fetchRunAuditCountMock.mockImplementation(() => queue[fetchRunAuditCountMock.mock.calls.length - 1]!.audit.promise);
    const { result } = renderHook(() => useRunDetail({ runId: 'run-a' }));
    await waitFor(() => expect(fetchRunMock).toHaveBeenCalledTimes(1));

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
    expect(messageErrorFromMock).not.toHaveBeenCalled();

    await act(async () => {
      resolveBundle(initial, 'initial-success');
      await Promise.all([initial.run.promise, initial.nodes.promise, initial.settings.promise, initial.audit.promise]);
    });
    expect(result.current.run?.id).toBe('initial-success');
    expect(result.current.runtimeSettings).toEqual({ owner: 'initial-success' });
    expect(result.current.loading).toBe(false);
  });
});

describe('useRunDetailActions.test', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it('does not let stale route A recovery finalize or clear route B recovery', async () => {
    const recoveryA = deferred<unknown>();
    const recoveryB = deferred<unknown>();
    recoverRunMock.mockReturnValueOnce(recoveryA.promise).mockReturnValueOnce(recoveryB.promise);
    const afterA = vi.fn();
    const afterB = vi.fn();
    const { result, rerender } = renderHook(
      ({ runId, onAfterMutation }) => useRunDetailActions({ runId, onAfterMutation }),
      { initialProps: { runId: 'run-a', onAfterMutation: afterA } },
    );
    let completionA!: Promise<void>;
    act(() => {
      completionA = result.current.recoverRunAction();
    });
    expect(result.current.recovering).toBe(true);

    rerender({ runId: 'run-b', onAfterMutation: afterB });
    let completionB!: Promise<void>;
    act(() => {
      completionB = result.current.recoverRunAction();
    });
    expect(result.current.recovering).toBe(true);
    await act(async () => {
      recoveryA.resolve({});
      await completionA;
    });
    expect(result.current.recovering).toBe(true);
    expect(afterA).not.toHaveBeenCalled();
    expect(afterB).not.toHaveBeenCalled();
    expect(messageSuccessMock).not.toHaveBeenCalled();

    await act(async () => {
      recoveryB.resolve({});
      await completionB;
    });
    expect(result.current.recovering).toBe(false);
    expect(afterB).toHaveBeenCalledTimes(1);
    expect(messageSuccessMock).toHaveBeenCalledWith(i18n.t('runConsole.runRecoveryRequested'));
  });

  it('suppresses stale cancel errors and callbacks after route change or unmount', async () => {
    const cancellation = deferred<Awaited<ReturnType<typeof cancelRun>>>();
    cancelRunMock.mockReturnValue(cancellation.promise);
    const onAfterMutation = vi.fn();
    const { result, rerender, unmount } = renderHook(
      ({ runId }) => useRunDetailActions({ runId, onAfterMutation }),
      { initialProps: { runId: 'run-a' } },
    );
    let completion!: Promise<void>;
    act(() => {
      completion = result.current.cancelRunAction();
    });
    rerender({ runId: 'run-b' });
    unmount();
    await act(async () => {
      cancellation.reject(new Error('stale cancel failure'));
      await completion;
    });

    expect(messageErrorFromMock).not.toHaveBeenCalled();
    expect(onAfterMutation).not.toHaveBeenCalled();
  });

  it.each(['route change', 'access loss'])('destroys a retry confirmation on %s and makes its stale onOk inert', async change => {
    const destroy = vi.fn();
    let options: { onOk?: () => Promise<void> } | undefined;
    modalConfirmMock.mockImplementation((next: { onOk?: () => Promise<void> }) => {
      options = next;
      return { destroy } as unknown as ReturnType<typeof Modal.confirm>;
    });
    const onAfterMutation = vi.fn();
    const { result, rerender } = renderHook(
      ({ runId, enabled }) => useRunDetailActions({ runId, enabled, onAfterMutation }),
      { initialProps: { runId: 'run-a', enabled: true } },
    );
    act(() => result.current.retryNodeAction());

    rerender(change === 'route change' ? { runId: 'run-b', enabled: true } : { runId: 'run-a', enabled: false });
    expect(destroy).toHaveBeenCalledTimes(1);
    await act(async () => {
      await options?.onOk?.();
    });

    expect(retryRunMock).not.toHaveBeenCalled();
    expect(onAfterMutation).not.toHaveBeenCalled();
    expect(messageSuccessMock).not.toHaveBeenCalled();
  });

  it.each(['snapshot', 'retry'])('ignores a stale %s confirmation after an SSE transition', async kind => {
    const { result, rerender } = renderHook((confirmationScope: string) =>
      useRunDetailActions({ runId: 'r', confirmationScope, onAfterMutation: vi.fn() }), { initialProps: 'failed' });
    act(() => kind === 'snapshot' ? result.current.saveFailureSnapshotAction([]) : result.current.retryNodeAction());
    const modal = modalConfirmMock.mock.calls.at(-1)?.[0] as { onOk: () => Promise<void> };
    rerender('queued');
    await act(async () => modal.onOk());
    expect(createFailureSnapshotMock).not.toHaveBeenCalled();
    expect(retryRunMock).not.toHaveBeenCalled();
  });

  it('preserves a snapshot across diagnosis updates but resets its key for another failure', async () => {
    const destroy = vi.fn();
    modalConfirmMock.mockImplementation(() => ({ destroy, update: vi.fn() }));
    createFailureSnapshotMock.mockRejectedValue(new Error('connection lost'));
    const { result, rerender } = renderHook(({ confirmationScope, retryScope }) => useRunDetailActions({
      runId: 'r', confirmationScope, retryScope, onAfterMutation: vi.fn(),
    }), { initialProps: { confirmationScope: 'failed:1', retryScope: '' } });
    const confirm = async () => {
      const dialog = modalConfirmMock.mock.calls.at(-1)?.[0] as { onOk: () => Promise<void> };
      await act(async () => dialog.onOk());
    };
    act(() => result.current.saveFailureSnapshotAction([]));
    rerender({ confirmationScope: 'failed:1', retryScope: 'attempt1' });
    expect(destroy).not.toHaveBeenCalled();
    await confirm();
    rerender({ confirmationScope: 'failed:1', retryScope: '' });
    act(() => result.current.saveFailureSnapshotAction([]));
    await confirm();
    expect(createFailureSnapshotMock.mock.calls[1]).toEqual(createFailureSnapshotMock.mock.calls[0]);
    rerender({ confirmationScope: 'running', retryScope: '' });
    rerender({ confirmationScope: 'failed:2', retryScope: 'attempt2' });
    act(() => result.current.saveFailureSnapshotAction([]));
    await confirm();
    expect(createFailureSnapshotMock).toHaveBeenCalledTimes(3);
    expect(createFailureSnapshotMock.mock.calls[2]?.[1]).not.toBe(createFailureSnapshotMock.mock.calls[0]?.[1]);
    act(() => result.current.retryNodeAction());
    rerender({ confirmationScope: 'failed:2', retryScope: 'attempt3' });
    await confirm();
    expect(retryRunMock).not.toHaveBeenCalled();
  });

  it('closes the confirmation but retains the original snapshot key while its worker is offline', async () => {
    const destroy = vi.fn();
    modalConfirmMock.mockImplementation(() => ({ destroy, update: vi.fn() }));
    createFailureSnapshotMock.mockRejectedValue(new Error('connection lost'));
    const { result, rerender } = renderHook((available: boolean | null) => useRunDetailActions({
      runId: 'r', confirmationScope: 'failed:1', snapshotAvailable: available === true, onAfterMutation: vi.fn(),
    }), { initialProps: true as boolean | null });
    const confirm = async () => {
      const dialog = modalConfirmMock.mock.calls.at(-1)?.[0] as { onOk: () => Promise<void> };
      await act(async () => dialog.onOk());
    };
    act(() => result.current.saveFailureSnapshotAction([]));
    await confirm();
    act(() => result.current.saveFailureSnapshotAction([]));
    destroy.mockClear();
    rerender(null);
    expect(destroy).toHaveBeenCalledOnce();
    rerender(true);
    await confirm();
    expect(createFailureSnapshotMock).toHaveBeenCalledTimes(1);
    act(() => result.current.saveFailureSnapshotAction([]));
    await confirm();
    expect(createFailureSnapshotMock).toHaveBeenCalledTimes(2);
    expect(createFailureSnapshotMock.mock.calls[1]).toEqual(createFailureSnapshotMock.mock.calls[0]);
  });

  it('lets only the latest same-run publish retry own success and reload', async () => {
    const older = deferred<unknown>();
    const newer = deferred<unknown>();
    retryPublishMock.mockReturnValueOnce(older.promise).mockReturnValueOnce(newer.promise);
    const onAfterMutation = vi.fn().mockResolvedValue(undefined);
    const { result } = renderHook(() => useRunDetailActions({ runId: 'run-a', onAfterMutation }));
    let olderCompletion!: Promise<void>;
    let newerCompletion!: Promise<void>;
    act(() => {
      olderCompletion = result.current.retryPublishAction();
      newerCompletion = result.current.retryPublishAction();
    });
    await act(async () => {
      newer.resolve({});
      await newerCompletion;
    });
    await waitFor(() => expect(onAfterMutation).toHaveBeenCalledTimes(1));
    await act(async () => {
      older.resolve({});
      await olderCompletion;
    });

    expect(onAfterMutation).toHaveBeenCalledTimes(1);
    expect(messageSuccessMock).toHaveBeenCalledTimes(1);
  });

  it('sends one POST after confirmation and shows success before refreshing', async () => {
    let options: { onOk?: () => Promise<void> } | undefined;
    modalConfirmMock.mockImplementation((next: { onOk?: () => Promise<void> }) => {
      options = next;
      return { destroy: vi.fn() } as unknown as ReturnType<typeof Modal.confirm>;
    });
    const snapshot = {
      operation_id: 'operation-a', branch: 'failure/run-a', status: 'succeeded' as const,
      repositories: [{ alias: 'main', snapshot_sha: 'abc', remote_sha: 'abc', push_status: 'pushed' as const, error_code: null }],
    };
    const pending = deferred<{ outcome: 'processed'; snapshot: typeof snapshot }>();
    createFailureSnapshotMock.mockReturnValue(pending.promise);
    const onAfterMutation = vi.fn().mockResolvedValue(undefined);
    const { result } = renderHook(() => useRunDetailActions({ runId: 'run-a', onAfterMutation }));
    act(() => {
      result.current.saveFailureSnapshotAction([{ alias: 'main' }]);
      result.current.saveFailureSnapshotAction([{ alias: 'main' }]);
    });

    expect(createFailureSnapshotMock).not.toHaveBeenCalled();
    expect(modalConfirmMock).toHaveBeenCalledTimes(1);
    let confirmation!: Promise<void>;
    act(() => { confirmation = options!.onOk!(); });
    act(() => { void options!.onOk!(); });
    expect(createFailureSnapshotMock).toHaveBeenCalledTimes(1);
    expect(createFailureSnapshotMock.mock.calls[0]![0]).toBe('run-a');
    expect(createFailureSnapshotMock.mock.calls[0]![1]).toMatch(/^[0-9a-f-]{36}$/);
    expect(result.current.failureSnapshotBusy).toBe(true);
    await act(async () => {
      pending.resolve({ outcome: 'processed', snapshot });
      await confirmation;
    });

    expect(onAfterMutation).toHaveBeenCalledTimes(1);
    expect(messageSuccessMock).toHaveBeenCalledWith(i18n.t('runConsole.failureSnapshotSaved'));
    expect(messageSuccessMock.mock.invocationCallOrder[0]!).toBeLessThan(onAfterMutation.mock.invocationCallOrder[0]!);
  });

  it.each([
    ['partial', 'warning', 'failureSnapshotPartial'],
    ['failed', 'error', 'failureSnapshotFailed'],
    ['pending', 'warning', 'failureSnapshotUnverified'],
  ] as const)('shows the %s processed result as a %s toast', async (status, toast, key) => {
    let options: { onOk?: () => Promise<void> } | undefined;
    modalConfirmMock.mockImplementation((next: { onOk?: () => Promise<void> }) => {
      options = next;
      return { destroy: vi.fn() } as unknown as ReturnType<typeof Modal.confirm>;
    });
    createFailureSnapshotMock.mockResolvedValue({
      outcome: 'processed',
      snapshot: { operation_id: 'operation-a', branch: 'failure/run-a', status, repositories: [] },
    });
    const onAfterMutation = vi.fn().mockResolvedValue(undefined);
    const { result } = renderHook(() => useRunDetailActions({ runId: 'run-a', onAfterMutation }));
    act(() => result.current.saveFailureSnapshotAction([{ alias: 'main' }]));
    await act(async () => { await options?.onOk?.(); });

    expect(createFailureSnapshotMock).toHaveBeenCalledTimes(1);
    const selectedToast = { warning: messageWarningMock, error: messageErrorMock }[toast];
    expect(selectedToast).toHaveBeenCalledWith(i18n.t(`runConsole.${key}`));
    expect(onAfterMutation).toHaveBeenCalledTimes(1);
  });

  it.each(['partial', 'failed'] as const)(
    'reports an unverified push as unknown even when the operation status is %s', async (status) => {
      let options: { onOk?: () => Promise<void> } | undefined;
      modalConfirmMock.mockImplementation((next: { onOk?: () => Promise<void> }) => {
        options = next;
        return { destroy: vi.fn() } as unknown as ReturnType<typeof Modal.confirm>;
      });
      createFailureSnapshotMock.mockResolvedValue({
        outcome: 'processed',
        snapshot: {
          operation_id: 'operation-a', branch: 'failure/run-a', status,
          repositories: [{ alias: 'main', snapshot_sha: 'abc', remote_sha: null,
            push_status: 'unverified', error_code: 'FAILURE_SNAPSHOT_REMOTE_UNVERIFIED' }],
        },
      });
      const { result } = renderHook(() => useRunDetailActions({ runId: 'run-a', onAfterMutation: vi.fn() }));
      act(() => result.current.saveFailureSnapshotAction([{ alias: 'main' }]));
      await act(async () => { await options?.onOk?.(); });

      expect(messageWarningMock).toHaveBeenCalledWith(i18n.t('runConsole.failureSnapshotUnverified'));
      expect(messageErrorMock).not.toHaveBeenCalled();
    },
  );

  it.each([
    ['already_pushed', 'success', 'failureSnapshotAlreadyPushed'],
    ['nothing_to_save', 'info', 'failureSnapshotNothingToSave'],
  ] as const)('shows the %s outcome without another request', async (outcome, toast, key) => {
    let options: { onOk?: () => Promise<void> } | undefined;
    modalConfirmMock.mockImplementation((next: { onOk?: () => Promise<void> }) => {
      options = next;
      return { destroy: vi.fn() } as unknown as ReturnType<typeof Modal.confirm>;
    });
    createFailureSnapshotMock.mockResolvedValue({ outcome, snapshot: null });
    const { result } = renderHook(() => useRunDetailActions({ runId: 'run-a', onAfterMutation: vi.fn() }));
    act(() => result.current.saveFailureSnapshotAction([{ alias: 'main' }]));
    await act(async () => { await options?.onOk?.(); });
    expect(createFailureSnapshotMock).toHaveBeenCalledTimes(1);
    const selectedToast = { success: messageSuccessMock, info: messageInfoMock }[toast];
    expect(selectedToast).toHaveBeenCalledWith(i18n.t(`runConsole.${key}`));
  });

  it.each([new Error('connection lost'), new ApiRequestError('server error', 'SERVER_ERROR', [], 503)])(
    'treats a lost response or server error as an unknown result', async (error) => {
      let options: { onOk?: () => Promise<void> } | undefined;
      modalConfirmMock.mockImplementation((next: { onOk?: () => Promise<void> }) => {
        options = next;
        return { destroy: vi.fn() } as unknown as ReturnType<typeof Modal.confirm>;
      });
      createFailureSnapshotMock.mockRejectedValue(error);
      const { result } = renderHook(() => useRunDetailActions({ runId: 'run-a', onAfterMutation: vi.fn() }));
      act(() => result.current.saveFailureSnapshotAction([{ alias: 'main' }]));
      await act(async () => { await options?.onOk?.(); });
      expect(createFailureSnapshotMock).toHaveBeenCalledTimes(1);
      expect(messageWarningMock).toHaveBeenCalledWith(i18n.t('runConsole.failureSnapshotUnverified'));
      expect(messageErrorFromMock).not.toHaveBeenCalled();
      act(() => result.current.saveFailureSnapshotAction([{ alias: 'main' }]));
      await act(async () => { await options?.onOk?.(); });
      expect(createFailureSnapshotMock.mock.calls[1]).toEqual(createFailureSnapshotMock.mock.calls[0]);
    },
  );

  it('does not show a toast after unmount while the POST is in flight', async () => {
    let options: { onOk?: () => Promise<void> } | undefined;
    modalConfirmMock.mockImplementation((next: { onOk?: () => Promise<void> }) => {
      options = next;
      return { destroy: vi.fn() } as unknown as ReturnType<typeof Modal.confirm>;
    });
    const pending = deferred<{ outcome: 'nothing_to_save'; snapshot: null }>();
    createFailureSnapshotMock.mockReturnValue(pending.promise);
    const { result, unmount } = renderHook(() => useRunDetailActions({ runId: 'run-a', onAfterMutation: vi.fn() }));
    act(() => result.current.saveFailureSnapshotAction([{ alias: 'main' }]));
    let confirmation!: Promise<void>;
    act(() => { confirmation = options!.onOk!(); });
    unmount();
    await act(async () => { pending.resolve({ outcome: 'nothing_to_save', snapshot: null }); await confirmation; });
    expect(messageInfoMock).not.toHaveBeenCalled();
    expect(messageSuccessMock).not.toHaveBeenCalled();
    expect(messageWarningMock).not.toHaveBeenCalled();
  });

  it('does not show the old run result after a route change', async () => {
    let options: { onOk?: () => Promise<void> } | undefined;
    modalConfirmMock.mockImplementation((next: { onOk?: () => Promise<void> }) => {
      options = next;
      return { destroy: vi.fn() } as unknown as ReturnType<typeof Modal.confirm>;
    });
    const pending = deferred<{ outcome: 'already_pushed'; snapshot: null }>();
    createFailureSnapshotMock.mockReturnValue(pending.promise);
    const onAfterMutation = vi.fn();
    const { result, rerender } = renderHook(
      ({ runId }) => useRunDetailActions({ runId, onAfterMutation }),
      { initialProps: { runId: 'run-a' } },
    );
    act(() => result.current.saveFailureSnapshotAction([{ alias: 'main' }]));
    let confirmation!: Promise<void>;
    act(() => { confirmation = options!.onOk!(); });
    rerender({ runId: 'run-b' });
    await act(async () => { pending.resolve({ outcome: 'already_pushed', snapshot: null }); await confirmation; });
    expect(messageSuccessMock).not.toHaveBeenCalled();
    expect(onAfterMutation).not.toHaveBeenCalled();
  });

  it('refreshes run on a 409 cleanup race', async () => {
    let options: { onOk?: () => Promise<void> } | undefined;
    modalConfirmMock.mockImplementation((next: { onOk?: () => Promise<void> }) => {
      options = next;
      return { destroy: vi.fn() } as unknown as ReturnType<typeof Modal.confirm>;
    });
    createFailureSnapshotMock.mockRejectedValue(new ApiRequestError('cleaned', 'CONFLICT', [], 409));
    const onAfterMutation = vi.fn().mockResolvedValue(undefined);
    const { result } = renderHook(() => useRunDetailActions({ runId: 'run-a', onAfterMutation }));
    act(() => result.current.saveFailureSnapshotAction([{ alias: 'main' }]));
    await act(async () => { await options?.onOk?.(); });
    expect(onAfterMutation).toHaveBeenCalledTimes(1);
    expect(messageErrorFromMock).toHaveBeenCalledWith(expect.anything(), i18n.t('runConsole.failureSnapshotFailed'));
  });

  it('does not start mutations or confirmations from callbacks captured by an old route', async () => {
    const onAfterMutation = vi.fn();
    const { result, rerender } = renderHook(
      ({ runId }) => useRunDetailActions({ runId, onAfterMutation }),
      { initialProps: { runId: 'run-a' } },
    );
    const staleCancel = result.current.cancelRunAction;
    const stalePublish = result.current.retryPublishAction;
    const staleSnapshot = result.current.saveFailureSnapshotAction;
    const staleRecover = result.current.recoverRunAction;
    const staleRetryNode = result.current.retryNodeAction;
    rerender({ runId: 'run-b' });

    await act(async () => {
      await staleCancel();
      await stalePublish();
      staleSnapshot([{ alias: 'main' }]);
      await staleRecover();
      staleRetryNode();
    });

    expect(cancelRunMock).not.toHaveBeenCalled();
    expect(retryPublishMock).not.toHaveBeenCalled();
    expect(createFailureSnapshotMock).not.toHaveBeenCalled();
    expect(recoverRunMock).not.toHaveBeenCalled();
    expect(retryRunMock).not.toHaveBeenCalled();
    expect(modalConfirmMock).not.toHaveBeenCalled();
    expect(onAfterMutation).not.toHaveBeenCalled();
  });

  it('does not send a confirmed snapshot after the route changes', async () => {
    const destroy = vi.fn();
    let options: { onOk?: () => Promise<void> } | undefined;
    modalConfirmMock.mockImplementation((next: { onOk?: () => Promise<void> }) => {
      options = next;
      return { destroy } as unknown as ReturnType<typeof Modal.confirm>;
    });
    const { result, rerender } = renderHook(
      ({ runId }) => useRunDetailActions({ runId, onAfterMutation: vi.fn() }),
      { initialProps: { runId: 'run-a' } },
    );
    act(() => result.current.saveFailureSnapshotAction([{ alias: 'main' }]));
    rerender({ runId: 'run-b' });
    await act(async () => { await options?.onOk?.(); });
    expect(destroy).toHaveBeenCalledTimes(1);
    expect(createFailureSnapshotMock).not.toHaveBeenCalled();
  });
});

describe('useRunList.test', () => {
  function mockHappyPath(): void {
    fetchRunsMock.mockResolvedValue([{ run_id: 'r-1', status: 'running' }]);
    fetchRunListCountsMock.mockResolvedValue({
      count: 12,
      by_status: { created: 2, running: 1, waiting_gate: 3, publish_failed: 1, completed: 5 },
    });
    fetchRunCreatorsMock.mockResolvedValue(['admin', 'igor']);
    fetchProjectsMock.mockResolvedValue([]);
  }

  async function renderSettled(args?: Parameters<typeof useRunList>[0]) {
    const rendered = renderHook(() => useRunList(args));
    await waitFor(() => expect(rendered.result.current.loading).toBe(false));
    return rendered;
  }

  beforeEach(() => {
    vi.clearAllMocks();
    mockHappyPath();
  });

  it('loads page 0 with default size and no filters, and takes total/stats/creators from the server', async () => {
    const { result } = await renderSettled();

    expect(fetchRunsMock).toHaveBeenCalledWith({
      page: 0,
      size: RUN_LIST_PAGE_SIZE,
      createdBy: null,
      projectId: null,
      statuses: null,
      search: null,
      debugMode: false,
    }, expect.any(AbortSignal));
    expect(fetchRunListCountsMock).toHaveBeenCalledWith(expect.objectContaining({ debugMode: false }), expect.any(AbortSignal));
    expect(fetchRunCreatorsMock).toHaveBeenCalledWith(false, expect.any(AbortSignal));
    expect(result.current.total).toBe(12);
    expect(result.current.creators).toEqual(['admin', 'igor']);
    expect(result.current.stats).toEqual({
      total: 12,
      active: 7,
      waitingGate: 3,
      publishFailed: 1,
      completed: 5,
    });
  });

  it('expands virtual status filters into status sets and passes single filters as one-element lists', async () => {
    const { result } = await renderSettled();

    await act(async () => { result.current.applyFilters({ status: 'active' }); });
    await waitFor(() => expect(fetchRunsMock).toHaveBeenLastCalledWith(
      expect.objectContaining({ statuses: ACTIVE_RUN_STATUSES }), expect.any(AbortSignal),
    ));

    await act(async () => { result.current.applyFilters({ status: 'failed_group' }); });
    await waitFor(() => expect(fetchRunsMock).toHaveBeenLastCalledWith(
      expect.objectContaining({ statuses: FAILED_GROUP_STATUSES }), expect.any(AbortSignal),
    ));

    await act(async () => { result.current.applyFilters({ status: 'waiting_gate' }); });
    await waitFor(() => expect(fetchRunsMock).toHaveBeenLastCalledWith(
      expect.objectContaining({ statuses: ['waiting_gate'] }), expect.any(AbortSignal),
    ));
  });

  it('resets to page 0 when filters change', async () => {
    const { result } = await renderSettled();

    await act(async () => { result.current.onPageChange(3, RUN_LIST_PAGE_SIZE); });
    await waitFor(() => expect(fetchRunsMock).toHaveBeenLastCalledWith(
      expect.objectContaining({ page: 2 }), expect.any(AbortSignal),
    ));

    await act(async () => { result.current.applyFilters({ createdBy: 'igor' }); });
    await waitFor(() => expect(fetchRunsMock).toHaveBeenLastCalledWith(
      expect.objectContaining({ page: 0, createdBy: 'igor' }), expect.any(AbortSignal),
    ));
  });

  it('maps 1-based antd page to 0-based and keeps the chosen page size', async () => {
    const { result } = await renderSettled();

    await act(async () => { result.current.onPageChange(2, 50); });
    await waitFor(() => expect(fetchRunsMock).toHaveBeenLastCalledWith(
      expect.objectContaining({ page: 1, size: 50 }), expect.any(AbortSignal),
    ));
    expect(result.current.pageSize).toBe(50);
  });

  it('includes stopping runs in the active filter and counts', async () => {
    fetchRunsMock.mockResolvedValue([{ run_id: 'stop-1', status: 'stopping' }]);
    fetchRunListCountsMock.mockResolvedValue({ count: 1, by_status: { stopping: 1 } });

    const { result } = await renderSettled({ initialStatusFilter: 'active' });

    expect(fetchRunsMock).toHaveBeenLastCalledWith(
      expect.objectContaining({ statuses: expect.arrayContaining(['stopping']) }), expect.any(AbortSignal),
    );
    expect(result.current.stats.active).toBe(1);
  });

  it('sums active stats across all active statuses from by_status', async () => {
    fetchRunListCountsMock.mockResolvedValue({
      count: 3,
      by_status: Object.fromEntries(ACTIVE_RUN_STATUSES.map((status) => [status, 1])),
    });
    const { result } = await renderSettled();

    expect(result.current.stats.active).toBe(ACTIVE_RUN_STATUSES.length);
  });

  it('polls the list and counts even when the current page is empty or terminal', async () => {
    vi.useFakeTimers();
    useRunPollingMock.mockImplementation((...args) => useRunPollingActual.useRunPolling!(...args));
    fetchRunsMock.mockResolvedValueOnce([]).mockResolvedValue([{ run_id: 'r-1', status: 'completed' }]);
    fetchRunListCountsMock.mockResolvedValueOnce({ count: 0 }).mockResolvedValue({ count: 1, by_status: { completed: 1 } });
    const { result, unmount } = renderHook(() => useRunList());
    try {
      await act(async () => { await vi.advanceTimersByTimeAsync(0); });
      expect(result.current.total).toBe(0);
      await act(async () => { await vi.advanceTimersByTimeAsync(10000); });
      expect(result.current.runs).toEqual([{ run_id: 'r-1', status: 'completed' }]);
      expect(result.current.stats.completed).toBe(1);
      await act(async () => { await vi.advanceTimersByTimeAsync(10000); });
      expect(fetchRunsMock).toHaveBeenCalledTimes(3);
      expect(fetchRunListCountsMock).toHaveBeenCalledTimes(3);
      expect(fetchProjectsMock).toHaveBeenCalledTimes(1);
      expect(fetchRunCreatorsMock).toHaveBeenCalledTimes(1);
    } finally {
      unmount();
      vi.useRealTimers();
    }
  });

  it('stops list fallback after a full SSE snapshot and resumes after the stream becomes disabled', async () => {
    vi.useFakeTimers();
    useRunPollingMock.mockImplementation((...args) => useRunPollingActual.useRunPolling!(...args));
    let connected: Parameters<typeof streamSseEvents>[0] | undefined;
    let disconnect: (() => void) | undefined;
    vi.mocked(streamSseEvents).mockReset().mockResolvedValueOnce('disabled').mockImplementationOnce((options) => {
      connected = options;
      return new Promise((resolve) => {
        disconnect = () => resolve('closed');
        options.signal.addEventListener('abort', disconnect, { once: true });
      });
    }).mockResolvedValue('disabled');
    const wrapper = ({ children }: PropsWithChildren) => <RunEventSessionContext.Provider value="list-session">{children}</RunEventSessionContext.Provider>;
    const { result, unmount } = renderHook(() => useRunList(), { wrapper });
    try {
      await act(async () => { await vi.advanceTimersByTimeAsync(10000); });
      expect(fetchRunsMock).toHaveBeenCalledTimes(2);
      await act(async () => { await vi.advanceTimersByTimeAsync(62_000); });
      expect(connected).toBeDefined();
      act(() => connected!.onEvent({ event: 'run.snapshot', data: JSON.stringify({
        schemaVersion: 1, snapshotId: 'snapshot', part: 0, complete: true, runs: [],
        counts: { total: 0, byStatus: {} },
      }) }));
      const duringSse = fetchRunsMock.mock.calls.length;
      expect(result.current.total).toBe(0);
      await act(async () => { await vi.advanceTimersByTimeAsync(10_000); });
      expect(fetchRunsMock).toHaveBeenCalledTimes(duringSse);
      await act(async () => { disconnect!(); await vi.advanceTimersByTimeAsync(12000); });
      expect(fetchRunsMock.mock.calls.length).toBeGreaterThan(duringSse);
      expect(result.current.total).toBe(12);
    } finally {
      unmount();
      vi.useRealTimers();
    }
  });
});
