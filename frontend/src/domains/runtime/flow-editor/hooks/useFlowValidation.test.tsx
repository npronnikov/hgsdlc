import { act, renderHook, waitFor } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { validateFlowYaml, type FlowValidationResponse } from '../api/flowApi';
import { useFlowValidation } from './useFlowValidation';

vi.mock('../api/flowApi', () => ({ validateFlowYaml: vi.fn() }));
const response = (role: string) => ({ valid: true, errors: [], normalized_assignments: { review: { assignee: role } } });
const deferred = () => {
  let resolve!: (value: FlowValidationResponse) => void;
  let reject!: (error: unknown) => void;
  const promise = new Promise<FlowValidationResponse>((res, rej) => { resolve = res; reject = rej; });
  return { promise, resolve, reject };
};

describe('flow validation ownership', () => {
  it('does not apply normalization or old errors after draft/flow/version changes', async () => {
    const first = deferred(); const second = deferred(); const third = deferred();
    vi.mocked(validateFlowYaml).mockReset().mockReturnValueOnce(first.promise).mockReturnValueOnce(second.promise).mockReturnValueOnce(third.promise);
    const { result, rerender } = renderHook(({ owner, version, yaml }) => useFlowValidation({ owner, version, yaml }), { initialProps: { owner: 'flow-a', version: '1', yaml: 'draft-a' } });
    rerender({ owner: 'flow-a', version: '1', yaml: 'draft-b' });
    await act(async () => { first.resolve({ valid: false, errors: ['stale legacy error'], normalized_assignments: {} }); });
    expect(result.current.errors).toEqual([]);
    expect(result.current.valid).toBe(false);
    rerender({ owner: 'flow-b', version: '2', yaml: 'draft-b' });
    await act(async () => { second.resolve(response('OldRole')); });
    expect(result.current.normalizedAssignments).toEqual({});
    await act(async () => { third.resolve(response('NewRole')); });
    expect(result.current.normalizedAssignments.review?.assignee).toBe('NewRole');
    expect(result.current.valid).toBe(true);
  });

  it.each(['network unavailable', 'Forbidden'])('retains the draft and exposes retry after %s', async error => {
    vi.mocked(validateFlowYaml).mockReset().mockRejectedValueOnce(new Error(error)).mockResolvedValueOnce(response('ServerRole'));
    const { result } = renderHook(() => useFlowValidation({ owner: 'flow', version: '1', yaml: 'raw draft' }));
    await waitFor(() => expect(result.current.error).toBe(error));
    expect(result.current.valid).toBe(false);
    act(() => result.current.retry());
    await waitFor(() => expect(result.current.valid).toBe(true));
    expect(validateFlowYaml).toHaveBeenLastCalledWith('raw draft');
  });

  it('invalidates a pending request when an owner is revisited', async () => {
    const old = deferred(); const middle = deferred(); const latest = deferred();
    vi.mocked(validateFlowYaml).mockReset().mockReturnValueOnce(old.promise).mockReturnValueOnce(middle.promise).mockReturnValueOnce(latest.promise);
    const { result, rerender, unmount } = renderHook(({ owner }) => useFlowValidation({ owner, version: '1', yaml: 'raw' }), { initialProps: { owner: 'a' } });
    rerender({ owner: 'b' }); rerender({ owner: 'a' });
    await act(async () => { old.resolve(response('Old')); });
    expect(result.current.valid).toBe(false);
    unmount();
    await act(async () => { latest.resolve(response('Late')); middle.reject(new Error('late')); });
  });
});
