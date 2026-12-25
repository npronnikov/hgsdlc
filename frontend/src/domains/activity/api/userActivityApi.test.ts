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
    requestMock.mockResolvedValue({ items: [], total: 0, page: 0, size: 50 });

    await listUserActivity({ q: 'alice', types: ['LOGIN'] });

    // размер по умолчанию в запрос не пишется; без номера страницы запрос листает прежним способом, по курсору
    expect(requestMock).toHaveBeenCalledWith('/user-activity?types=LOGIN&q=alice', { signal: undefined });
  });

  it('names even the first page by number: only with the page number the server answers the size of the selection', async () => {
    requestMock.mockResolvedValue({ items: [], total: 0, page: 0, size: 50 });

    await listUserActivity({}, { page: 0 });

    expect(requestMock).toHaveBeenCalledWith('/user-activity?page=0', { signal: undefined });
  });

  it('passes the page number from zero, the page size and the abort signal — like the runs list', async () => {
    requestMock.mockResolvedValue({ items: [], total: 0, page: 2, size: 20 });
    const controller = new AbortController();

    await listUserActivity({}, { page: 2, size: 20, signal: controller.signal });

    expect(requestMock).toHaveBeenCalledWith('/user-activity?page=2&size=20', { signal: controller.signal });
  });

  it('reads the summary without filters', async () => {
    requestMock.mockResolvedValue({
      total_24h: 3, failed_logins_24h: 1, failed_writes: 2, pending_writes: 5,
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

  it('reads the masked flag of the export from the response header', async () => {
    // администратору без роли аудитора сервер отдаёт столбцы контекста и данных с отметкой [masked] и говорит об этом заголовком
    responseMock.mockResolvedValue(csvResponse({ 'X-Export-Rows': '3', 'X-Export-Truncated': 'false', 'X-Export-Masked': 'true' }));

    const masked = await exportUserActivityCsv({});

    expect(masked.masked).toBe(true);
    expect(masked.truncated).toBe(false);

    // у аудитора заголовка нет: файл с контекстом и данными
    responseMock.mockResolvedValue(csvResponse({ 'X-Export-Rows': '512', 'X-Export-Truncated': 'false' }));

    const whole = await exportUserActivityCsv({});

    expect(whole.masked).toBeUndefined();
  });

  it('claims nothing about truncation from a server that sends no export headers', async () => {
    // прежний сервер не шлёт заголовков: выгрузка работает, но о полноте файла неизвестно ничего
    responseMock.mockResolvedValue(csvResponse());

    const exported = await exportUserActivityCsv({});

    expect(exported.rows).toBeUndefined();
    expect(exported.truncated).toBeUndefined();
    // и о том, есть ли в файле контекст, — тоже
    expect(exported.masked).toBeUndefined();
  });
});
