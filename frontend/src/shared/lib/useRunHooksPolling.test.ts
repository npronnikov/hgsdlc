/**
 * Перенос frontend/src/hooks/useRunHooksPolling.test.jsx.
 *
 * Контракт (входящие вебхуки удалены, остался только /outbound-records): hook
 *   - не дёргает /outbound-records пока enabled=false или runId отсутствует;
 *   - при poll=false — загрузить один запрос и не опрашивать дальше;
 *   - при poll=true — повторять запрос каждые intervalMs, пока enabled;
 *   - реагирует на переворот enabled false→true.
 */
import {
  afterEach,
  beforeEach,
  describe,
  expect,
  it,
  vi,
} from 'vitest';
import { act, renderHook } from '@testing-library/react';

import { apiRequest } from '@shared/api/request';
import { useRunHooksPolling } from '@shared/lib/useRunHooksPolling';

vi.mock('@shared/api/request', () => ({ apiRequest: vi.fn() }));

function hookCallCount(): number {
  return vi.mocked(apiRequest).mock.calls.filter(
    ([path]) => path.includes('/outbound-records'),
  ).length;
}

async function flush(): Promise<void> {
  // Дать отработать микротаскам внутри act (promise + setState).
  await act(async () => {
    await vi.advanceTimersByTimeAsync(0);
    await Promise.resolve();
    await Promise.resolve();
  });
}

describe('useRunHooksPolling', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    vi.mocked(apiRequest).mockReset();
    vi.mocked(apiRequest).mockResolvedValue([]);
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('does NOT fetch when disabled (e.g. вкладка Hooks неактивна)', async () => {
    renderHook(() => useRunHooksPolling('run-1', { enabled: false, poll: true }));
    await flush();
    expect(hookCallCount()).toBe(0);
    await act(async () => {
      vi.advanceTimersByTime(10000);
    });
    expect(hookCallCount()).toBe(0);
  });

  it('does NOT fetch when runId is missing', async () => {
    renderHook(() => useRunHooksPolling(null, { enabled: true, poll: true }));
    await flush();
    expect(hookCallCount()).toBe(0);
  });

  it('fetches once but does NOT poll when run is finished (poll=false)', async () => {
    renderHook(() => useRunHooksPolling('run-1', { enabled: true, poll: false, intervalMs: 5000 }));
    await flush();
    expect(hookCallCount()).toBe(1); // единственный запрос
    await act(async () => {
      vi.advanceTimersByTime(15000);
    });
    await flush();
    expect(hookCallCount()).toBe(1); // интервала нет — больше не дёргается
  });

  it('polls on the interval while enabled and active', async () => {
    renderHook(() => useRunHooksPolling('run-1', { enabled: true, poll: true, intervalMs: 5000 }));
    await flush();
    expect(hookCallCount()).toBe(1); // первый запрос на маунте
    await act(async () => {
      vi.advanceTimersByTime(5000);
    });
    await flush();
    expect(hookCallCount()).toBe(2); // второй
    await act(async () => {
      vi.advanceTimersByTime(5000);
    });
    await flush();
    expect(hookCallCount()).toBe(3); // третий
  });

  it('starts fetching when enabled flips from false to true', async () => {
    const { rerender } = renderHook(
      ({ enabled }: { enabled: boolean }) => useRunHooksPolling('run-1', { enabled, poll: true }),
      { initialProps: { enabled: false } },
    );
    await flush();
    expect(hookCallCount()).toBe(0);

    rerender({ enabled: true });
    await flush();
    expect(hookCallCount()).toBe(1);
  });

  it('does not overlap slow requests and ignores the result of an abandoned run', async () => {
    let resolveOld!: (value: string[]) => void;
    vi.mocked(apiRequest).mockReturnValueOnce(new Promise((resolve) => { resolveOld = resolve; }));
    const { result, rerender } = renderHook(({ runId }) => useRunHooksPolling<string>(runId), {
      initialProps: { runId: 'old-run' },
    });
    await flush();
    const oldSignal = vi.mocked(apiRequest).mock.calls[0]?.[1]?.signal;
    await act(async () => { await vi.advanceTimersByTimeAsync(15000); });
    expect(hookCallCount()).toBe(1);
    vi.mocked(apiRequest).mockResolvedValue(['new']);
    rerender({ runId: 'new-run' });
    await flush();
    expect(oldSignal?.aborted).toBe(true);
    expect(result.current.outboundRecords).toEqual(['new']);
    await act(async () => { resolveOld(['old']); });
    expect(result.current.outboundRecords).toEqual(['new']);
  });

  it('reads the final outbound state once when polling stops', async () => {
    vi.mocked(apiRequest).mockResolvedValueOnce(['pending']).mockResolvedValueOnce(['delivered']);
    const { result, rerender } = renderHook(({ poll }) => useRunHooksPolling<string>('run-1', { poll }), {
      initialProps: { poll: true },
    });
    await flush();
    expect(result.current.outboundRecords).toEqual(['pending']);
    rerender({ poll: false });
    await flush();
    expect(result.current.outboundRecords).toEqual(['delivered']);
    await act(async () => { await vi.advanceTimersByTimeAsync(15000); });
    expect(hookCallCount()).toBe(2);
  });
});
