import { act, renderHook } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { apiRequest, message } from '@shared/index';
import { fetchRuntimeSettings } from '@shared/api/lookups';
import { useServerStateMetrics } from './useServerStateMetrics';

vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  return {
    ...actual,
    apiRequest: vi.fn(),
    message: { success: vi.fn(), warning: vi.fn(), error: vi.fn(), errorFrom: vi.fn() },
  };
});

vi.mock('@shared/api/lookups', async () => {
  const actual = await vi.importActual<typeof import('@shared/api/lookups')>('@shared/api/lookups');
  return { ...actual, fetchRuntimeSettings: vi.fn() };
});

const requestMock = vi.mocked(apiRequest);
const runtimeSettingsMock = vi.mocked(fetchRuntimeSettings);

const MINUTE = 60_000;
const WORKERS_PATH = '/runtime/server-state/workers';

function mockMetricResult(result?: { samples: [] }): void {
  requestMock.mockImplementation(async (path) => {
    if (path === WORKERS_PATH) return { selection_required: false, workers: [] };
    if (result == null) throw new Error('network down');
    return result;
  });
}

async function startPolling(): Promise<void> {
  await act(async () => { await vi.advanceTimersByTimeAsync(0); });
  await act(async () => { await vi.advanceTimersByTimeAsync(0); });
}

function metricsCalls(): Array<{ from: number; to: number }> {
  return requestMock.mock.calls
    .filter(([path]) => typeof path === 'string' && path.startsWith('/runtime/server-state/metrics'))
    .map(([path]) => {
      const query = new URLSearchParams(String(path).split('?')[1]);
      return {
        from: Date.parse(query.get('from') ?? ''),
        to: Date.parse(query.get('to') ?? ''),
      };
    });
}

describe('useServerStateMetrics', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    requestMock.mockReset();
    mockMetricResult({ samples: [] });
    runtimeSettingsMock.mockReset();
    runtimeSettingsMock.mockResolvedValue({ server_metric_interval_seconds: 5 } as never);
    vi.mocked(message.errorFrom).mockClear();
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('loads the live window once and re-fetches it on the sampling interval', async () => {
    const { result } = renderHook(() => useServerStateMetrics(false));
    await startPolling();
    const first = metricsCalls();
    expect(first).toHaveLength(1);
    expect(first[0]!.to - first[0]!.from).toBe(60 * MINUTE);
    expect(result.current.canGoForward).toBe(false);

    // интервал из настроек применяется асинхронно — ждём, затем пересоздаём poll
    // (шаг назад/вперёд), чтобы тик перепланировался уже на 5с, а не на дефолт 10с
    await vi.waitFor(() => expect(result.current.intervalSeconds).toBe(5));
    act(() => result.current.stepBack());
    act(() => result.current.stepForward());
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });
    const calls = metricsCalls();
    // вызов 2 — историческое окно (stepBack), вызов 3 — вернувшийся poll:
    // окно снова «живое», from отличается от исходного лишь на время ожидания настроек
    expect(calls).toHaveLength(3);
    expect(calls[2]!.from - calls[0]!.from).toBeGreaterThanOrEqual(0);
    expect(calls[2]!.from - calls[0]!.from).toBeLessThan(60_000);
    expect(calls[1]!.from).toBeLessThan(calls[0]!.from);

    await act(async () => {
      await vi.advanceTimersByTimeAsync(5000);
    });
    const refreshed = metricsCalls();
    expect(refreshed).toHaveLength(4);
    // текущее окно анкерится к now: from сдвинулся ровно на интервал сэмплирования
    expect(refreshed[3]!.from - refreshed[2]!.from).toBe(5000);
  });

  it('shifts the window by its size on stepBack and pauses auto-refresh', async () => {
    const { result } = renderHook(() => useServerStateMetrics(false));
    await startPolling();
    expect(metricsCalls()).toHaveLength(1);

    act(() => result.current.stepBack());
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });
    const calls = metricsCalls();
    expect(calls).toHaveLength(2);
    // окно шагнуло назад ровно на свой размер (fake clock между тиками не двигался)
    expect(calls[0]!.from - calls[1]!.from).toBe(60 * MINUTE);
    expect(result.current.canGoForward).toBe(true);

    const before = calls.length;
    await act(async () => {
      await vi.advanceTimersByTimeAsync(30_000);
    });
    // авто-рефреш только на текущем окне — историческое окно не опрашивается
    expect(metricsCalls()).toHaveLength(before);
  });

  it('returns to the live window on stepForward and resumes polling', async () => {
    const { result } = renderHook(() => useServerStateMetrics(false));
    await startPolling();
    act(() => result.current.stepBack());
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });

    act(() => result.current.stepForward());
    expect(result.current.stepsBack).toBe(0);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });
    const calls = metricsCalls();
    // вернулись к тому же живому окну
    expect(calls[calls.length - 1]!.from).toBe(calls[0]!.from);

    await act(async () => {
      await vi.advanceTimersByTimeAsync(5000);
    });
    expect(metricsCalls()).toHaveLength(calls.length + 1);
  });

  it('resets stepsBack when the window size changes', async () => {
    const { result } = renderHook(() => useServerStateMetrics(false));
    await startPolling();
    act(() => result.current.stepBack());
    expect(result.current.stepsBack).toBe(1);

    act(() => result.current.setWindowMinutes(15));
    expect(result.current.stepsBack).toBe(0);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });
    const calls = metricsCalls();
    expect(calls[calls.length - 1]!.to - calls[calls.length - 1]!.from).toBe(15 * MINUTE);
  });

  it('clears the previous worker and ignores its pending response when selection changes', async () => {
    const makeSample = (cpu: number) => ({
      captured_at: new Date().toISOString(),
      cpu_percent: cpu,
      mem_used_bytes: 10,
      mem_total_bytes: 20,
    });
    let finishFirst: ((value: { samples: Array<ReturnType<typeof makeSample>> }) => void) | undefined;
    let firstSignal: AbortSignal | undefined;
    requestMock.mockImplementation(async (path, options) => {
      if (path === WORKERS_PATH) {
        return {
          selection_required: true,
          workers: [
            { worker_id: 'A', incarnation_id: '1', online: true },
            { worker_id: 'B', incarnation_id: '2', online: false },
          ],
        };
      }
      if (path.includes('worker_id=A')) {
        firstSignal = options?.signal ?? undefined;
        return new Promise((resolve) => { finishFirst = resolve; });
      }
      return { samples: [makeSample(32)], latest: makeSample(42) };
    });

    const { result } = renderHook(() => useServerStateMetrics(false));
    await act(async () => { await vi.advanceTimersByTimeAsync(0); });
    await act(async () => { await vi.advanceTimersByTimeAsync(0); });
    expect(result.current.selectedWorker?.worker_id).toBe('A');
    expect(firstSignal?.aborted).toBe(false);

    act(() => result.current.selectWorker('B'));
    expect(firstSignal?.aborted).toBe(true);
    expect(result.current.samples).toEqual([]);
    await act(async () => { await vi.advanceTimersByTimeAsync(0); });
    expect(result.current.selectedWorker?.online).toBe(false);
    expect(result.current.samples[0]?.cpu_percent).toBe(32);
    expect(result.current.latest?.cpuPercent).toBe(42);

    await act(async () => { finishFirst?.({ samples: [makeSample(99)] }); });
    expect(result.current.samples[0]?.cpu_percent).toBe(32);
  });

  it('issues no metric or settings requests in read-only mode', async () => {
    renderHook(() => useServerStateMetrics(true));

    await act(async () => {
      await vi.advanceTimersByTimeAsync(20_000);
    });

    expect(metricsCalls()).toHaveLength(0);
    expect(runtimeSettingsMock).not.toHaveBeenCalled();
    expect(message.errorFrom).not.toHaveBeenCalled();
  });

  it('applies a changed sampling interval via refreshInterval without remount', async () => {
    const { result } = renderHook(() => useServerStateMetrics(false));
    await startPolling();
    await vi.waitFor(() => expect(result.current.intervalSeconds).toBe(5));
    expect(runtimeSettingsMock).toHaveBeenCalledTimes(1);

    runtimeSettingsMock.mockResolvedValue({ server_metric_interval_seconds: 3600 } as never);
    await act(async () => {
      await result.current.refreshInterval();
    });

    expect(result.current.intervalSeconds).toBe(3600);
    expect(runtimeSettingsMock).toHaveBeenCalledTimes(2);
  });

  it('flags stale data after silent poll failures and clears it on recovery', async () => {
    const { result } = renderHook(() => useServerStateMetrics(false));
    await startPolling();
    await vi.waitFor(() => expect(result.current.intervalSeconds).toBe(5));
    expect(result.current.stale).toBe(false);

    mockMetricResult();
    await act(async () => {
      await vi.advanceTimersByTimeAsync(16_000);
    });

    expect(result.current.stale).toBe(true);
    expect(message.errorFrom).not.toHaveBeenCalled();

    mockMetricResult({ samples: [] });
    await act(async () => {
      await vi.advanceTimersByTimeAsync(5_000);
    });

    expect(result.current.stale).toBe(false);
  });
});
