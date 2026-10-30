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
  it('ignores a reload closure captured for another project', async () => {
    vi.mocked(listExternalAdapters).mockImplementation(async projectId =>
      [{ id: `${projectId}-adapter`, project_id: projectId }] as never);
    vi.mocked(getCallbackInfo).mockImplementation(async projectId => ({
      public_base_url: `https://${projectId}.example`,
    }));
    const { result, rerender } = renderHook(({ projectId }) => useExternalGates(projectId), {
      initialProps: { projectId: 'project-a' },
    });
    await waitFor(() => expect(result.current.publicBaseUrl).toBe('https://project-a.example'));
    const oldReload = result.current.reload;
    rerender({ projectId: 'project-b' });
    await waitFor(() => expect(result.current.publicBaseUrl).toBe('https://project-b.example'));
    await act(async () => { await oldReload(); });
    expect(result.current.publicBaseUrl).toBe('https://project-b.example');
    expect(result.current.adapters).toEqual([{ id: 'project-b-adapter', project_id: 'project-b' }]);
    expect(listExternalAdapters).toHaveBeenCalledTimes(2);
  });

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
