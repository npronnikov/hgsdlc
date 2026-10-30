import { act, renderHook, waitFor } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { getCallbackInfo, listExternalAdapters } from '../api/externalGatesApi';
import { useExternalGates } from './useExternalGates';

vi.mock('../api/externalGatesApi', async () => ({
  ...await vi.importActual<typeof import('../api/externalGatesApi')>('../api/externalGatesApi'),
  getCallbackInfo: vi.fn(), listExternalAdapters: vi.fn(),
}));

function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>(yes => { resolve = yes; });
  return { promise, resolve };
}

beforeEach(() => { vi.resetAllMocks(); });

describe('useExternalGates', () => {
  it('clears old project data and ignores a late response after project switch', async () => {
    const oldList = deferred<never[]>();
    const oldInfo = deferred<{ public_base_url: string }>();
    vi.mocked(listExternalAdapters).mockReturnValueOnce(oldList.promise)
      .mockResolvedValueOnce([]);
    vi.mocked(getCallbackInfo).mockReturnValueOnce(oldInfo.promise)
      .mockResolvedValueOnce({ public_base_url: 'https://new.example' });
    const { result, rerender } = renderHook(({ projectId }) => useExternalGates(projectId), {
      initialProps: { projectId: 'project-a' },
    });
    rerender({ projectId: 'project-b' });
    await waitFor(() => expect(result.current.publicBaseUrl).toBe('https://new.example'));
    await act(async () => { oldList.resolve([]); oldInfo.resolve({ public_base_url: 'https://old.example' });
      await Promise.all([oldList.promise, oldInfo.promise]); });
    expect(result.current.publicBaseUrl).toBe('https://new.example');
    expect(result.current.adapters).toEqual([]);
  });
});
