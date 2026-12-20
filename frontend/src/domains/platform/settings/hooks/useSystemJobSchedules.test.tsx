import { act, renderHook } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { getSystemJobSchedules } from '../api';
import type { SystemJobSchedules } from '../model/systemJobs';
import { useSystemJobSchedules } from './useSystemJobSchedules';

vi.mock('../api', () => ({ getSystemJobSchedules: vi.fn() }));

const getSchedules = vi.mocked(getSystemJobSchedules);
const worker = { worker_id: 'worker-a', incarnation_id: 'i1', online: true };
const snapshot: SystemJobSchedules = { local: [], worker: { workerId: 'worker-a', incarnationId: 'i1', value: [] } };
const tick = () => act(async () => { await vi.advanceTimersByTimeAsync(0); });

describe('useSystemJobSchedules', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    getSchedules.mockReset().mockResolvedValue(snapshot);
  });
  afterEach(() => vi.useRealTimers());

  it('reads one general snapshot and stops polling when disabled', async () => {
    const { result, rerender } = renderHook(({ enabled }) => useSystemJobSchedules(undefined, enabled), { initialProps: { enabled: true } });
    await tick();
    expect(getSchedules).toHaveBeenLastCalledWith(undefined, expect.any(AbortSignal));
    expect(result.current.schedules?.worker).toBeNull();
    rerender({ enabled: false });
    await act(async () => { await vi.advanceTimersByTimeAsync(30000); });
    expect(getSchedules).toHaveBeenCalledTimes(1);
  });

  it('rejects stale worker incarnations and never probes offline workers', async () => {
    const { result, rerender } = renderHook(({ selected }) => useSystemJobSchedules(selected), { initialProps: { selected: worker } });
    await tick();
    expect(result.current.schedules?.worker?.workerId).toBe('worker-a');
    rerender({ selected: { ...worker, incarnation_id: 'i2' } });
    expect(result.current.schedules).toBeUndefined();
    await tick();
    expect(result.current.schedules?.worker).toBeNull();
    rerender({ selected: { ...worker, online: false } });
    expect(result.current.schedules).toBeUndefined();
    await tick();
    expect(getSchedules).toHaveBeenLastCalledWith(undefined, expect.any(AbortSignal));
    expect(result.current.schedules?.worker).toBeNull();
  });

  it('aborts a superseded request and ignores its late response', async () => {
    let finish!: (value: SystemJobSchedules) => void;
    getSchedules.mockImplementationOnce(() => new Promise((resolve) => { finish = resolve; }));
    const { result, rerender } = renderHook(({ selected }) => useSystemJobSchedules(selected), { initialProps: { selected: worker } });
    await tick();
    const signal = getSchedules.mock.calls[0]?.[1];
    rerender({ selected: { ...worker, worker_id: 'worker-b', incarnation_id: 'i2' } });
    expect(signal?.aborted).toBe(true);
    await tick();
    await act(async () => finish(snapshot));
    expect(result.current.schedules?.worker).toBeNull();
  });
});
