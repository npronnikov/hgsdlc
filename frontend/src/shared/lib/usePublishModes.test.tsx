import { act, renderHook, waitFor } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { usePublishModes } from './usePublishModes';

function stubPublishModesFetch() {
  const urls: string[] = [];
  vi.stubGlobal(
    'fetch',
    vi.fn(async (input: RequestInfo | URL) => {
      urls.push(String(input));
      return new Response(
        JSON.stringify({
          status: 'ok',
          data: { options: [{ code: 'pr', label: 'PR', enabled: true }] },
        }),
        { status: 200, headers: { 'content-type': 'application/json' } },
      );
    }),
  );
  return urls;
}

describe('usePublishModes', () => {
  it('appends project_id to /settings/publish-modes when provided', async () => {
    const urls = stubPublishModesFetch();
    const { result } = renderHook(() => usePublishModes('run_launch', 'p-1'));
    await waitFor(() => expect(result.current.map((o) => o.value)).toEqual(['pr']));
    expect(urls.some((url) => url.includes('/settings/publish-modes?context=run_launch&project_id=p-1'))).toBe(true);
    vi.unstubAllGlobals();
  });

  it('fetches without project_id when project is not selected', async () => {
    const urls = stubPublishModesFetch();
    const { result } = renderHook(() => usePublishModes('run_launch'));
    await waitFor(() => expect(result.current.map((o) => o.value)).toEqual(['pr']));
    expect(urls.some((url) => url.includes('project_id'))).toBe(false);
    vi.unstubAllGlobals();
  });

  it('refetches when projectId changes', async () => {
    const urls = stubPublishModesFetch();
    const { result, rerender } = renderHook(({ projectId }: { projectId?: string } = {}) =>
      usePublishModes('run_launch', projectId),
    );
    await waitFor(() => expect(result.current).toHaveLength(1));
    act(() => rerender({ projectId: 'p-2' }));
    await waitFor(() =>
      expect(urls.some((url) => url.includes('/settings/publish-modes?context=run_launch&project_id=p-2'))).toBe(true),
    );
    vi.unstubAllGlobals();
  });
});
