import {
  describe, it, expect, vi, beforeEach, afterEach,
} from 'vitest';
import { renderHook, act } from '@testing-library/react';
import { apiRequest } from '../api/request.js';
import { useRunHooksPolling } from './useRunHooksPolling.js';

vi.mock('../api/request.js', () => ({ apiRequest: vi.fn() }));

function hookCallCount() {
  return apiRequest.mock.calls.filter(
    ([path]) => path.includes('/inbound-hooks') || path.includes('/outbound-records'),
  ).length;
}

async function flush() {
  // Дать отработать микротаскам внутри act (Promise.all + setState).
  await act(async () => {
    await Promise.resolve();
    await Promise.resolve();
  });
}

describe('useRunHooksPolling', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    apiRequest.mockReset();
    apiRequest.mockResolvedValue([]);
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
      ({ enabled }) => useRunHooksPolling('run-1', { enabled, poll: true }),
      { initialProps: { enabled: false } },
    );
    await flush();
    expect(hookCallCount()).toBe(0);

    rerender({ enabled: true });
    await flush();
    expect(hookCallCount()).toBe(2);
  });
});
