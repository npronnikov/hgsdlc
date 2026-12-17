import { act, renderHook } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { useRunPolling } from './useRunPolling';

describe('useRunPolling', () => {
  beforeEach(() => vi.useFakeTimers());
  afterEach(() => vi.useRealTimers());

  async function advance(ms: number): Promise<void> {
    await act(async () => { await vi.advanceTimersByTimeAsync(ms); });
  }

  it('initially reads once, starts and stops repeating without another initial request', async () => {
    const fetcher = vi.fn(async () => {});
    const { result, rerender } = renderHook(({ repeat }) => useRunPolling(fetcher, [], {
      intervalMs: 1000, repeat,
    }), { initialProps: { repeat: false } });
    await advance(0);
    await advance(3000);
    expect(fetcher).toHaveBeenCalledTimes(1);
    rerender({ repeat: true });
    await advance(0);
    expect(fetcher).toHaveBeenCalledTimes(1);
    await advance(1000);
    expect(fetcher).toHaveBeenCalledTimes(2);
    rerender({ repeat: false });
    await advance(3000);
    expect(fetcher).toHaveBeenCalledTimes(2);
    await act(async () => { await result.current(); });
    expect(fetcher).toHaveBeenCalledTimes(3);
    await advance(3000);
    expect(fetcher).toHaveBeenCalledTimes(3);
  });

  it('a manual refresh aborts the current request and only its generation schedules the next tick', async () => {
    const responses: Array<{ signal: AbortSignal; resolve: () => void }> = [];
    const fetcher = vi.fn((signal: AbortSignal) => new Promise<void>((resolve) => responses.push({ signal, resolve })));
    const { result, unmount } = renderHook(() => useRunPolling(fetcher, [], { intervalMs: 1000 }));
    await advance(0);
    await advance(3000);
    expect(fetcher).toHaveBeenCalledTimes(1);
    let manual!: Promise<void>;
    act(() => { manual = result.current(); });
    expect(responses[0]?.signal.aborted).toBe(true);
    expect(fetcher).toHaveBeenCalledTimes(2);
    await act(async () => { responses[0]?.resolve(); });
    await advance(3000);
    expect(fetcher).toHaveBeenCalledTimes(2);
    await act(async () => { responses[1]?.resolve(); await manual; });
    await advance(1000);
    expect(fetcher).toHaveBeenCalledTimes(3);
    unmount();
    expect(responses[2]?.signal.aborted).toBe(true);
  });

  it('does not make automatic requests in a hidden tab', async () => {
    const hidden = vi.spyOn(document, 'hidden', 'get').mockReturnValue(true);
    try {
      const fetcher = vi.fn(async () => {});
      renderHook(() => useRunPolling(fetcher, [], { intervalMs: 1000 }));
      await advance(3000);
      expect(fetcher).not.toHaveBeenCalled();
      hidden.mockReturnValue(false);
      await advance(1000);
      expect(fetcher).toHaveBeenCalledTimes(1);
    } finally {
      hidden.mockRestore();
    }
  });
});
