import { act, cleanup, renderHook } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { fetchNodeExecutionLog, type NodeExecutionLogResponse } from '../api';
import { useNodeExecutionLog } from './useNodeExecutionLog';

vi.mock('../api', () => ({ fetchNodeExecutionLog: vi.fn() }));

const fetchLog = vi.mocked(fetchNodeExecutionLog);
const attempt = { runId: 'run-1', nodeExecutionId: 'attempt-1' };

async function advance(ms: number) {
  await act(async () => { await vi.advanceTimersByTimeAsync(ms); });
}

describe('useNodeExecutionLog', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    fetchLog.mockReset();
  });

  afterEach(() => {
    cleanup();
    vi.useRealTimers();
  });

  it('batches frames while streaming and resumes a hidden reader from the last published bytes', async () => {
    let push!: (block: NodeExecutionLogResponse) => void;
    fetchLog.mockImplementationOnce((_run, _attempt, _offset, _source, signal, append) => {
      push = append!;
      return new Promise((_resolve, reject) => {
        signal?.addEventListener('abort', () => reject(new Error('hidden')), { once: true });
      });
    }).mockResolvedValueOnce({ content: 'c', offset: 3, running: false });
    const { result, rerender } = renderHook(({ visible }) => useNodeExecutionLog({ ...attempt, enabled: visible }), {
      initialProps: { visible: true },
    });
    await advance(0);
    await act(async () => {
      push({ content: 'a', offset: 1, running: true });
      push({ content: 'b', offset: 2, running: true });
    });
    expect(result.current.content).toBe('');
    await advance(32);
    expect(result.current.content).toBe('ab');
    await act(async () => { push({ content: 'c', offset: 3, running: true }); });
    rerender({ visible: false });
    await advance(100);
    expect(result.current.content).toBe('ab');
    rerender({ visible: true });
    await advance(0);
    expect(fetchLog.mock.calls[1]?.[2]).toBe(2);
    expect(result.current.content).toBe('abc');
  });

  it('rejects late blocks from the previous attempt and clears its source metadata', async () => {
    let finish!: (data: NodeExecutionLogResponse) => void;
    let emit!: (block: NodeExecutionLogResponse) => void;
    fetchLog.mockImplementationOnce((_run, _attempt, _offset, _source, _signal, append) => {
      emit = append!;
      return new Promise(resolve => { finish = resolve; });
    }).mockResolvedValueOnce({ content: '', offset: 0, running: false, hasStderr: false, fileId: null });
    const { result, rerender } = renderHook(({ id }) => useNodeExecutionLog({ ...attempt, nodeExecutionId: id }), {
      initialProps: { id: 'one' },
    });
    await advance(0);
    await act(async () => { emit({ content: 'old', offset: 3, running: true, fileId: 'old' }); });
    rerender({ id: 'two' });
    await advance(0);
    await act(async () => {
      emit({ content: 'late', offset: 7, running: true, fileId: 'old' });
      finish({ content: '', offset: 7, running: true, hasStderr: true });
    });
    expect(result.current).toMatchObject({ content: '', running: false, missing: true, hasStderr: false });
    expect(fetchLog.mock.calls[1]?.[2]).toBe(0);
  });

  it('keeps an existing empty log distinct from a missing file', async () => {
    fetchLog.mockResolvedValueOnce({ content: '', offset: 0, fileId: 'existing', running: false });
    const { result } = renderHook(() => useNodeExecutionLog(attempt));
    await advance(0);
    expect(result.current.missing).toBe(false);
  });

  it('reopens a replacement even if the old cursor matches its size', async () => {
    fetchLog.mockResolvedValueOnce({ content: 'first', offset: 5, fileId: 'original', running: true })
      .mockResolvedValueOnce({ content: '', from: 5, offset: 5, fileId: 'replacement', running: true })
      .mockResolvedValueOnce({ content: 'other', from: 0, offset: 5, fileId: 'replacement', running: true });
    const { result } = renderHook(() => useNodeExecutionLog(attempt));
    await advance(0);
    await advance(2000);
    expect(fetchLog.mock.calls.map(call => call[2])).toEqual([0, 5, 0]);
    expect(result.current.content).toBe('other');
  });

  it('rechecks a paused attempt when its observed status changes without losing the byte cursor', async () => {
    fetchLog.mockResolvedValueOnce({ content: 'before', offset: 6, running: false, complete: true, hasStderr: false })
      .mockResolvedValueOnce({ content: 'after', offset: 11, running: true, hasStderr: true });
    const { result, rerender } = renderHook(({ status }) => useNodeExecutionLog({ ...attempt, attemptStatus: status }), {
      initialProps: { status: 'waiting' },
    });
    await advance(0);
    await advance(10000);
    expect(fetchLog).toHaveBeenCalledTimes(1);
    rerender({ status: 'running' });
    await advance(0);
    expect(fetchLog.mock.calls[1]?.[2]).toBe(6);
    expect(result.current.content).toBe('beforeafter');
    expect(result.current.hasStderr).toBe(true);
    expect(result.current.running).toBe(true);
  });

  it('does not reopen a stable EOF when the node list catches up with the log', async () => {
    fetchLog.mockResolvedValueOnce({ content: 'first', offset: 5, running: true })
      .mockResolvedValueOnce({ content: 'late', offset: 9, running: false, complete: true })
      .mockResolvedValueOnce({ content: '', offset: 9, running: false, complete: true });
    const { result, rerender } = renderHook(({ status }) => useNodeExecutionLog({ ...attempt, attemptStatus: status }), {
      initialProps: { status: 'running' },
    });
    await advance(0);
    await advance(2000);
    await advance(2000);
    expect(result.current.running).toBe(false);
    rerender({ status: 'succeeded' });
    await advance(15000);
    expect(fetchLog).toHaveBeenCalledTimes(3);
    expect(result.current.content).toBe('firstlate');
  });

  it('drains late output until the terminal byte cursor stops moving', async () => {
    fetchLog.mockResolvedValueOnce({ content: 'first', offset: 5, running: true })
      .mockResolvedValueOnce({ content: '', offset: 5, running: false, complete: true })
      .mockResolvedValueOnce({ content: 'late', offset: 9, running: false, complete: true })
      .mockResolvedValueOnce({ content: '', offset: 9, running: false, complete: true });
    const { result } = renderHook(() => useNodeExecutionLog(attempt));
    await advance(0);
    await advance(2000);
    expect(result.current.running).toBe(true);
    await advance(2000);
    expect(result.current.content).toBe('firstlate');
    expect(result.current.running).toBe(true);
    await advance(2000);
    expect(fetchLog.mock.calls[3]?.[2]).toBe(9);
    expect(result.current.running).toBe(false);
    await advance(20000);
    expect(fetchLog).toHaveBeenCalledTimes(4);
  });

  it('resumes an interrupted response from the last accepted raw byte, including filtered blocks', async () => {
    fetchLog.mockImplementationOnce(async (_run, _attempt, _offset, _source, _signal, append) => {
      append?.({ content: 'Привет', offset: 12, running: true });
      append?.({ content: '', offset: 43, running: true });
      throw new Error('Incomplete stream');
    }).mockResolvedValueOnce({ content: '!', offset: 44, running: true });
    const { result } = renderHook(() => useNodeExecutionLog(attempt));
    await advance(0);
    expect(result.current.content).toBe('Привет');
    await advance(1999);
    expect(fetchLog).toHaveBeenCalledTimes(1);
    await advance(1);
    expect(fetchLog.mock.calls[1]?.[2]).toBe(43);
    expect(result.current.content).toBe('Привет!');
  });

  it('bounds retries and allows an explicit retry without clearing the model', async () => {
    fetchLog.mockResolvedValueOnce({ content: 'saved', offset: 5, running: true })
      .mockRejectedValue(new Error('offline'));
    const { result } = renderHook(() => useNodeExecutionLog(attempt));
    await advance(0);
    await advance(2000);
    for (const delay of [2000, 5000, 10000]) {
      const count = fetchLog.mock.calls.length;
      await advance(delay - 1);
      expect(fetchLog).toHaveBeenCalledTimes(count);
      await advance(1);
      expect(fetchLog).toHaveBeenCalledTimes(count + 1);
    }
    await advance(60000);
    expect(fetchLog).toHaveBeenCalledTimes(5);
    expect(result.current.failed).toBe(true);
    expect(result.current.content).toBe('saved');
    fetchLog.mockResolvedValueOnce({ content: '!', offset: 6, running: false, complete: true });
    await act(async () => { result.current.retry?.(); });
    await advance(0);
    expect(fetchLog.mock.calls[5]?.[2]).toBe(5);
    expect(result.current.content).toBe('saved!');
    expect(result.current.failed).toBe(false);
  });

  it('aborts a stalled read and retries after the idle deadline', async () => {
    fetchLog.mockImplementationOnce((_run, _attempt, _offset, _source, signal) =>
      new Promise((_resolve, reject) => {
        signal?.addEventListener('abort', () => reject(new Error('idle timeout')), { once: true });
      })).mockResolvedValueOnce({ content: 'ok', offset: 2, running: false, complete: true });
    const { result } = renderHook(() => useNodeExecutionLog(attempt));
    await advance(30000);
    expect(fetchLog.mock.calls[0]?.[4]?.aborted).toBe(true);
    await advance(2000);
    expect(result.current.content).toBe('ok');
    expect(result.current.running).toBe(false);
  });

  it.each([{ status: 403 }, new Error('401-Unauthorized')])('stops on access denial %s', async (failure) => {
    fetchLog.mockRejectedValue(failure);
    const { result } = renderHook(() => useNodeExecutionLog(attempt));
    await advance(0);
    expect(result.current.failed).toBe(true);
    await advance(60000);
    expect(fetchLog).toHaveBeenCalledTimes(1);
  });

  it('shows an oversized AI event notice even for an empty terminal window', async () => {
    fetchLog.mockResolvedValueOnce({ content: '', from: 4000000, offset: 4000000,
      oversizedEvent: true, running: false, complete: true });
    const { result } = renderHook(() => useNodeExecutionLog(attempt));
    await advance(0);
    expect(result.current.oversizedEvent).toBe(true);
    expect(result.current.running).toBe(false);
    expect(result.current.content).toBe('');
  });

  it('evicts old blocks by source bytes and replaces the tail after a gap', async () => {
    const limit = 3 * 1024 * 1024;
    fetchLog.mockResolvedValueOnce({ content: 'old', offset: 3, running: true })
      .mockResolvedValueOnce({ content: 'middle', from: 3, offset: limit, running: true })
      .mockResolvedValueOnce({ content: 'new', from: limit, offset: limit + 3, running: true })
      .mockResolvedValueOnce({ content: 'fresh', from: limit * 3, offset: limit * 3 + 5, running: false });
    const { result } = renderHook(() => useNodeExecutionLog(attempt));
    await advance(0);
    await advance(2000);
    expect(result.current.content).toBe('oldmiddle');
    await advance(2000);
    expect(result.current.content).toBe('middlenew');
    expect(result.current.truncated).toBe(true);
    await advance(2000);
    expect(result.current.content).toBe('fresh');
    expect(result.current.running).toBe(true);
    fetchLog.mockResolvedValueOnce({ content: '', offset: limit * 3 + 5, running: false, complete: true });
    await advance(2000);
    expect(result.current.running).toBe(false);
  });

  it('holds history before eviction and resumes at the last displayed position', async () => {
    const limit = 3 * 1024 * 1024;
    fetchLog.mockResolvedValueOnce({ content: 'history', offset: limit, running: true })
      .mockResolvedValueOnce({ content: 'pending', from: limit, offset: limit + 7, running: true })
      .mockResolvedValueOnce({ content: 'latest', from: limit * 2, offset: limit * 2 + 6, running: false });
    const { result, rerender } = renderHook(({ hold }) => useNodeExecutionLog({ ...attempt, holdOnTrim: hold }), {
      initialProps: { hold: false },
    });
    await advance(0);
    rerender({ hold: true });
    await advance(2000);
    expect(result.current.content).toBe('history');
    expect(result.current.paused).toBe(true);
    await advance(6000);
    expect(fetchLog).toHaveBeenCalledTimes(2);
    rerender({ hold: false });
    await advance(0);
    expect(fetchLog.mock.calls[2]?.[2]).toBe(limit);
    expect(result.current.content).toBe('latest');
    expect(result.current.paused).toBe(false);
  });

  it('cancels the in-flight request on tab unmount and never schedules a late poll', async () => {
    let resolve!: (response: NodeExecutionLogResponse) => void;
    fetchLog.mockImplementationOnce(() => new Promise((done) => { resolve = done; }));
    const { unmount } = renderHook(() => useNodeExecutionLog(attempt));
    await advance(0);
    const signal = fetchLog.mock.calls[0]?.[4];
    unmount();
    expect(signal?.aborted).toBe(true);
    await act(async () => { resolve({ content: 'late result', offset: 11, running: true }); });
    await advance(6000);
    expect(fetchLog).toHaveBeenCalledTimes(1);
  });

  it('pauses when the panel is hidden and resumes from the last offset', async () => {
    fetchLog.mockResolvedValueOnce({ content: 'first', offset: 5, running: true })
      .mockResolvedValueOnce({ content: 'second', offset: 11, running: false });
    const { result, rerender } = renderHook(({ enabled }) => useNodeExecutionLog({ ...attempt, enabled }), {
      initialProps: { enabled: false },
    });
    await advance(6000);
    expect(fetchLog).not.toHaveBeenCalled();
    rerender({ enabled: true });
    await advance(0);
    expect(result.current.content).toBe('first');
    rerender({ enabled: false });
    await advance(6000);
    expect(fetchLog).toHaveBeenCalledTimes(1);
    rerender({ enabled: true });
    await advance(0);
    expect(fetchLog).toHaveBeenLastCalledWith('run-1', 'attempt-1', 5, 'stdout', expect.any(AbortSignal), expect.any(Function));
    expect(result.current).toMatchObject({ content: 'firstsecond', running: true, truncated: false, paused: false });
    fetchLog.mockResolvedValueOnce({ content: '', offset: 11, running: false });
    await advance(6000);
    expect(fetchLog).toHaveBeenCalledTimes(3);
  });

  it('pauses automatic log reads while the browser tab is hidden', async () => {
    const hidden = vi.spyOn(document, 'hidden', 'get').mockReturnValue(true);
    try {
      fetchLog.mockResolvedValue({ content: '', offset: 0, running: true });
      renderHook(() => useNodeExecutionLog(attempt));
      await advance(6000);
      expect(fetchLog).not.toHaveBeenCalled();
      hidden.mockReturnValue(false);
      await advance(2000);
      expect(fetchLog).toHaveBeenCalledTimes(1);
    } finally {
      hidden.mockRestore();
    }
  });

  it('polls every five seconds when idle and returns to two seconds when new log data arrives', async () => {
    fetchLog.mockResolvedValueOnce({ content: 'first', offset: 5, running: true })
      .mockResolvedValueOnce({ content: '', offset: 5, running: true })
      .mockResolvedValueOnce({ content: 'second', offset: 11, running: true })
      .mockResolvedValueOnce({ content: '', offset: 11, running: false });
    const { result } = renderHook(() => useNodeExecutionLog(attempt));
    await advance(0);
    await advance(2000);
    expect(fetchLog).toHaveBeenCalledTimes(2);
    await advance(4999);
    expect(fetchLog).toHaveBeenCalledTimes(2);
    await advance(1);
    expect(fetchLog).toHaveBeenLastCalledWith('run-1', 'attempt-1', 5, 'stdout', expect.any(AbortSignal), expect.any(Function));
    expect(result.current.content).toBe('firstsecond');
    await advance(1999);
    expect(fetchLog).toHaveBeenCalledTimes(3);
    await advance(1);
    expect(fetchLog).toHaveBeenCalledTimes(4);
    fetchLog.mockResolvedValueOnce({ content: '', offset: 11, running: false });
    await advance(2000);
    expect(fetchLog).toHaveBeenCalledTimes(5);
    await advance(5000);
    expect(fetchLog).toHaveBeenCalledTimes(5);
  });
});
