import { act, renderHook } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { validateFlowYaml, type FlowValidationResponse } from '../api/flowApi';
import { useFlowValidation } from './useFlowValidation';

vi.mock('../api/flowApi', () => ({ validateFlowYaml: vi.fn() }));
const valid: FlowValidationResponse = { valid: true, errors: [], normalized_assignments: {} };
const invalid: FlowValidationResponse = { valid: false, errors: ['Node work: missing instruction'], normalized_assignments: {} };
const deferred = () => {
  let resolve!: (value: FlowValidationResponse) => void;
  let reject!: (error: Error) => void;
  const promise = new Promise<FlowValidationResponse>((yes, no) => { resolve = yes; reject = no; });
  return { promise, resolve, reject };
};
const flush = () => act(async () => { await Promise.resolve(); });
const advance = (ms: number) => act(async () => { await vi.advanceTimersByTimeAsync(ms); });
const useValidation = ({ yaml }: { yaml: string }) => useFlowValidation({ owner: 'flow', version: '1', yaml });

describe('background flow validation', () => {
  beforeEach(() => { vi.useFakeTimers(); vi.mocked(validateFlowYaml).mockReset(); });
  afterEach(() => vi.useRealTimers());

  it('checks only the latest text after 600 ms and retains previous errors until it finishes', async () => {
    const next = deferred();
    vi.mocked(validateFlowYaml).mockResolvedValueOnce(invalid).mockReturnValueOnce(next.promise);
    const { result, rerender } = renderHook(useValidation, { initialProps: { yaml: 'initial' } });
    await flush();
    expect(result.current.errors).toEqual(invalid.errors);
    rerender({ yaml: 'typing' });
    await advance(599);
    expect(validateFlowYaml).toHaveBeenCalledTimes(1);
    expect(result.current.checking).toBe(false);
    expect(result.current.loading).toBe(true);
    expect(result.current.errors).toEqual(invalid.errors);
    rerender({ yaml: 'latest' });
    await advance(599);
    expect(validateFlowYaml).toHaveBeenCalledTimes(1);
    await advance(1);
    expect(validateFlowYaml).toHaveBeenLastCalledWith('latest');
    expect(result.current.checking).toBe(true);
    expect(result.current.errors).toEqual(invalid.errors);
    await act(async () => next.resolve(valid));
    expect(result.current.errors).toEqual([]);
    expect(result.current.valid).toBe(true);
  });

  it('validates Save immediately and cancels the scheduled background check', async () => {
    const save = deferred();
    vi.mocked(validateFlowYaml).mockResolvedValueOnce(valid).mockReturnValueOnce(save.promise);
    const { result, rerender } = renderHook(useValidation, { initialProps: { yaml: 'initial' } });
    await flush();
    const oldSave = result.current.ensureValid;
    rerender({ yaml: 'changed' });
    expect(result.current.valid).toBe(false);
    expect(await oldSave('initial')).toBe(false);
    let completion!: Promise<boolean>;
    act(() => { completion = result.current.ensureValid('changed'); });
    expect(validateFlowYaml).toHaveBeenLastCalledWith('changed');
    expect(validateFlowYaml).toHaveBeenCalledTimes(2);
    await advance(600);
    expect(validateFlowYaml).toHaveBeenCalledTimes(2);
    await act(async () => save.resolve(valid));
    expect(await completion).toBe(true);
    expect(result.current.valid).toBe(true);
  });

  it('does not let an older background result replace the current Save result', async () => {
    const background = deferred(); const save = deferred();
    vi.mocked(validateFlowYaml).mockResolvedValueOnce(valid).mockReturnValueOnce(background.promise).mockReturnValueOnce(save.promise);
    const { result, rerender } = renderHook(useValidation, { initialProps: { yaml: 'initial' } });
    await flush();
    rerender({ yaml: 'intermediate' });
    await advance(600);
    rerender({ yaml: 'latest' });
    let completion!: Promise<boolean>;
    act(() => { completion = result.current.ensureValid('latest'); });
    await act(async () => save.resolve(invalid));
    expect(await completion).toBe(false);
    await act(async () => background.resolve(valid));
    expect(result.current.errors).toEqual(invalid.errors);
    expect(result.current.valid).toBe(false);
  });

  it('authorizes only the supplied Save snapshot and rechecks the visible draft separately', async () => {
    const save = deferred(); const visible = deferred();
    vi.mocked(validateFlowYaml).mockResolvedValueOnce(valid).mockReturnValueOnce(save.promise).mockReturnValueOnce(visible.promise);
    const { result } = renderHook(useValidation, { initialProps: { yaml: 'visible' } });
    await flush();
    let completion!: Promise<boolean>;
    act(() => { completion = result.current.ensureValid('save snapshot'); });
    await act(async () => save.resolve(valid));
    expect(await completion).toBe(true);
    expect(validateFlowYaml).toHaveBeenLastCalledWith('visible');
    expect(result.current.valid).toBe(false);
    await act(async () => visible.resolve(invalid));
    expect(result.current.errors).toEqual(invalid.errors);
  });

  it('retains previous errors after a network failure and retries immediately', async () => {
    vi.mocked(validateFlowYaml).mockResolvedValueOnce(invalid).mockRejectedValueOnce(new Error('Offline')).mockResolvedValueOnce(valid);
    const { result, rerender } = renderHook(useValidation, { initialProps: { yaml: 'initial' } });
    await flush();
    rerender({ yaml: 'changed' });
    await advance(600);
    expect(result.current.error).toBe('Offline');
    expect(result.current.errors).toEqual(invalid.errors);
    expect(result.current.loading).toBe(false);
    act(() => result.current.retry());
    await flush();
    expect(validateFlowYaml).toHaveBeenCalledTimes(3);
    expect(result.current.valid).toBe(true);
  });

  it('cancels the debounce on unmount', async () => {
    vi.mocked(validateFlowYaml).mockResolvedValue(valid);
    const { rerender, unmount } = renderHook(useValidation, { initialProps: { yaml: 'initial' } });
    await flush();
    rerender({ yaml: 'changed' });
    unmount();
    await advance(600);
    expect(validateFlowYaml).toHaveBeenCalledTimes(1);
  });
});
