/**
 * useRunPolling (flow-debug): специализированный опросщик run/nodes для FlowDebugger.
 *
 * Пины планировщика:
 *   - ровно 2 запроса на тик (/runs/:id + /runs/:id/nodes), к /runs/:id/gates — ноль;
 *   - на терминальном статусе опрос останавливается (enabled flip), refresh() после
 *     retry и смена runId перезапускают его;
 *   - AbortError глотается без записи в error;
 *   - адаптивный интервал: 2s пока run активен, 10s пока run неизвестен.
 */
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, renderHook } from '@testing-library/react';

vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  return { ...actual, apiRequest: vi.fn() };
});

import { apiRequest } from '@shared/index';
import { useRunPolling } from './useRunPolling';

function callPaths(): string[] {
  return vi.mocked(apiRequest).mock.calls.map(([path]) => path);
}

function mockRunResponse(status: string): void {
  vi.mocked(apiRequest).mockImplementation(async (path: string) => {
    if (path.endsWith('/nodes')) return [];
    return { run_id: 'run-1', status };
  });
}

async function tickFor(ms: number): Promise<void> {
  await act(async () => {
    vi.advanceTimersByTime(ms);
    for (let i = 0; i < 10; i += 1) {
      await Promise.resolve();
    }
  });
}

describe('useRunPolling (flow-debug)', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    vi.mocked(apiRequest).mockReset();
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('does NOT fetch when runId is missing', async () => {
    renderHook(() => useRunPolling(null));
    await tickFor(0);
    expect(callPaths()).toEqual([]);
  });

  it('fetches exactly run + nodes per tick and never /gates', async () => {
    mockRunResponse('running');
    renderHook(() => useRunPolling('run-1'));
    await tickFor(0);
    expect(callPaths()).toEqual(['/runs/run-1', '/runs/run-1/nodes']);
    await tickFor(2000);
    expect(callPaths()).toEqual([
      '/runs/run-1', '/runs/run-1/nodes',
      '/runs/run-1', '/runs/run-1/nodes',
    ]);
    expect(callPaths().filter((path) => path.includes('/gates'))).toHaveLength(0);
  });

  it('stops polling at terminal status and restarts after refresh() of a retried run', async () => {
    mockRunResponse('completed');
    const { result } = renderHook(() => useRunPolling('run-1'));
    await tickFor(0);
    expect(callPaths()).toHaveLength(2);
    expect(result.current.isActive).toBe(false);
    await tickFor(60000);
    expect(callPaths()).toHaveLength(2);

    // retry: бэкенд перевёл ран в активный; refresh() переворачивает enabled —
    // планировщик перезапускается немедленным тиком и дальше тикает каждые 2s.
    mockRunResponse('running');
    await act(async () => {
      await result.current.refresh();
    });
    expect(result.current.isActive).toBe(true);
    await tickFor(0);
    await tickFor(2000);
    expect(callPaths().filter((path) => path === '/runs/run-1')).toHaveLength(4);
  });

  it('restarts polling for a new runId even after a terminal run', async () => {
    mockRunResponse('completed');
    const { rerender } = renderHook(
      ({ runId }: { runId: string | null }) => useRunPolling(runId),
      { initialProps: { runId: 'run-1' } },
    );
    await tickFor(0);
    expect(callPaths()).toHaveLength(2);

    vi.mocked(apiRequest).mockImplementation(async (path: string) => {
      if (path.endsWith('/nodes')) return [];
      return { run_id: 'run-2', status: 'running' };
    });
    rerender({ runId: 'run-2' });
    await tickFor(0);
    expect(callPaths().slice(2)).toEqual(['/runs/run-2', '/runs/run-2/nodes']);
    await tickFor(2000);
    expect(callPaths().filter((path) => path === '/runs/run-2')).toHaveLength(2);
  });

  it('swallows AbortError without setting error', async () => {
    vi.mocked(apiRequest).mockImplementation(async () => {
      const err = new Error('aborted');
      err.name = 'AbortError';
      throw err;
    });
    const { result } = renderHook(() => useRunPolling('run-1'));
    await tickFor(0);
    expect(result.current.error).toBeNull();
  });

  it('polls at 2s once the run is active, but 10s while the run is unknown', async () => {
    vi.mocked(apiRequest).mockImplementation(async (path: string) => {
      if (path.endsWith('/nodes')) return [];
      throw new Error('network down');
    });
    renderHook(() => useRunPolling('run-1'));
    await tickFor(0);
    expect(callPaths()).toHaveLength(2);
    await tickFor(2000);
    expect(callPaths()).toHaveLength(2);
    await tickFor(8000);
    expect(callPaths()).toHaveLength(4);
  });

  it('refresh() resets loading around the direct reload', async () => {
    mockRunResponse('running');
    const { result } = renderHook(() => useRunPolling('run-1'));
    await tickFor(0);
    expect(result.current.loading).toBe(false);

    let resolveRun: (value: unknown) => void = () => {};
    vi.mocked(apiRequest).mockImplementation(async (path: string) => {
      if (path.endsWith('/nodes')) return [];
      return new Promise((resolve) => {
        resolveRun = resolve;
      });
    });
    let refreshPromise: Promise<void> = Promise.resolve();
    await act(async () => {
      refreshPromise = result.current.refresh();
      await Promise.resolve();
    });
    expect(result.current.loading).toBe(true);
    await act(async () => {
      resolveRun({ run_id: 'run-1', status: 'running' });
      await refreshPromise;
    });
    expect(result.current.loading).toBe(false);
  });
});
