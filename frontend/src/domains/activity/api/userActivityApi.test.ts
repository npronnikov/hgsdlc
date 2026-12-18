import { describe, expect, it, vi, beforeEach } from 'vitest';
import { apiRequest, apiRequestBlobResponse } from '@shared/index';
import { exportUserActivityCsv, fetchUserActivitySummary, listUserActivity, updateUserActivityCategory } from './userActivityApi';

vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  return { ...actual, apiRequest: vi.fn(), apiRequestBlobResponse: vi.fn() };
});

const requestMock = vi.mocked(apiRequest);
const responseMock = vi.mocked(apiRequestBlobResponse);

/** Ответ выгрузки: файл и заголовки, которыми сервер говорит о нём. */
function csvResponse(headers: Record<string, string> = {}): Response {
  return new Response('csv', { status: 200, headers });
}

describe('userActivityApi', () => {
  beforeEach(() => {
    requestMock.mockReset();
    responseMock.mockReset();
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

  it('switches a journal type through the same endpoint the settings section uses', async () => {
    requestMock.mockResolvedValue({ key: 'user_view', enabled: true, retention_days: 365 });

    await updateUserActivityCategory('user_view', { enabled: true });

    expect(requestMock).toHaveBeenCalledWith('/settings/user-activity/user_view', { method: 'PATCH', body: { enabled: true } });
  });

  it('exports the same filters as the list and nothing more', async () => {
    responseMock.mockResolvedValue(csvResponse());

    await exportUserActivityCsv({ types: ['EXPORT'], from: '2026-11-01T00:00:00Z' });

    expect(responseMock).toHaveBeenCalledWith('/user-activity/export?types=EXPORT&from=2026-11-01T00%3A00%3A00Z');
  });

  it('reads the row count and the truncation flag of the export from the response headers', async () => {
    // сервер режет выгрузку до 10 000 строк и говорит об этом заголовками
    responseMock.mockResolvedValue(csvResponse({ 'X-Export-Rows': '10000', 'X-Export-Truncated': 'true' }));

    const cut = await exportUserActivityCsv({});

    expect(cut.rows).toBe(10000);
    expect(cut.truncated).toBe(true);

    responseMock.mockResolvedValue(csvResponse({ 'X-Export-Rows': '512', 'X-Export-Truncated': 'false' }));

    const whole = await exportUserActivityCsv({});

    expect(whole.rows).toBe(512);
    expect(whole.truncated).toBe(false);
  });

  it('claims nothing about truncation from a server that sends no export headers', async () => {
    // прежний сервер не шлёт заголовков: выгрузка работает, но о полноте файла неизвестно ничего
    responseMock.mockResolvedValue(csvResponse());

    const exported = await exportUserActivityCsv({});

    expect(exported.rows).toBeUndefined();
    expect(exported.truncated).toBeUndefined();
  });
});
