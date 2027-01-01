import { act, renderHook } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { getBenchmarkRegistry } from '../api/benchmarkApi';
import type { BenchmarkRegistry } from '../model/benchmarkTypes';
import { useBenchmarkRegistry } from './useBenchmarkRegistry';

vi.mock('@domains/assistant', () => ({ setBenchmarkLiveState: vi.fn(), useAssistantDraftSave: () => vi.fn() }));
vi.mock('../api/benchmarkApi', () => ({ getBenchmarkRegistry: vi.fn() }));

function registry(active: boolean): BenchmarkRegistry {
  return {
    projects: Array.from({ length: 50 }, (_, index) => ({ id: `project-${index}`, name: `Project ${index}` })),
    benchmarks: [{
      id: 'benchmark', projectId: 'project-0', updatedAt: '2026-12-01', referenceFlow: 'reference@1',
      challengerFlow: 'challenger@1', gateMode: 'MANUAL', basketCaseCount: 2, runCount: 1,
      completedRunCount: active ? 0 : 1, runCaseCount: 2, assistanceRequiredRunCount: 0,
      latestHealthCheck: null, lastRunStatus: active ? 'RUNNING' : 'COMPLETED', hasRunningRun: active,
    }],
  };
}

describe('useBenchmarkRegistry', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    vi.mocked(getBenchmarkRegistry).mockReset();
  });
  afterEach(() => vi.useRealTimers());

  it('loads one compact registry per cycle regardless of project count and stops at completion', async () => {
    vi.mocked(getBenchmarkRegistry).mockResolvedValueOnce(registry(true)).mockResolvedValueOnce(registry(false));
    const { result } = renderHook(() => useBenchmarkRegistry());
    await act(async () => { await vi.advanceTimersByTimeAsync(0); });
    expect(result.current.projects).toHaveLength(50);
    expect(getBenchmarkRegistry).toHaveBeenCalledTimes(1);
    expect(getBenchmarkRegistry).toHaveBeenCalledWith(expect.any(AbortSignal));
    act(() => result.current.setProjectId('project-0'));
    expect(getBenchmarkRegistry).toHaveBeenCalledTimes(1);
    await act(async () => { await vi.advanceTimersByTimeAsync(5000); });
    expect(getBenchmarkRegistry).toHaveBeenCalledTimes(2);
    expect(result.current.benchmarks[0]?.lastRunStatus).toBe('COMPLETED');
    await act(async () => { await vi.advanceTimersByTimeAsync(15000); });
    expect(getBenchmarkRegistry).toHaveBeenCalledTimes(2);
  });
});
