import { act, renderHook } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { apiRequest } from '@shared/api/request';
import { useDiagnosis } from './useSimpleRun';
import { readSnapshot } from '../api/simpleRunApi';

vi.mock('@shared/api/request', () => ({ apiRequest: vi.fn() }));
afterEach(() => { vi.useRealTimers(); vi.resetAllMocks(); });

describe('Simple Mode owner reads', () => {
  it('bounds retries, allows manual recovery and considers both streams', async () => {
    vi.useFakeTimers();
    vi.mocked(apiRequest).mockRejectedValue({ status: 503 });
    const { result } = renderHook(() => useDiagnosis('r', 'failed'));
    await act(() => vi.advanceTimersByTimeAsync(18_000));
    expect(apiRequest).toHaveBeenCalledTimes(3);
    expect(result.current?.unavailable).toBe(true);
    vi.mocked(apiRequest).mockResolvedValueOnce({ execution: 'n', retryable: true })
      .mockResolvedValueOnce({ content: 'warning', offset: 7 }).mockResolvedValueOnce({ content: 'Permission denied', offset: 17 });
    act(() => result.current?.refresh?.());
    await act(() => vi.advanceTimersByTimeAsync(1));
    expect(result.current?.log).toContain('Permission denied');
    expect(result.current?.log).toContain('warning');
    expect(result.current?.retryable).toBe(true);
  });

  it('loads the evidence only when visible and shares action flags across modes', async () => {
    vi.useFakeTimers();
    vi.mocked(apiRequest).mockResolvedValueOnce({ execution: 'n', retryable: true })
      .mockResolvedValueOnce({ content: 'warning', offset: 7 }).mockResolvedValueOnce({ content: 'error', offset: 5 });
    const { result, rerender } = renderHook(visible => useDiagnosis('r', 'failed', visible), { initialProps: false });
    await act(() => vi.advanceTimersByTimeAsync(5000));
    expect(apiRequest).toHaveBeenCalledTimes(1);
    expect(result.current?.retryable).toBe(true);
    rerender(true);
    await act(() => vi.advanceTimersByTimeAsync(1));
    expect(result.current?.log).toBe('stderr\nwarning\nstdout\nerror');
    rerender(false);
    rerender(true);
    await act(() => vi.advanceTimersByTimeAsync(5000));
    expect(apiRequest).toHaveBeenCalledTimes(3);
  });

  it('replaces an unfinished line when resuming a paged running log', async () => {
    vi.mocked(apiRequest).mockResolvedValueOnce({ content: 'complete\n', offset: 20, next: 73 })
      .mockResolvedValueOnce({ content: 'last', offset: 20, resume: 81, unstable: 4 });
    const snapshot = await readSnapshot('r', 'n', 'stdout', false, new AbortController().signal, {
      content: 'stable\ncomp', lines: 2, running: true, offset: 11, resume: 42, unstable: 4,
    });
    expect(vi.mocked(apiRequest).mock.calls.map(([url]) => url.split('&cursor=')[1])).toEqual(['42', '73']);
    expect(snapshot).toMatchObject({ content: 'stable\ncomplete\nlast', resume: 81, unstable: 4 });
  });

  it('rejects repeated cursors and a late page after cancellation', async () => {
    const controller = new AbortController();
    vi.mocked(apiRequest).mockResolvedValue({ content: 'part', offset: 13, next: 1 });
    await expect(readSnapshot('r', 'n', 'stdout', false, controller.signal)).rejects.toThrow();
    expect(apiRequest).toHaveBeenCalledTimes(2);
    const pending = readSnapshot('r', 'n', 'stdout', false, controller.signal);
    controller.abort();
    await expect(pending).rejects.toMatchObject({ name: 'AbortError' });
    expect(apiRequest).toHaveBeenCalledTimes(3);
  });

  it('never returns a partial or mixed log snapshot', async () => {
    vi.mocked(apiRequest).mockResolvedValueOnce({ content: 'first', offset: 9, next: 1 })
      .mockResolvedValueOnce({ content: 'late', offset: 10 });
    await expect(readSnapshot('r', 'n', 'stdout', false, new AbortController().signal)).rejects.toThrow();
  });
});
