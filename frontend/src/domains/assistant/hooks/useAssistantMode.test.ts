import { describe, it, expect, vi, beforeEach } from 'vitest';
import { act, renderHook } from '@testing-library/react';

vi.mock('../api', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../api')>()),
  fetchCurrentGateId: vi.fn(),
  fetchRunFlowName: vi.fn(),
}));

vi.mock('react-router-dom', () => ({
  useLocation: () => ({ pathname: '/run-console', search: '?runId=r-1' }),
}));

let pollFetcher: ((signal: AbortSignal) => Promise<void>) | null = null;
vi.mock('@shared/lib/useRunPolling', () => ({
  useRunPolling: (fetcher: (signal: AbortSignal) => Promise<void>) => {
    pollFetcher = fetcher;
  },
}));

import { fetchCurrentGateId, fetchRunFlowName } from '../api';
import { detectGateContext, isBenchmarkFlowName, useAssistantMode } from './useAssistantMode';

describe('detectGateContext (pure)', () => {
  it('dedicated gate page with gateId -> forced gate mode, no run fetches', () => {
    expect(detectGateContext('/human-gate', '?runId=r&gateId=g')).toEqual({
      kind: 'gate-page',
      gateId: 'g',
      runId: 'r',
    });
  });

  it('dedicated gate page without gateId -> chat', () => {
    expect(detectGateContext('/gate-approval', '?runId=r')).toEqual({
      kind: 'gate-page',
      gateId: null,
      runId: 'r',
    });
  });

  it('run-console with runId -> gate tab (selector + gate rows, no forced gate mode)', () => {
    expect(detectGateContext('/run-console', '?runId=r')).toEqual({
      kind: 'gate-tab',
      gateId: null,
      runId: 'r',
    });
  });

  it('flow-debug with runId -> gate tab', () => {
    expect(detectGateContext('/flow-debug', '?runId=r')).toEqual({
      kind: 'gate-tab',
      gateId: null,
      runId: 'r',
    });
  });

  it('gate tab without runId -> plain chat', () => {
    expect(detectGateContext('/run-console', '')).toEqual({
      kind: 'chat',
      gateId: null,
      runId: null,
    });
  });

  it('unrelated route -> chat', () => {
    expect(detectGateContext('/overview', '')).toEqual({
      kind: 'chat',
      gateId: null,
      runId: null,
    });
  });
});

describe('isBenchmarkFlowName (pure)', () => {
  it('only benchmark:* canonical names suppress gate-row auto-select', () => {
    expect(isBenchmarkFlowName('benchmark:case-1@1.0')).toBe(true);
    expect(isBenchmarkFlowName('idea-to-dev@1.0')).toBe(false);
    expect(isBenchmarkFlowName(null)).toBe(false);
    expect(isBenchmarkFlowName('')).toBe(false);
  });
});

async function tick(): Promise<void> {
  await act(async () => {
    await pollFetcher?.(new AbortController().signal);
  });
}

describe('useAssistantMode gate-tab polling', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    pollFetcher = null;
  });

  it('a failed poll tick keeps the last gate; only a confirmed close clears it', async () => {
    vi.mocked(fetchCurrentGateId).mockResolvedValueOnce('g-1');
    vi.mocked(fetchRunFlowName).mockResolvedValue('idea-to-dev@1.0');
    const { result } = renderHook(() => useAssistantMode());
    await tick();
    expect(result.current.currentGateId).toBe('g-1');
    expect(result.current.resolving).toBe(false);

    vi.mocked(fetchCurrentGateId).mockRejectedValueOnce(new Error('500'));
    await tick();
    expect(result.current.currentGateId).toBe('g-1');

    vi.mocked(fetchCurrentGateId).mockResolvedValueOnce(null);
    await tick();
    expect(result.current.currentGateId).toBeNull();
  });

  it('benchmark detection retries on the next tick after a failure and then stops refetching', async () => {
    vi.mocked(fetchCurrentGateId).mockResolvedValue('g-1');
    vi.mocked(fetchRunFlowName).mockRejectedValueOnce(new Error('timeout'));
    const { result } = renderHook(() => useAssistantMode());
    await tick();
    expect(result.current.benchmarkRun).toBe(false);

    vi.mocked(fetchRunFlowName).mockResolvedValueOnce('benchmark:case-1@1.0');
    await tick();
    expect(result.current.benchmarkRun).toBe(true);
    expect(fetchRunFlowName).toHaveBeenCalledTimes(2);

    await tick();
    expect(fetchRunFlowName).toHaveBeenCalledTimes(2);
  });
});
