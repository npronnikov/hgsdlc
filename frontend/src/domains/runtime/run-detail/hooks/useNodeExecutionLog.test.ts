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
    expect(fetchLog).toHaveBeenLastCalledWith('run-1', 'attempt-1', 5, 'stdout', expect.any(AbortSignal));
    expect(result.current).toEqual({ content: 'firstsecond', running: false });
    await advance(6000);
    expect(fetchLog).toHaveBeenCalledTimes(2);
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
    expect(fetchLog).toHaveBeenLastCalledWith('run-1', 'attempt-1', 5, 'stdout', expect.any(AbortSignal));
    expect(result.current.content).toBe('firstsecond');
    await advance(1999);
    expect(fetchLog).toHaveBeenCalledTimes(3);
    await advance(1);
    expect(fetchLog).toHaveBeenCalledTimes(4);
    await advance(5000);
    expect(fetchLog).toHaveBeenCalledTimes(4);
  });
});
