import { describe, expect, it, vi, beforeEach } from 'vitest';
import { apiRequest, apiRequestBlob } from '@shared/index';
import { exportUserActivityCsv, fetchUserActivitySummary, listUserActivity } from './userActivityApi';

vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  return { ...actual, apiRequest: vi.fn(), apiRequestBlob: vi.fn() };
});

const requestMock = vi.mocked(apiRequest);
const blobMock = vi.mocked(apiRequestBlob);

describe('userActivityApi', () => {
  beforeEach(() => {
    requestMock.mockReset();
    blobMock.mockReset();
  });

  it('requests the first page with filters and the default page size', async () => {
    requestMock.mockResolvedValue({ items: [], next_cursor: null });

    await listUserActivity({ q: 'alice', types: ['LOGIN'] });

    expect(requestMock).toHaveBeenCalledWith('/user-activity?types=LOGIN&q=alice&limit=50', { signal: undefined });
  });

  it('passes the cursor and the abort signal of the next page', async () => {
    requestMock.mockResolvedValue({ items: [], next_cursor: null });
    const controller = new AbortController();

    await listUserActivity({}, { cursor: 'abc', limit: 20, signal: controller.signal });

    expect(requestMock).toHaveBeenCalledWith('/user-activity?cursor=abc&limit=20', { signal: controller.signal });
  });

  it('reads the summary without filters', async () => {
    requestMock.mockResolvedValue({
      total_24h: 3, failed_logins_24h: 1, scheduled_24h: 0, failed_writes: 2, pending_writes: 5,
    });

    const summary = await fetchUserActivitySummary();

    expect(requestMock).toHaveBeenCalledWith('/user-activity/summary', { signal: undefined });
    expect(summary.failed_logins_24h).toBe(1);
    // дописанные повтором и ждущие хранилища — разные счётчики, страница показывает их по-разному
    expect(summary.failed_writes).toBe(2);
    expect(summary.pending_writes).toBe(5);
  });

  it('exports the same filters as the list and nothing more', async () => {
    blobMock.mockResolvedValue(new Blob(['csv']));

    await exportUserActivityCsv({ types: ['EXPORT'], from: '2026-11-01T00:00:00Z' });

    expect(blobMock).toHaveBeenCalledWith('/user-activity/export?types=EXPORT&from=2026-11-01T00%3A00%3A00Z');
  });
});
