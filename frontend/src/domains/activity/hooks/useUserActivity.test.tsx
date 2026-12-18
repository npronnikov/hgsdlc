import { act, fireEvent, renderHook, screen, waitFor } from '@testing-library/react';
import { HashRouter, Link, MemoryRouter, useLocation, useNavigate } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiRequestError, apiRequest, apiRequestBlobResponse, formatErrorMessage, i18n, message } from '@shared/index';
import { useUserActivity } from './useUserActivity';
import type { ActivityPage, UserActivitySummary } from '../model';

vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  return {
    ...actual,
    apiRequest: vi.fn(),
    apiRequestBlobResponse: vi.fn(),
    useAuth: () => ({ user: currentUser }),
  };
});

/** Адрес, по которому страница журнала открывается в тесте. */
let initialEntry = '/user-activity';

/** строка запроса текущего адреса страницы: журнал хранит в ней фильтры */
function LocationSearch(): JSX.Element {
  const location = useLocation();
  return <span data-testid="location-search">{location.search}</span>;
}

/** Страница журнала в роутере — как в приложении. */
function RouterWrapper({ children }: { children: React.ReactNode }): JSX.Element {
  return (
    <MemoryRouter initialEntries={[initialEntry]}>
      <LocationSearch />
      {children}
    </MemoryRouter>
  );
}

/** Кнопки истории на странице журнала — как «Назад» и «Вперёд» браузера. */
function HistoryControls(): JSX.Element {
  const navigate = useNavigate();
  return (
    <>
      <LocationSearch />
      <button data-testid="history-back" onClick={() => navigate(-1)}>back</button>
      <button data-testid="history-forward" onClick={() => navigate(1)}>forward</button>
    </>
  );
}

function HistoryWrapper({ children }: { children: React.ReactNode }): JSX.Element {
  return (
    <MemoryRouter initialEntries={[initialEntry]}>
      <HistoryControls />
      {children}
    </MemoryRouter>
  );
}

const POLL_HANDLE = 900001;

/**
 * Опрос сводки управляется тестом: ловится только интервал в 5 секунд (LAG_POLL_MS хука),
 * остальные интервалы — например, ожидания Testing Library — работают как есть.
 */
function capturePolls(): { polls: Array<() => void>; cleared: number[]; restore: () => void } {
  const polls: Array<() => void> = [];
  const cleared: number[] = [];
  const realSetInterval = window.setInterval.bind(window);
  const realClearInterval = window.clearInterval.bind(window);
  const intervalSpy = vi.spyOn(window, 'setInterval').mockImplementation(((handler: TimerHandler, delay?: number, ...rest: unknown[]) => {
    if (delay === 5000 && typeof handler === 'function') {
      polls.push(handler as () => void);
      return POLL_HANDLE;
    }
    return realSetInterval(handler, delay, ...rest);
  }) as typeof window.setInterval);
  const clearSpy = vi.spyOn(window, 'clearInterval').mockImplementation(((id?: number) => {
    if (id !== undefined) cleared.push(id);
    realClearInterval(id);
  }) as typeof window.clearInterval);
  return { polls, cleared, restore: () => { intervalSpy.mockRestore(); clearSpy.mockRestore(); } };
}

/** Пауза длиннее окна слияния записей истории: следующее изменение фильтра — отдельная запись. */
async function pauseBetweenEdits(): Promise<void> {
  await act(async () => { await new Promise((resolve) => setTimeout(resolve, 750)); });
}

/** Страница журнала и ссылка на другую выборку того же маршрута — как ссылка из карточки события. */
function LinkWrapper({ children }: { children: React.ReactNode }): JSX.Element {
  return (
    <MemoryRouter initialEntries={[initialEntry]}>
      <LocationSearch />
      <Link data-testid="follow-link" to="/user-activity?project_id=6b6fc84b">follow</Link>
      {children}
    </MemoryRouter>
  );
}

/** Настоящий адрес страницы: журнал открывается по нему же после «перезагрузки». */
function HashWrapper({ children }: { children: React.ReactNode }): JSX.Element {
  return <HashRouter>{children}</HashRouter>;
}

const requestMock = vi.mocked(apiRequest);
const responseMock = vi.mocked(apiRequestBlobResponse);

/** Ответ выгрузки: файл и заголовки, которыми сервер говорит о нём. */
function csvResponse(headers: Record<string, string> = {}): Response {
  return new Response('csv', { status: 200, headers });
}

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

afterEach(() => {
  window.location.hash = '';
});

/** строка запроса адреса страницы — сюда журнал записывает фильтры */
function locationSearch(): string {
  return screen.getByTestId('location-search').textContent ?? '';
}

/** запросы к журналу: «метод адрес» */
function journalCalls(): string[] {
  return requestMock.mock.calls
    .map(([url, options]) => `${String(options?.method ?? 'GET')} ${String(url)}`)
    .filter((call) => call.endsWith('/user-activity') || call.includes('/user-activity?'));
}

describe('useUserActivity', () => {
  beforeEach(() => {
    requestMock.mockReset();
    responseMock.mockReset();
    currentUser = admin;
    initialEntry = '/user-activity';
    requestMock.mockImplementation(async (path: string) => {
      if (path === '/api/user-activity/summary' || path === '/user-activity/summary') return summary;
      return page([{ seq: 2, action: 'a' }, { seq: 1, action: 'b' }], 'cursor-2');
    });
  });

  it('loads the first page and the summary', async () => {
    const { result } = renderHook(() => useUserActivity(), { wrapper: RouterWrapper });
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
    const { result } = renderHook(() => useUserActivity(), { wrapper: RouterWrapper });

    await waitFor(() => expect(result.current.summary?.pending_writes).toBe(4));
    expect(result.current.summary?.failed_writes).toBe(12);
    expect(result.current.summary?.categories).toEqual([]);
  });

  it('hands the degraded summary of an unreadable journal table through as a summary, not as a failure', async () => {
    // ответ 200, пока таблица журнала не читается: счётчики неизвестны, счётчики писателя — из памяти узла
    requestMock.mockImplementation(async (path: string) => {
      if (path === '/user-activity/summary') {
        return { counts_available: false, failed_writes: 0, lost_writes: 0, pending_writes: 3, categories: [] };
      }
      return page([{ seq: 1, action: 'a' }], null);
    });
    const { result } = renderHook(() => useUserActivity(), { wrapper: RouterWrapper });

    await waitFor(() => expect(result.current.summary?.pending_writes).toBe(3));
    expect(result.current.summary?.counts_available).toBe(false);
    expect(result.current.summary?.categories).toEqual([]);
    expect(result.current.summaryFailed).toBe(false);
  });

  it('refreshes the summary by itself while events wait for the store and reloads the list once when they are written', async () => {
    let pending = 3;
    requestMock.mockImplementation(async (path: string) => {
      if (path.endsWith('/summary')) return { ...summary, pending_writes: pending };
      return page([{ seq: 1, action: 'a' }], null);
    });
    // реальный интервал опроса — секунды; его ходы запускает тест
    const { polls, cleared, restore } = capturePolls();
    try {
      const { result } = renderHook(() => useUserActivity(), { wrapper: RouterWrapper });
      await waitFor(() => expect(result.current.summary?.pending_writes).toBe(3));
      // пока события ждут хранилища, баннер не застревает: сводка перечитывается сама
      expect(polls).toHaveLength(1);
      const listsBefore = journalCalls().length;

      // ход опроса: хранилище дописало ждущее — баннер уходит сам, список перечитывается один раз
      pending = 0;
      act(() => polls[0]!());
      await waitFor(() => expect(result.current.summary?.pending_writes).toBe(0));
      expect(cleared).toContain(POLL_HANDLE);
      await waitFor(() => expect(journalCalls()).toHaveLength(listsBefore + 1));
      expect(polls).toHaveLength(1);
    } finally {
      restore();
    }
  });

  it('does not poll the summary while nothing waits for the store', async () => {
    const { polls, restore } = capturePolls();
    try {
      requestMock.mockImplementation(async (path: string) => {
        if (path.endsWith('/summary')) return { ...summary, pending_writes: 0, lost_writes: 4 };
        return page([{ seq: 1, action: 'a' }], null);
      });
      const { result } = renderHook(() => useUserActivity(), { wrapper: RouterWrapper });
      await waitFor(() => expect(result.current.summary?.lost_writes).toBe(4));
      // потерянные события сами не исчезнут: их счётчик не повод для опроса
      expect(polls).toHaveLength(0);
    } finally {
      restore();
    }
  });

  it('returns the previous selection with Back and the new one with Forward: a filter change is a history entry', async () => {
    const { result } = renderHook(() => useUserActivity(), { wrapper: HistoryWrapper });
    await waitFor(() => expect(result.current.events).toHaveLength(2));

    act(() => result.current.setFilters({ q: 'alice' }));
    await waitFor(() => expect(locationSearch()).toBe('?q=alice'));
    await pauseBetweenEdits();
    act(() => result.current.applyPreset('failedLogins'));
    await waitFor(() => expect(locationSearch()).toBe('?types=LOGIN_FAILED&preset=failedLogins'));
    // «Показать ещё» разворачивает вторую страницу, не добавляя записи в историю
    requestMock.mockImplementation(async (path: string) => {
      if (path.endsWith('/summary')) return summary;
      return String(path).includes('cursor=')
        ? page([{ seq: 1, action: 'again' }, { seq: 0, action: 'c' }], null)
        : page([{ seq: 2, action: 'a' }, { seq: 1, action: 'b' }], 'cursor-2');
    });
    await waitFor(() => expect(result.current.hasMore).toBe(true));
    act(() => result.current.loadMore());
    await waitFor(() => expect(locationSearch()).toBe('?types=LOGIN_FAILED&preset=failedLogins&pages=2'));

    // «Назад»: прежняя выборка — и адрес, и запрос к серверу
    act(() => { fireEvent.click(screen.getByTestId('history-back')); });
    await waitFor(() => expect(result.current.filters).toEqual({ q: 'alice' }));
    expect(locationSearch()).toBe('?q=alice');
    await waitFor(() => expect(activityCall()).toBe('/user-activity?q=alice&limit=50'));

    act(() => { fireEvent.click(screen.getByTestId('history-back')); });
    await waitFor(() => expect(locationSearch()).toBe(''));
    await waitFor(() => expect(result.current.filters).toEqual({}));

    // «Вперёд» проходит те же выборки, включая развёрнутую вторую страницу
    act(() => { fireEvent.click(screen.getByTestId('history-forward')); });
    await waitFor(() => expect(result.current.filters).toEqual({ q: 'alice' }));
    act(() => { fireEvent.click(screen.getByTestId('history-forward')); });
    await waitFor(() => expect(result.current.filters).toEqual({ types: ['LOGIN_FAILED'], preset: 'failedLogins' }));
    expect(locationSearch()).toBe('?types=LOGIN_FAILED&preset=failedLogins&pages=2');
  });

  it('keeps one history entry for a word typed without a pause', async () => {
    const { result } = renderHook(() => useUserActivity(), { wrapper: HistoryWrapper });
    await waitFor(() => expect(result.current.events).toHaveLength(2));

    act(() => result.current.setFilters({ q: 'a' }));
    act(() => result.current.setFilters({ q: 'al' }));
    act(() => result.current.setFilters({ q: 'ali' }));
    await waitFor(() => expect(locationSearch()).toBe('?q=ali'));

    // слитный ввод — одна запись: «Назад» сразу возвращает выборку без поиска
    act(() => { fireEvent.click(screen.getByTestId('history-back')); });
    await waitFor(() => expect(locationSearch()).toBe(''));
    expect(result.current.filters).toEqual({});
  });

  it('appends the next page through the cursor without duplicates', async () => {
    requestMock.mockImplementation(async (path: string) => {
      if (path.endsWith('/summary')) return summary;
      return String(path).includes('cursor=')
        ? page([{ seq: 1, action: 'again' }, { seq: 0, action: 'c' }], null)
        : page([{ seq: 2, action: 'a' }, { seq: 1, action: 'b' }], 'cursor-2');
    });
    const { result } = renderHook(() => useUserActivity(), { wrapper: RouterWrapper });
    await waitFor(() => expect(result.current.hasMore).toBe(true));

    act(() => result.current.loadMore());

    await waitFor(() => expect(result.current.hasMore).toBe(false));
    expect(result.current.events.map((event) => event.seq)).toEqual([2, 1, 0]);
    expect(requestMock.mock.calls.map(([url]) => String(url))).toContain('/user-activity?cursor=cursor-2&limit=50');
  });

  it('applies a preset to the request and clears it when toggled off', async () => {
    const { result } = renderHook(() => useUserActivity(), { wrapper: RouterWrapper });
    await waitFor(() => expect(result.current.events).toHaveLength(2));

    act(() => result.current.applyPreset('failedLogins'));
    await waitFor(() => expect(activityCall()).toContain('types=LOGIN_FAILED'));
    expect(result.current.filters.preset).toBe('failedLogins');

    act(() => result.current.applyPreset(null));
    await waitFor(() => expect(activityCall()).toBe('/user-activity?limit=50'));
  });

  it('keeps the rows of the selection on the screen and shows the error when a refresh fails', async () => {
    await i18n.changeLanguage('en');
    const { result } = renderHook(() => useUserActivity(), { wrapper: RouterWrapper });
    await waitFor(() => expect(result.current.events).toHaveLength(2));
    // отказ журнала во время обновления: список отвечает 503 audit_journal_unavailable
    requestMock.mockImplementation(async (path: string) => {
      if (path.endsWith('/summary')) return summary;
      throw new ApiRequestError(
        'audit_journal_unavailable: The operation is rejected: the activity journal is unavailable and cannot record it. Try again later.',
        'audit_journal_unavailable', [], 503,
      );
    });

    act(() => result.current.reload());

    // отказ хранилища не превращает прочитанный журнал в пустой: строки остаются на месте
    await waitFor(() => expect(result.current.error).toBeTruthy());
    expect(result.current.events.map((event) => event.seq)).toEqual([2, 1]);
    expect(result.current.hasMore).toBe(true);
    // отказ журнала назван его кодом словами интерфейса, а не общим текстом и не английской строкой сервера
    expect(result.current.error).toBe('The activity journal is unavailable, so the operation was not performed. Try again later.');
  });

  it('does not pass the rows of the previous selection off as the new one when it fails to load', async () => {
    const { result } = renderHook(() => useUserActivity(), { wrapper: RouterWrapper });
    await waitFor(() => expect(result.current.events).toHaveLength(2));
    requestMock.mockImplementation(async (path: string) => {
      if (path.endsWith('/summary')) return summary;
      throw new Error('boom');
    });

    act(() => result.current.setFilters({ q: 'alice' }));

    // строки принадлежат другой выборке — под новым фильтром им не место; ошибка — общим текстом
    await waitFor(() => expect(result.current.error).toBeTruthy());
    expect(result.current.events).toEqual([]);
    expect(result.current.hasMore).toBe(false);
    expect(result.current.error).not.toBe('');
    expect(result.current.error).not.toContain('audit_journal_unavailable');
  });

  it('downloads the CSV for the current filters and refreshes the journal afterwards', async () => {
    const { result } = renderHook(() => useUserActivity(), { wrapper: RouterWrapper });
    await waitFor(() => expect(result.current.events).toHaveLength(2));
    responseMock.mockResolvedValue(csvResponse());
    const createObjectURL = vi.fn(() => 'blob:journal');
    const revokeObjectURL = vi.fn();
    Object.defineProperty(window.URL, 'createObjectURL', { value: createObjectURL, configurable: true });
    Object.defineProperty(window.URL, 'revokeObjectURL', { value: revokeObjectURL, configurable: true });
    const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => undefined);
    const callsBefore = requestMock.mock.calls.length;

    await act(async () => {
      await expect(result.current.exportCsv()).resolves.toBe(true);
    });

    expect(responseMock).toHaveBeenCalledWith('/user-activity/export');
    expect(revokeObjectURL).toHaveBeenCalledWith('blob:journal');
    expect(click).toHaveBeenCalled();
    await waitFor(() => expect(requestMock.mock.calls.length).toBeGreaterThan(callsBefore));
    click.mockRestore();
  });

  it('reports a failed export without breaking the page', async () => {
    const { result } = renderHook(() => useUserActivity(), { wrapper: RouterWrapper });
    await waitFor(() => expect(result.current.events).toHaveLength(2));
    responseMock.mockRejectedValue(new Error('403'));

    await act(async () => {
      await expect(result.current.exportCsv()).resolves.toBe(false);
    });

    expect(result.current.exporting).toBe(false);
  });

  it('warns that the file is cut at the server limit instead of reporting a full export', async () => {
    await i18n.changeLanguage('en');
    vi.spyOn(message, 'success').mockImplementation(() => undefined);
    const warning = vi.spyOn(message, 'warning').mockImplementation(() => undefined);
    vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => undefined);
    Object.defineProperty(window.URL, 'createObjectURL', { value: vi.fn(() => 'blob:journal'), configurable: true });
    Object.defineProperty(window.URL, 'revokeObjectURL', { value: vi.fn(), configurable: true });
    // сервер отдал первые 10 000 строк и сказал об этом заголовками
    responseMock.mockResolvedValue(csvResponse({ 'X-Export-Rows': '10000', 'X-Export-Truncated': 'true' }));
    const { result } = renderHook(() => useUserActivity(), { wrapper: RouterWrapper });
    await waitFor(() => expect(result.current.events).toHaveLength(2));

    await act(async () => { await expect(result.current.exportCsv()).resolves.toBe(true); });

    // файл скачан, но сообщение об успехе не утверждает, что журнал выгружен целиком
    expect(warning).toHaveBeenCalledWith(
      'The journal is exported in part: the file is cut at the limit of 10,000 rows. Narrow the filters to export the rest.',
    );
    expect(message.success).not.toHaveBeenCalled();
  });

  it('reports a full export only when the server says the file is whole', async () => {
    await i18n.changeLanguage('en');
    const success = vi.spyOn(message, 'success').mockImplementation(() => undefined);
    const warning = vi.spyOn(message, 'warning').mockImplementation(() => undefined);
    vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => undefined);
    Object.defineProperty(window.URL, 'createObjectURL', { value: vi.fn(() => 'blob:journal'), configurable: true });
    Object.defineProperty(window.URL, 'revokeObjectURL', { value: vi.fn(), configurable: true });
    responseMock.mockResolvedValue(csvResponse({ 'X-Export-Rows': '512', 'X-Export-Truncated': 'false' }));
    const { result } = renderHook(() => useUserActivity(), { wrapper: RouterWrapper });
    await waitFor(() => expect(result.current.events).toHaveLength(2));

    await act(async () => { await expect(result.current.exportCsv()).resolves.toBe(true); });

    expect(success).toHaveBeenCalledWith('Journal exported to CSV');
    expect(warning).not.toHaveBeenCalled();
  });

  it('reports a refused export with the server code and the localised phrase, not with the raw JSON of the response', async () => {
    await i18n.changeLanguage('en');
    const errorSpy = vi.spyOn(message, 'errorFrom').mockImplementation(() => undefined);
    // ошибка транспорта после разбора конверта ответа 503 (request.test.ts: throws the error envelope…)
    responseMock.mockRejectedValue(new ApiRequestError(
      'audit_journal_unavailable: The operation is rejected: the activity journal is unavailable and cannot record it. Try again later.',
      'audit_journal_unavailable', [], 503,
    ));
    const { result } = renderHook(() => useUserActivity(), { wrapper: RouterWrapper });
    await waitFor(() => expect(result.current.events).toHaveLength(2));

    await act(async () => { await expect(result.current.exportCsv()).resolves.toBe(false); });

    expect(errorSpy).toHaveBeenCalledTimes(1);
    const [error, fallback, options] = errorSpy.mock.calls[0] as [unknown, string, { maxReasonLength?: number } | undefined];
    expect(fallback).toBe('Failed to export the journal (server code: audit_journal_unavailable)');
    // текст тоста: локальная фраза с кодом один раз и фраза интерфейса для этого кода — без JSON-конверта и без английского текста сервера
    expect(formatErrorMessage(fallback, error, options)).toBe(
      'Failed to export the journal (server code: audit_journal_unavailable): '
      + 'The activity journal is unavailable, so the operation was not performed. Try again later.',
    );
    errorSpy.mockRestore();
  });

  it('reports a refused export with the server code and the server text for a code it has no phrase for', async () => {
    await i18n.changeLanguage('en');
    const errorSpy = vi.spyOn(message, 'errorFrom').mockImplementation(() => undefined);
    responseMock.mockRejectedValue(new ApiRequestError('forbidden: Access to the journal is denied', 'forbidden', [], 403));
    const { result } = renderHook(() => useUserActivity(), { wrapper: RouterWrapper });
    await waitFor(() => expect(result.current.events).toHaveLength(2));

    await act(async () => { await expect(result.current.exportCsv()).resolves.toBe(false); });

    const [error, fallback, options] = errorSpy.mock.calls[0] as [unknown, string, { maxReasonLength?: number } | undefined];
    expect(formatErrorMessage(fallback, error, options)).toBe(
      'Failed to export the journal (server code: forbidden): Access to the journal is denied',
    );
    errorSpy.mockRestore();
  });

  it('reads the selection from the page address and writes every filter back to it', async () => {
    initialEntry = [
      '/user-activity?types=LOGIN&q=alice&result=DENIED', 'user=alice', 'entity_type=run', 'entity_id=0b095e35', 'project_id=6b6fc84b',
    ].join('&');
    const { result } = renderHook(() => useUserActivity(), { wrapper: RouterWrapper });

    await waitFor(() => expect(result.current.events).toHaveLength(2));
    expect(activityCall()).toBe(
      '/user-activity?types=LOGIN&q=alice&result=DENIED&user=alice&project_id=6b6fc84b&entity_type=run&entity_id=0b095e35&limit=50',
    );
    // порядок параметров в адресе — как в запросе; адрес, написанный от руки, приводится к нему
    expect(locationSearch()).toBe('?types=LOGIN&q=alice&result=DENIED&user=alice&project_id=6b6fc84b&entity_type=run&entity_id=0b095e35');

    act(() => result.current.setFilters((prev) => ({ ...prev, result: 'SUCCESS', from: '2026-11-01T00:00:00Z' })));
    await waitFor(() => expect(activityCall()).toContain('result=SUCCESS'));
    expect(locationSearch()).toContain('result=SUCCESS');
    expect(locationSearch()).toContain('from=2026-11-01T00%3A00%3A00Z');
    // пресет — тоже часть адреса: по нему подсвечивается чип быстрых фильтров
    act(() => result.current.applyPreset('failedLogins'));
    await waitFor(() => expect(locationSearch()).toBe('?types=LOGIN_FAILED&preset=failedLogins'));

    act(() => result.current.resetFilters());
    await waitFor(() => expect(locationSearch()).toBe(''));
  });

  it('follows a link that changes the selection while the page is open', async () => {
    const { result } = renderHook(() => useUserActivity(), { wrapper: LinkWrapper });
    await waitFor(() => expect(result.current.events).toHaveLength(2));

    // ссылка из карточки события: адрес сменился при открытой странице — выборка меняется вслед за ним
    fireEvent.click(screen.getByTestId('follow-link'));

    await waitFor(() => expect(result.current.filters.project_id).toBe('6b6fc84b'));
    await waitFor(() => expect(activityCall()).toBe('/user-activity?project_id=6b6fc84b&limit=50'));
  });

  it('restores the selection from the page address after the page is reloaded', async () => {
    window.location.hash = '#/user-activity';
    const first = renderHook(() => useUserActivity(), { wrapper: HashWrapper });
    await waitFor(() => expect(first.result.current.events).toHaveLength(2));

    act(() => first.result.current.setFilters({ types: ['LOGIN'], q: 'alice' }));
    await waitFor(() => expect(window.location.hash).toBe('#/user-activity?types=LOGIN&q=alice'));
    first.unmount();

    // «перезагрузка»: журнал открывается по тому же адресу
    const second = renderHook(() => useUserActivity(), { wrapper: HashWrapper });
    await waitFor(() => expect(second.result.current.filters).toEqual({ types: ['LOGIN'], q: 'alice' }));
    await waitFor(() => expect(activityCall()).toBe('/user-activity?types=LOGIN&q=alice&limit=50'));
  });

  it('keeps the opened pages in the address and unfolds a link to the same pages', async () => {
    requestMock.mockImplementation(async (path: string) => {
      if (path.endsWith('/summary')) return summary;
      return String(path).includes('cursor=')
        ? page([{ seq: 1, action: 'again' }, { seq: 0, action: 'c' }], null)
        : page([{ seq: 2, action: 'a' }, { seq: 1, action: 'b' }], 'cursor-2');
    });
    const { result, unmount } = renderHook(() => useUserActivity(), { wrapper: RouterWrapper });
    await waitFor(() => expect(result.current.hasMore).toBe(true));

    act(() => result.current.loadMore());
    await waitFor(() => expect(result.current.events.map((event) => event.seq)).toEqual([2, 1, 0]));
    expect(locationSearch()).toBe('?pages=2');
    unmount();

    // ссылка с двумя страницами: открывшая её страница сама подтягивает вторую
    initialEntry = '/user-activity?pages=2';
    const linked = renderHook(() => useUserActivity(), { wrapper: RouterWrapper });
    await waitFor(() => expect(linked.result.current.events.map((event) => event.seq)).toEqual([2, 1, 0]));
    // новый фильтр показывает первую страницу — число открытых страниц сбрасывается
    act(() => linked.result.current.setFilters({ q: 'alice' }));
    await waitFor(() => expect(activityCall()).toBe('/user-activity?q=alice&limit=50'));
    expect(linked.result.current.events.map((event) => event.seq)).toEqual([2, 1]);
    await waitFor(() => expect(locationSearch()).toBe('?q=alice'));
  });

  it('leaves in the address only the pages the selection really has', async () => {
    requestMock.mockImplementation(async (path: string) => (path.endsWith('/summary')
      ? summary
      : page([{ seq: 1, action: 'only' }], null)));
    initialEntry = '/user-activity?pages=5';
    const { result } = renderHook(() => useUserActivity(), { wrapper: RouterWrapper });

    await waitFor(() => expect(result.current.loading).toBe(false));
    expect(result.current.events.map((event) => event.seq)).toEqual([1]);
    expect(journalCalls()).toHaveLength(1);
    await waitFor(() => expect(locationSearch()).toBe(''));
  });

  it('does not retry a page of a linked selection that failed to load', async () => {
    vi.spyOn(message, 'errorFrom').mockImplementation(() => undefined);
    requestMock.mockImplementation(async (path: string) => {
      if (path.endsWith('/summary')) return summary;
      return String(path).includes('cursor=') ? Promise.reject(new Error('boom')) : page([{ seq: 2, action: 'a' }], 'cursor-2');
    });
    initialEntry = '/user-activity?pages=3';
    const { result } = renderHook(() => useUserActivity(), { wrapper: RouterWrapper });
    const pageCalls = (): number => journalCalls().filter((call) => call.includes('cursor=')).length;

    await waitFor(() => expect(pageCalls()).toBe(1));
    await act(async () => { await new Promise((resolve) => setTimeout(resolve, 400)); });
    expect(pageCalls()).toBe(1);
    expect(result.current.events.map((event) => event.seq)).toEqual([2]);
  });

  it('keeps the last summary when a refresh fails and reports the failure instead of blanking the cards', async () => {
    let fail = false;
    requestMock.mockImplementation(async (path: string) => {
      if (path.endsWith('/summary')) {
        if (fail) throw new Error('500');
        return { ...summary, pending_writes: 2 };
      }
      return page([{ seq: 1, action: 'a' }], null);
    });
    const { result } = renderHook(() => useUserActivity(), { wrapper: RouterWrapper });
    await waitFor(() => expect(result.current.summary?.pending_writes).toBe(2));
    expect(result.current.summaryFailed).toBe(false);

    fail = true;
    act(() => result.current.reload());

    await waitFor(() => expect(result.current.summaryFailed).toBe(true));
    expect(result.current.summary?.pending_writes).toBe(2);
    expect(result.current.summary?.total_24h).toBe(1284);
  });

  it('switches the recording of page views through the settings endpoint and refreshes the journal', async () => {
    vi.spyOn(message, 'success').mockImplementation(() => undefined);
    const { result } = renderHook(() => useUserActivity(), { wrapper: RouterWrapper });
    await waitFor(() => expect(result.current.events).toHaveLength(2));
    const callsBefore = journalCalls().length;
    expect(callsBefore).toBe(1);
    requestMock.mockImplementation(async (path: string) => {
      if (path === '/settings/user-activity/user_view') return { key: 'user_view', enabled: true, retention_days: 365 };
      if (path.endsWith('/summary')) return { ...summary, disabled_categories: [] };
      return page([{ seq: 1, action: 'a' }], null);
    });

    await act(async () => { await result.current.setViewsEnabled(true); });

    expect(requestMock).toHaveBeenCalledWith('/settings/user-activity/user_view', { method: 'PATCH', body: { enabled: true } });
    expect(result.current.savingViews).toBe(false);
    // переключение меняет сводку и само попадает в журнал — перечитываются и сводка, и список
    await waitFor(() => expect(result.current.summary?.disabled_categories).toEqual([]));
    await waitFor(() => expect(journalCalls()).toHaveLength(callsBefore + 1));
  });

  it('reports a refused switch and keeps the state the server has', async () => {
    const errorSpy = vi.spyOn(message, 'errorFrom').mockImplementation(() => undefined);
    const { result } = renderHook(() => useUserActivity(), { wrapper: RouterWrapper });
    await waitFor(() => expect(result.current.summary?.disabled_categories).toEqual(['user_view']));
    requestMock.mockImplementation(async (path: string) => {
      if (path === '/settings/user-activity/user_view') throw new Error('400');
      if (path.endsWith('/summary')) return summary;
      return page([{ seq: 1, action: 'a' }], null);
    });

    await act(async () => { await result.current.setViewsEnabled(false); });

    expect(result.current.savingViews).toBe(false);
    expect(result.current.summary?.disabled_categories).toEqual(['user_view']);
    expect(errorSpy).toHaveBeenCalled();
  });
});
