/**
 * Перенос frontend/src/hooks/useRunHooksPolling.test.jsx.
 *
 * Контракт 1:1 с v1: hook должен
 *   - не дёргать /inbound-hooks и /outbound-records пока enabled=false или runId отсутствует;
 *   - при poll=false — загрузить одну пару запросов и не опрашивать дальше;
 *   - при poll=true — повторять запросы каждые intervalMs, пока enabled;
 *   - реагировать на переворот enabled false→true.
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
    ([path]) => path.includes('/inbound-hooks') || path.includes('/outbound-records'),
  ).length;
}

async function flush(): Promise<void> {
  // Дать отработать микротаскам внутри act (Promise.all + setState).
  await act(async () => {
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
    expect(hookCallCount()).toBe(2); // inbound + outbound, единственный цикл
    await act(async () => {
      vi.advanceTimersByTime(15000);
    });
    await flush();
    expect(hookCallCount()).toBe(2); // интервала нет — больше не дёргается
  });

  it('polls on the interval while enabled and active', async () => {
    renderHook(() => useRunHooksPolling('run-1', { enabled: true, poll: true, intervalMs: 5000 }));
    await flush();
    expect(hookCallCount()).toBe(2); // первый цикл на маунте
    await act(async () => {
      vi.advanceTimersByTime(5000);
    });
    await flush();
    expect(hookCallCount()).toBe(4); // второй цикл
    await act(async () => {
      vi.advanceTimersByTime(5000);
    });
    await flush();
    expect(hookCallCount()).toBe(6); // третий цикл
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
    expect(hookCallCount()).toBe(2);
  });
});
