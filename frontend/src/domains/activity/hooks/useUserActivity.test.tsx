import { act, renderHook, waitFor } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { apiRequest, apiRequestBlob } from '@shared/index';
import { useUserActivity } from './useUserActivity';
import type { ActivityPage, UserActivitySummary } from '../model';

vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  return {
    ...actual,
    apiRequest: vi.fn(),
    apiRequestBlob: vi.fn(),
    useAuth: () => ({ user: currentUser }),
  };
});

const requestMock = vi.mocked(apiRequest);
const blobMock = vi.mocked(apiRequestBlob);

let currentUser: { username: string; roles: string[]; permissions: Record<string, boolean> } | null = null;

const admin = { username: 'admin', roles: ['ADMIN'], permissions: { user_activity_view: true } };

function page(items: Array<{ seq: number; action: string }>, next: string | null): ActivityPage {
  return {
    next_cursor: next,
    items: items.map((item) => ({
      seq: item.seq,
      occurred_at: '2026-11-22T12:41:07Z',
      user_id: 'alice',
      username_snapshot: 'Alice',
      event_type: 'USER_MUTATION',
      category: 'user_mutation',
      action: item.action,
      result: 'SUCCESS',
    })),
  };
}

const summary: UserActivitySummary = {
  total_24h: 1284, failed_logins_24h: 7, scheduled_24h: 43, failed_writes: 0, pending_writes: 0,
  disabled_categories: ['user_view'], categories: [],
};

/** последний запрос страницы журнала — после дебаунса он отражает текущие фильтры */
function activityCall(): string | undefined {
  const urls = requestMock.mock.calls.map(([url]) => String(url))
    .filter((url) => url.startsWith('/user-activity?') || url === '/user-activity');
  return urls[urls.length - 1];
}

describe('useUserActivity', () => {
  beforeEach(() => {
    requestMock.mockReset();
    blobMock.mockReset();
    currentUser = admin;
    requestMock.mockImplementation(async (path: string) => {
      if (path === '/api/user-activity/summary' || path === '/user-activity/summary') return summary;
      return page([{ seq: 2, action: 'a' }, { seq: 1, action: 'b' }], 'cursor-2');
    });
  });

  it('loads the first page and the summary', async () => {
    const { result } = renderHook(() => useUserActivity());
    await waitFor(() => expect(result.current.events).toHaveLength(2));
    expect(result.current.summary?.total_24h).toBe(1284);
    expect(result.current.hasMore).toBe(true);
    expect(result.current.loading).toBe(false);
  });

  it('hands the write counters of the summary to the page as they came', async () => {
    requestMock.mockImplementation(async (path: string) => {
      if (path === '/api/user-activity/summary' || path === '/user-activity/summary') {
        return { ...summary, failed_writes: 12, pending_writes: 4 };
      }
      return page([{ seq: 1, action: 'a' }], null);
    });
    const { result } = renderHook(() => useUserActivity());

    await waitFor(() => expect(result.current.summary?.pending_writes).toBe(4));
    expect(result.current.summary?.failed_writes).toBe(12);
    expect(result.current.summary?.categories).toEqual([]);
  });

  it('appends the next page through the cursor without duplicates', async () => {
    requestMock.mockImplementation(async (path: string) => {
      if (path.endsWith('/summary')) return summary;
      return String(path).includes('cursor=')
        ? page([{ seq: 1, action: 'again' }, { seq: 0, action: 'c' }], null)
        : page([{ seq: 2, action: 'a' }, { seq: 1, action: 'b' }], 'cursor-2');
    });
    const { result } = renderHook(() => useUserActivity());
    await waitFor(() => expect(result.current.hasMore).toBe(true));

    act(() => result.current.loadMore());

    await waitFor(() => expect(result.current.hasMore).toBe(false));
    expect(result.current.events.map((event) => event.seq)).toEqual([2, 1, 0]);
    expect(requestMock.mock.calls.map(([url]) => String(url))).toContain('/user-activity?cursor=cursor-2&limit=50');
  });

  it('applies a preset to the request and clears it when toggled off', async () => {
    const { result } = renderHook(() => useUserActivity());
    await waitFor(() => expect(result.current.events).toHaveLength(2));

    act(() => result.current.applyPreset('failedLogins'));
    await waitFor(() => expect(activityCall()).toContain('types=LOGIN_FAILED'));
    expect(result.current.filters.preset).toBe('failedLogins');

    act(() => result.current.applyPreset(null));
    await waitFor(() => expect(activityCall()).toBe('/user-activity?limit=50'));
  });

  it('shows a load error instead of silently keeping stale rows', async () => {
    const { result } = renderHook(() => useUserActivity());
    await waitFor(() => expect(result.current.events).toHaveLength(2));
    requestMock.mockRejectedValue(new Error('boom'));

    act(() => result.current.reload());

    await waitFor(() => expect(result.current.error).toBeTruthy());
    expect(result.current.events).toEqual([]);
  });

  it('downloads the CSV for the current filters and refreshes the journal afterwards', async () => {
    const { result } = renderHook(() => useUserActivity());
    await waitFor(() => expect(result.current.events).toHaveLength(2));
    blobMock.mockResolvedValue(new Blob(['csv']));
    const createObjectURL = vi.fn(() => 'blob:journal');
    const revokeObjectURL = vi.fn();
    Object.defineProperty(window.URL, 'createObjectURL', { value: createObjectURL, configurable: true });
    Object.defineProperty(window.URL, 'revokeObjectURL', { value: revokeObjectURL, configurable: true });
    const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => undefined);
    const callsBefore = requestMock.mock.calls.length;

    await act(async () => {
      await expect(result.current.exportCsv()).resolves.toBe(true);
    });

    expect(blobMock).toHaveBeenCalledWith('/user-activity/export');
    expect(revokeObjectURL).toHaveBeenCalledWith('blob:journal');
    expect(click).toHaveBeenCalled();
    await waitFor(() => expect(requestMock.mock.calls.length).toBeGreaterThan(callsBefore));
    click.mockRestore();
  });

  it('reports a failed export without breaking the page', async () => {
    const { result } = renderHook(() => useUserActivity());
    await waitFor(() => expect(result.current.events).toHaveLength(2));
    blobMock.mockRejectedValue(new Error('403'));

    await act(async () => {
      await expect(result.current.exportCsv()).resolves.toBe(false);
    });

    expect(result.current.exporting).toBe(false);
  });
});
