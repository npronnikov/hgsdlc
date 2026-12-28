import { act, renderHook } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { apiRequest } from '@shared/api/request';
import { useDiagnosis, useLogSnapshot } from './useSimpleRun';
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

describe('Simple Mode live log', () => {
  const live = { content: 'old', lines: 1, offset: 3, running: true, resume: 42 };
  const done = { content: 'new', lines: 1, offset: 3, running: false };
  const advance = (ms: number) => act(() => vi.advanceTimersByTimeAsync(ms));

  it.each([400, 401, 403, 404, 409, 410])('stops after the first %i without a cursor', async status => {
    vi.useFakeTimers();
    const onDenied = vi.fn();
    vi.mocked(apiRequest).mockRejectedValue({ status });
    const { result } = renderHook(() => useLogSnapshot('r', 'n', 'stdout', true, true, onDenied));
    await advance(60_000);
    expect(apiRequest).toHaveBeenCalledTimes(1);
    expect(onDenied).toHaveBeenCalledTimes(1);
    expect(onDenied).toHaveBeenCalledWith({ status });
    expect(result.current.error).toBe(true);
    expect(!!result.current.refresh).toBe(status !== 401 && status !== 403);
  });

  it('backs off transient failures, then allows a manual retry and resumes normal polling', async () => {
    vi.useFakeTimers();
    vi.mocked(apiRequest).mockRejectedValueOnce({ status: 503 }).mockRejectedValueOnce({ status: 408 })
      .mockRejectedValueOnce({ status: 429 }).mockResolvedValueOnce(live).mockResolvedValueOnce(done);
    const { result } = renderHook(() => useLogSnapshot('r', 'n', 'stdout', false, true));
    await advance(4999);
    expect(apiRequest).toHaveBeenCalledTimes(1);
    await advance(10_000);
    expect(apiRequest).toHaveBeenCalledTimes(2);
    await advance(60_000);
    expect(apiRequest).toHaveBeenCalledTimes(3);
    await act(async () => { await result.current.refresh?.(); });
    expect(result.current.error).toBe(false);
    expect(result.current.data).toEqual(live);
    await advance(2500);
    expect(result.current.data).toEqual(done);
    await advance(60_000);
    expect(apiRequest).toHaveBeenCalledTimes(5);
  });

  it('restarts from scratch after an expired resume cursor, without mixing pages or revoking access', async () => {
    vi.useFakeTimers();
    const onDenied = vi.fn();
    vi.mocked(apiRequest).mockResolvedValueOnce(live).mockRejectedValueOnce({ status: 409 })
      .mockResolvedValueOnce(done);
    const { result } = renderHook(() => useLogSnapshot('r', 'n', 'stdout', true, true, onDenied));
    await advance(2500);
    expect(vi.mocked(apiRequest).mock.calls.map(([url]) => url.split('&cursor=')[1])).toEqual([undefined, '42', undefined]);
    expect(result.current.data).toEqual(done);
    expect(onDenied).not.toHaveBeenCalled();
  });

  it('allows only one fresh read if a continuation expires again', async () => {
    vi.useFakeTimers();
    const page = { content: 'partial', offset: 10, next: 7 };
    vi.mocked(apiRequest).mockResolvedValueOnce(page).mockRejectedValueOnce({ status: 409 })
      .mockResolvedValueOnce(page).mockRejectedValue({ status: 409 });
    const { result } = renderHook(() => useLogSnapshot('r', 'n', 'stdout', true, true));
    await advance(60_000);
    expect(apiRequest).toHaveBeenCalledTimes(4);
    expect(result.current.data).toBeUndefined();
    expect(result.current.error).toBe(true);
  });

  it('never restarts a copy on a different snapshot', async () => {
    vi.useFakeTimers();
    vi.mocked(apiRequest).mockResolvedValueOnce(live).mockResolvedValueOnce({ content: 'first', offset: 9, next: 8 })
      .mockRejectedValueOnce({ status: 409 }).mockResolvedValueOnce(done);
    const { result } = renderHook(() => useLogSnapshot('r', 'n', 'stdout', true, true));
    await advance(0);
    await expect(result.current.full()).rejects.toMatchObject({ status: 409 });
    expect(apiRequest).toHaveBeenCalledTimes(3);
    expect(result.current.data).toEqual(live);
    expect(result.current.error).toBe(false);
  });

  it('clears a running log and cancels a late copy when access is revoked on resume', async () => {
    vi.useFakeTimers();
    const onDenied = vi.fn();
    let finishCopy!: () => void;
    vi.mocked(apiRequest).mockResolvedValueOnce(live)
      .mockImplementationOnce(() => new Promise(resolve => { finishCopy = () => resolve(done); }))
      .mockRejectedValue({ status: 403 });
    const { result } = renderHook(() => useLogSnapshot('r', 'n', 'stdout', true, true, onDenied));
    await advance(0);
    const copy = result.current.full();
    await advance(60_000);
    finishCopy();
    await expect(copy).rejects.toMatchObject({ name: 'AbortError' });
    expect(apiRequest).toHaveBeenCalledTimes(3);
    expect(onDenied).toHaveBeenCalledTimes(1);
    expect(onDenied).toHaveBeenCalledWith({ status: 403 });
    expect(result.current.data).toBeUndefined();
    expect(result.current.refresh).toBeUndefined();
  });

  it('ignores a stale denial after a stream change and resets the retry budget when reactivated', async () => {
    vi.useFakeTimers();
    const onDenied = vi.fn();
    let reject!: (error: unknown) => void;
    vi.mocked(apiRequest).mockImplementationOnce(() => new Promise((_, fail) => { reject = fail; }))
      .mockRejectedValueOnce({ status: 404 }).mockResolvedValueOnce(done);
    const { result, rerender } = renderHook(({ stream, active }) => useLogSnapshot('r', 'n', stream, true, active, onDenied),
      { initialProps: { stream: 'stdout', active: true } });
    await advance(0);
    rerender({ stream: 'stderr', active: true });
    expect(vi.mocked(apiRequest).mock.calls[0]?.[1]?.signal?.aborted).toBe(true);
    reject({ status: 403 });
    await advance(5000);
    expect(onDenied).toHaveBeenCalledTimes(1);
    expect(onDenied).toHaveBeenCalledWith({ status: 404 });
    expect(result.current.error).toBe(true);
    rerender({ stream: 'stderr', active: false });
    await advance(5000);
    expect(apiRequest).toHaveBeenCalledTimes(2);
    rerender({ stream: 'stderr', active: true });
    await advance(0);
    expect(result.current.data).toEqual(done);
    expect(result.current.error).toBe(false);
  });
});
