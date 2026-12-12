import { act, cleanup, renderHook } from '@testing-library/react';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { getCodingAgentCheck, startCodingAgentCheck, type CodingAgentCheckStatus } from '../api';
import { useCodingAgentCheck } from './useCodingAgentCheck';

vi.mock('../api', () => ({
  getCodingAgentCheck: vi.fn(),
  startCodingAgentCheck: vi.fn(),
}));

beforeEach(() => {
  vi.resetAllMocks();
  vi.useFakeTimers();
});

afterEach(() => {
  cleanup();
  vi.useRealTimers();
});

it('reloads models once when the worker publishes the result', async () => {
  vi.mocked(startCodingAgentCheck).mockResolvedValue({
    check_id: 'check-1', state: 'RUNNING', model_count: 0,
  });
  vi.mocked(getCodingAgentCheck).mockResolvedValue({
    check_id: 'check-1', state: 'SUCCEEDED', model_count: 3,
  });
  const reload = vi.fn();
  const { result } = renderHook(() => useCodingAgentCheck('saved-config-a', reload));

  await act(async () => result.current.start());
  expect(result.current.busy).toBe(true);
  await act(async () => vi.advanceTimersByTimeAsync(1000));
  await act(async () => vi.advanceTimersByTimeAsync(2000));

  expect(result.current.busy).toBe(false);
  expect(result.current.status?.model_count).toBe(3);
  expect(getCodingAgentCheck).toHaveBeenCalledOnce();
  expect(reload).toHaveBeenCalledOnce();
});

it('aborts an in-flight status request after the saved configuration changes', async () => {
  vi.mocked(startCodingAgentCheck).mockResolvedValue({
    check_id: 'check-1', state: 'QUEUED', model_count: 0,
  });
  let publishStatus: (value: CodingAgentCheckStatus) => void = () => {};
  vi.mocked(getCodingAgentCheck).mockReturnValue(new Promise((resolve) => {
    publishStatus = resolve;
  }));
  const reload = vi.fn();
  const { result, rerender } = renderHook(({ configuration }) => useCodingAgentCheck(configuration, reload), {
    initialProps: { configuration: 'saved-config-a' },
  });

  await act(async () => result.current.start());
  await act(async () => vi.advanceTimersByTimeAsync(1000));
  const signal = vi.mocked(getCodingAgentCheck).mock.calls[0]?.[1];
  rerender({ configuration: 'saved-config-b' });
  await act(async () => publishStatus({ check_id: 'check-1', state: 'SUCCEEDED', model_count: 3 }));

  expect(signal?.aborted).toBe(true);
  expect(reload).not.toHaveBeenCalled();
  expect(result.current.status).toBe(null);
  expect(result.current.busy).toBe(false);
});

it('drops the previous result when a configuration is saved again', async () => {
  vi.mocked(startCodingAgentCheck).mockResolvedValue({
    check_id: 'check-1', state: 'SUCCEEDED', model_count: 3,
  });
  const reload = vi.fn();
  const { result, rerender } = renderHook(({ configuration }) => useCodingAgentCheck(configuration, reload), {
    initialProps: { configuration: 'saved-config-a' },
  });

  await act(async () => result.current.start());
  rerender({ configuration: 'saved-config-b' });
  rerender({ configuration: 'saved-config-a' });

  expect(result.current.status).toBe(null);
});
