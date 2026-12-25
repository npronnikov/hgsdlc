import { act, fireEvent, renderHook, screen, waitFor } from '@testing-library/react';
import { HashRouter, Link, MemoryRouter, useLocation, useNavigate } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiRequestError, apiRequest, apiRequestBlobResponse, formatErrorMessage, i18n, message } from '@shared/index';
import { useActivityActors, useActivityEventCard, useUserActivity } from './useUserActivity';
import { fetchUserActivityEvent, searchUserActivityActors } from '../api';
import type { ActivityPage, UserActivityEvent, UserActivityFact, UserActivitySummary } from '../model';

// карточка события и подсказки пользователей читаются своими функциями api/: остальное идёт через apiRequest
vi.mock('../api', async () => {
  const actual = await vi.importActual<typeof import('../api')>('../api');
  return { ...actual, fetchUserActivityEvent: vi.fn(), searchUserActivityActors: vi.fn() };
});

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
const cardMock = vi.mocked(fetchUserActivityEvent);
const actorsMock = vi.mocked(searchUserActivityActors);

/** Ответ выгрузки: файл и заголовки, которыми сервер говорит о нём. */
function csvResponse(headers: Record<string, string> = {}): Response {
  return new Response('csv', { status: 200, headers });
}

let currentUser: { username: string; roles: string[]; permissions: Record<string, boolean> } | null = null;

/** Администратор без роли аудитора: сервер отдаёт ему только факт записи событий — журнал без контекста. */
const admin = { username: 'admin', roles: ['ADMIN'], permissions: { user_activity_view: true } };

/** Аудитор: полный журнал — с контекстом и данными событий; поиск и фильтры ссылки ему открыты. */
const auditor = { username: 'audit', roles: ['AUDITOR'], permissions: { user_activity_view: true } };

/** Страница по номеру, как её отдаёт сервер: строки и общее число строк выборки. */
function page(items: Array<{ seq: number; action: string }>, total: number | null = null): ActivityPage {
  return {
    total: total ?? items.length,
    page: 0,
    size: 50,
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

/** Страница, как её сервер отдаёт не аудитору: строки — только факты записи, без номера строки и контекста. */
function maskedPage(actions: string[] = ['a', 'b']): ActivityPage {
  const items: UserActivityFact[] = actions.map((action) => ({
    occurred_at: '2026-11-22T12:41:07Z', event_type: 'USER_MUTATION', category: 'user_mutation', action, result: 'SUCCESS',
  }));
  return { items, total: items.length, page: 0, size: 50, masked: true };
}

/** Ушёл ли запрос с фильтром контекста — поиском или выборкой по пользователю, проекту и сущности. */
function hasContextFilter(call: string): boolean {
  return /[?&](q|user|project_id|entity_type|entity_id)=/.test(call);
}

const summary: UserActivitySummary = {
  total_24h: 1284, failed_logins_24h: 7, failed_writes: 0, pending_writes: 0,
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
    // журнал с контекстом — поиском, фильтрами ссылки — читает аудитор; режим без контекста — в тестах ниже
    currentUser = auditor;
    initialEntry = '/user-activity';
    cardMock.mockReset();
    actorsMock.mockReset();
    requestMock.mockImplementation(async (path: string) => {
      if (path === '/api/user-activity/summary' || path === '/user-activity/summary') return summary;
      return page([{ seq: 2, action: 'a' }, { seq: 1, action: 'b' }], 5);
    });
  });

  it('loads the first page and the summary', async () => {
    const { result } = renderHook(() => useUserActivity(), { wrapper: RouterWrapper });
    await waitFor(() => expect(result.current.events).toHaveLength(2));
    expect(result.current.summary?.total_24h).toBe(1284);
    expect(result.current.page).toBe(1);
    expect(result.current.total).toBe(5);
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
    // переход на вторую страницу меняет ту же запись адреса, не добавляя записи в историю
    act(() => result.current.onPageChange(2, 50));
    await waitFor(() => expect(locationSearch()).toBe('?types=LOGIN_FAILED&preset=failedLogins&page=2'));
    await waitFor(() => expect(activityCall()).toBe('/user-activity?types=LOGIN_FAILED&page=1'));

    // «Назад»: прежняя выборка — и адрес, и запрос к серверу
    act(() => { fireEvent.click(screen.getByTestId('history-back')); });
    await waitFor(() => expect(result.current.filters).toEqual({ q: 'alice' }));
    expect(locationSearch()).toBe('?q=alice');
    await waitFor(() => expect(activityCall()).toBe('/user-activity?q=alice&page=0'));

    act(() => { fireEvent.click(screen.getByTestId('history-back')); });
    await waitFor(() => expect(locationSearch()).toBe(''));
    await waitFor(() => expect(result.current.filters).toEqual({}));

    // «Вперёд» проходит те же выборки, включая открытую вторую страницу
    act(() => { fireEvent.click(screen.getByTestId('history-forward')); });
    await waitFor(() => expect(result.current.filters).toEqual({ q: 'alice' }));
    act(() => { fireEvent.click(screen.getByTestId('history-forward')); });
    await waitFor(() => expect(result.current.filters).toEqual({ types: ['LOGIN_FAILED'], preset: 'failedLogins' }));
    expect(locationSearch()).toBe('?types=LOGIN_FAILED&preset=failedLogins&page=2');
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

  it('requests the page the pager names and reports the size of the selection', async () => {
    requestMock.mockImplementation(async (path: string) => {
      if (path.endsWith('/summary')) return summary;
      return String(path).includes('page=1')
        ? page([{ seq: 1, action: 'second page' }], 3)
        : page([{ seq: 3, action: 'a' }, { seq: 2, action: 'b' }], 3);
    });
    const { result } = renderHook(() => useUserActivity(), { wrapper: RouterWrapper });
    await waitFor(() => expect(result.current.events).toHaveLength(2));
    expect(result.current.total).toBe(3);
    expect(result.current.page).toBe(1);
    expect(result.current.pageSize).toBe(50);

    // как в списке запусков: пагинатор называет страницу с единицы, сервер получает её с нуля
    act(() => result.current.onPageChange(2, 50));

    await waitFor(() => expect(result.current.events.map((event) => event.seq)).toEqual([1]));
    expect(result.current.page).toBe(2);
    expect(result.current.total).toBe(3);
    expect(requestMock.mock.calls.map(([url]) => String(url))).toContain('/user-activity?page=1');

    // размер страницы — тоже часть листания; адрес страницы он не меняет
    act(() => result.current.onPageChange(1, 10));
    await waitFor(() => expect(activityCall()).toBe('/user-activity?page=0&size=10'));
    expect(result.current.pageSize).toBe(10);
    expect(locationSearch()).toBe('');
  });

  it('shows the refusal of a page and does not request it again by itself', async () => {
    requestMock.mockImplementation(async (path: string) => {
      if (path.endsWith('/summary')) return summary;
      return String(path).includes('page=1') ? Promise.reject(new Error('boom')) : page([{ seq: 2, action: 'a' }], 5);
    });
    const { result } = renderHook(() => useUserActivity(), { wrapper: RouterWrapper });
    await waitFor(() => expect(result.current.events).toHaveLength(1));
    const secondPageCalls = (): number => journalCalls().filter((call) => call.includes('page=1')).length;

    act(() => result.current.onPageChange(2, 50));

    await waitFor(() => expect(result.current.error).toBeTruthy());
    expect(result.current.page).toBe(2);
    await act(async () => { await new Promise((resolve) => setTimeout(resolve, 400)); });
    expect(secondPageCalls()).toBe(1);
  });

  it('applies a preset to the request and clears it when toggled off', async () => {
    const { result } = renderHook(() => useUserActivity(), { wrapper: RouterWrapper });
    await waitFor(() => expect(result.current.events).toHaveLength(2));

    act(() => result.current.applyPreset('failedLogins'));
    await waitFor(() => expect(activityCall()).toContain('types=LOGIN_FAILED'));
    expect(result.current.filters.preset).toBe('failedLogins');

    act(() => result.current.applyPreset(null));
    await waitFor(() => expect(activityCall()).toBe('/user-activity?page=0'));
  });

  it('keeps the rows of the selection on the screen and shows the error when a refresh fails', async () => {
    await i18n.changeLanguage('en');
    const { result } = renderHook(() => useUserActivity(), { wrapper: RouterWrapper });
    await waitFor(() => expect(result.current.events).toHaveLength(2));
    // отказ хранилища во время обновления: список отвечает 503 audit_journal_unavailable
    requestMock.mockImplementation(async (path: string) => {
      if (path.endsWith('/summary')) return summary;
      throw new ApiRequestError(
        'audit_journal_unavailable: The activity journal is unavailable and cannot be read. Try again later.',
        'audit_journal_unavailable', [], 503,
      );
    });

    act(() => result.current.reload());

    // отказ хранилища не превращает прочитанный журнал в пустой: строки остаются на месте
    await waitFor(() => expect(result.current.error).toBeTruthy());
    expect(result.current.events.map((event) => event.seq)).toEqual([2, 1]);
    expect(result.current.total).toBe(5);
    // отказ журнала назван его кодом словами интерфейса, а не общим текстом и не английской строкой сервера
    expect(result.current.error).toBe('The activity journal is unavailable and cannot be read. Try again later.');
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
    expect(result.current.total).toBe(0);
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
      'audit_journal_unavailable: The activity journal is unavailable and cannot be read. Try again later.',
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
      + 'The activity journal is unavailable and cannot be read. Try again later.',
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
      '/user-activity?types=LOGIN&q=alice&result=DENIED&user=alice&project_id=6b6fc84b&entity_type=run&entity_id=0b095e35&page=0',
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
    await waitFor(() => expect(activityCall()).toBe('/user-activity?project_id=6b6fc84b&page=0'));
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
    await waitFor(() => expect(activityCall()).toBe('/user-activity?types=LOGIN&q=alice&page=0'));
  });

  it('reads the page from the address and starts a new selection from the first page', async () => {
    requestMock.mockImplementation(async (path: string) => (path.endsWith('/summary')
      ? summary
      : page([{ seq: 1, action: String(path) }], 200)));
    initialEntry = '/user-activity?page=3';
    const { result } = renderHook(() => useUserActivity(), { wrapper: RouterWrapper });

    await waitFor(() => expect(result.current.page).toBe(3));
    await waitFor(() => expect(activityCall()).toBe('/user-activity?page=2'));
    expect(locationSearch()).toBe('?page=3');
    // новый фильтр показывает первую страницу — номер страницы сбрасывается
    act(() => result.current.setFilters({ q: 'alice' }));
    await waitFor(() => expect(activityCall()).toBe('/user-activity?q=alice&page=0'));
    expect(result.current.page).toBe(1);
    await waitFor(() => expect(locationSearch()).toBe('?q=alice'));
  });

  it('returns to the first page when the selection got shorter than the page number', async () => {
    requestMock.mockImplementation(async (path: string) => (path.endsWith('/summary')
      ? summary
      : String(path).includes('page=3') ? page([], 4) : page([{ seq: 1, action: 'a' }], 4)));
    const { result } = renderHook(() => useUserActivity(), { wrapper: RouterWrapper });
    await waitFor(() => expect(result.current.events).toHaveLength(1));

    act(() => result.current.onPageChange(4, 1));

    // за последней страницей строк нет, а выборка не пуста — как в списке запусков, открывается первая
    await waitFor(() => expect(result.current.page).toBe(1));
    expect(result.current.events.map((event) => event.seq)).toEqual([1]);
    expect(locationSearch()).toBe('');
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

  it('switches the recording of views through the settings endpoint and refreshes the journal', async () => {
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

  describe('event card and user suggestions', () => {
    const card: UserActivityEvent = {
      seq: 7, occurred_at: '2026-11-22T12:41:07Z', user_id: 'alice', username_snapshot: 'Alice',
      event_type: 'USER_MUTATION', category: 'user_mutation', action: 'projects.create', result: 'SUCCESS',
    };

    /** пауза дольше дебаунса подсказок (300 мс): запрос, которому она нужна, уже ушёл */
    async function waitSuggestions(): Promise<void> {
      await act(async () => { await new Promise((resolve) => setTimeout(resolve, 450)); });
    }

    it('reads the card once per opened row number, however many times the card is redrawn', async () => {
      let finish: (value: UserActivityEvent) => void = () => undefined;
      cardMock.mockImplementation(() => new Promise<UserActivityEvent>((resolve) => { finish = resolve; }));
      const initial = { seq: 7 as number | null };
      const { result, rerender } = renderHook(({ seq }: { seq: number | null }) => useActivityEventCard(seq), { initialProps: initial });
      expect(result.current.state).toEqual({ status: 'loading' });

      rerender({ seq: 7 });
      rerender({ seq: 7 });
      expect(cardMock).toHaveBeenCalledTimes(1);
      expect(cardMock.mock.calls[0]![0]).toBe(7);

      await act(async () => { finish(card); });
      expect(result.current.state).toEqual({ status: 'ready', card });
    });

    it('asks for no card while the row has no number, as in a journal without context', async () => {
      // ответ карточки не нужен: важны сами запросы
      cardMock.mockImplementation(() => new Promise<UserActivityEvent>(() => undefined));
      const initial = { seq: null as number | null };
      const { result, rerender } = renderHook(({ seq }: { seq: number | null }) => useActivityEventCard(seq), { initialProps: initial });
      await waitSuggestions();
      expect(cardMock).not.toHaveBeenCalled();
      expect(result.current.state).toEqual({ status: 'idle' });

      rerender({ seq: 7 });
      expect(cardMock).toHaveBeenCalledTimes(1);
      // карточку закрыли: номер ушёл — запрос по нему больше не повторяется
      rerender({ seq: null });
      await waitSuggestions();
      expect(cardMock).toHaveBeenCalledTimes(1);
      expect(result.current.state).toEqual({ status: 'idle' });
    });

    it('tells apart a row that is gone from a failed read, and reads the card again on retry', async () => {
      cardMock
        .mockRejectedValueOnce(new ApiRequestError('not_found: no such row', 'not_found', [], 404))
        .mockRejectedValueOnce(new ApiRequestError('internal: store is unavailable', 'internal', [], 500))
        .mockResolvedValueOnce(card);
      const { result } = renderHook(() => useActivityEventCard(7));

      await waitFor(() => expect(result.current.state).toEqual({ status: 'missing' }));
      act(() => result.current.retry());
      await waitFor(() => expect(result.current.state).toEqual({ status: 'failed' }));
      act(() => result.current.retry());
      await waitFor(() => expect(result.current.state).toEqual({ status: 'ready', card }));
      expect(cardMock).toHaveBeenCalledTimes(3);
    });

    it('suggests the recorded users after a pause in typing, and not for fewer than two characters', async () => {
      actorsMock.mockResolvedValue([{ user_id: 'u-42', username_snapshot: 'Alice' }]);
      const { result } = renderHook(
        () => ({ journal: useUserActivity(), users: useActivityActors(true) }),
        { wrapper: RouterWrapper },
      );
      await waitFor(() => expect(result.current.journal.events).toHaveLength(2));

      // один знак (даже с пробелами по краям) — не ищут
      act(() => result.current.users.setActorQuery(' a '));
      await waitSuggestions();
      expect(actorsMock).not.toHaveBeenCalled();

      act(() => result.current.users.setActorQuery('al'));
      await act(async () => { await new Promise((resolve) => setTimeout(resolve, 150)); });
      // пауза ещё не кончилась — запроса нет; ввод продолжился: запрос один, по последнему тексту
      expect(actorsMock).not.toHaveBeenCalled();
      act(() => result.current.users.setActorQuery('ali'));
      await waitFor(() => expect(result.current.users.actors).toEqual([{ user_id: 'u-42', username_snapshot: 'Alice' }]));
      expect(actorsMock).toHaveBeenCalledTimes(1);
      expect(actorsMock.mock.calls[0]![0]).toBe('ali');

      // выбранный субъект задаёт фильтр `user` своим идентификатором: он уходит в выборку и в адрес
      act(() => result.current.journal.setFilters((prev) => ({ ...prev, user: result.current.users.actors[0]!.user_id })));
      await waitFor(() => expect(activityCall()).toContain('user=u-42'));
      expect(locationSearch()).toContain('user=u-42');
    });

    it('reads the recent users with an empty query once the filter is focused, after the same pause', async () => {
      actorsMock.mockResolvedValue([{ user_id: 'u-7', username_snapshot: 'Recent' }]);
      const { result } = renderHook(() => useActivityActors(true));
      // фильтра ещё не касались: пустой ввод — не запрос
      await waitSuggestions();
      expect(actorsMock).not.toHaveBeenCalled();

      act(() => result.current.loadRecentActors());
      // пауза ещё не кончилась — запроса нет
      await act(async () => { await new Promise((resolve) => setTimeout(resolve, 150)); });
      expect(actorsMock).not.toHaveBeenCalled();
      await waitFor(() => expect(result.current.actors).toEqual([{ user_id: 'u-7', username_snapshot: 'Recent' }]));
      // сервер предлагает недавних субъектов по пустому поиску
      expect(actorsMock).toHaveBeenCalledTimes(1);
      expect(actorsMock.mock.calls[0]![0]).toBe('');

      // один знак не ищут и после фокуса; возвращение к пустому вводу — снова недавние субъекты
      act(() => result.current.setActorQuery('a'));
      expect(result.current.actors).toEqual([]);
      await waitSuggestions();
      expect(actorsMock).toHaveBeenCalledTimes(1);
      act(() => result.current.setActorQuery(''));
      await waitFor(() => expect(actorsMock).toHaveBeenCalledTimes(2));
      expect(actorsMock.mock.calls[1]![0]).toBe('');
    });

    it('asks for no suggestions for a reader without context', async () => {
      const { result } = renderHook(() => useActivityActors(false));

      act(() => result.current.setActorQuery('alice'));
      // и фокус с пустым вводом — тоже: поиск субъектов закрыт вместе с контекстом
      act(() => result.current.loadRecentActors());
      await waitSuggestions();

      expect(actorsMock).not.toHaveBeenCalled();
      expect(result.current.actors).toEqual([]);
    });
  });

  describe('journal without context', () => {
    it('sends no context filter of a link for an administrator who is not an auditor, and clears them from the address', async () => {
      currentUser = admin;
      // ссылка, переданная аудитором: пользователь, поиск, проект и сущность; типы, результат, период и страница — о самой выборке
      initialEntry = [
        '/user-activity?user=alice&q=alice&project_id=6b6fc84b&entity_type=run&entity_id=0b095e35',
        'types=LOGIN&result=DENIED&from=2026-11-01T00:00:00Z&page=2',
      ].join('&');
      const { result } = renderHook(() => useUserActivity(), { wrapper: RouterWrapper });

      await waitFor(() => expect(result.current.events).toHaveLength(2));
      // роль известна до первого запроса: ни один запрос не ушёл с фильтром контекста — с ним сервер ответил бы 403
      expect(journalCalls().some(hasContextFilter)).toBe(false);
      expect(journalCalls()).toHaveLength(1);
      expect(activityCall()).toBe('/user-activity?types=LOGIN&result=DENIED&from=2026-11-01T00%3A00%3A00Z&page=1');
      expect(result.current.masked).toBe(true);
      expect(result.current.filters).toEqual({ types: ['LOGIN'], result: 'DENIED', from: '2026-11-01T00:00:00Z' });
      expect(result.current.error).toBeNull();
      // из адреса они ушли тоже — заменой записи, а не новой записью в истории
      expect(locationSearch()).toBe('?types=LOGIN&result=DENIED&from=2026-11-01T00%3A00%3A00Z&page=2');
    });

    it('drops the context filters the page sets for a reader who is not an auditor, and follows a link without them', async () => {
      currentUser = admin;
      const { result } = renderHook(() => useUserActivity(), { wrapper: LinkWrapper });
      await waitFor(() => expect(result.current.events).toHaveLength(2));

      act(() => result.current.setFilters({ q: 'alice', user: 'alice', project_id: '6b6fc84b', result: 'DENIED' }));

      // поиск и выборка по пользователю и проекту сняты, результат события остался
      await waitFor(() => expect(activityCall()).toBe('/user-activity?result=DENIED&page=0'));
      expect(result.current.filters).toEqual({ result: 'DENIED' });
      expect(locationSearch()).toBe('?result=DENIED');

      // ссылка из карточки события — выборка по проекту: этому читателю она закрыта, адрес заменён на чистый
      fireEvent.click(screen.getByTestId('follow-link'));

      await waitFor(() => expect(activityCall()).toBe('/user-activity?page=0'));
      expect(result.current.filters).toEqual({});
      expect(locationSearch()).toBe('');
      expect(journalCalls().some(hasContextFilter)).toBe(false);
    });

    it('trusts the server over the role: a masked page turns the mode on and the context filters of the address are dropped', async () => {
      // роль изменили при живой сессии: приложение ещё считает читателя аудитором, сервер уже отдаёт ему только факты
      requestMock.mockImplementation(async (path: string) => (path.endsWith('/summary') ? summary : maskedPage()));
      initialEntry = '/user-activity?types=LOGIN&q=alice';
      const { result } = renderHook(() => useUserActivity(), { wrapper: RouterWrapper });

      await waitFor(() => expect(result.current.masked).toBe(true));
      // первый запрос ушёл по роли, с поиском; второй — по слову сервера, уже без фильтров контекста
      await waitFor(() => expect(journalCalls()).toEqual([
        'GET /user-activity?types=LOGIN&q=alice&page=0',
        'GET /user-activity?types=LOGIN&page=0',
      ]));
      expect(result.current.filters).toEqual({ types: ['LOGIN'] });
      expect(result.current.error).toBeNull();
      expect(locationSearch()).toBe('?types=LOGIN');
    });

    it('reads the refusal of the context filters as the server masking the journal, and shows no error', async () => {
      await i18n.changeLanguage('en');
      // роль молчит, а сервер фильтры контекста читателю уже закрыл: 403 forbidden
      requestMock.mockImplementation(async (path: string) => {
        if (path.endsWith('/summary')) return summary;
        if (/[?&](q|user|project_id|entity_type|entity_id)=/.test(path)) {
          throw new ApiRequestError(
            'forbidden: Journal filters by user, project, entity and search are available to auditors only',
            'forbidden', [], 403,
          );
        }
        return maskedPage();
      });
      initialEntry = '/user-activity?user=alice';
      const { result } = renderHook(() => useUserActivity(), { wrapper: RouterWrapper });

      await waitFor(() => expect(result.current.masked).toBe(true));
      await waitFor(() => expect(result.current.events).toHaveLength(2));
      // отказ не стал баннером об ошибке: выборка перечиталась без фильтра, который сервер не принял
      expect(journalCalls()).toEqual(['GET /user-activity?user=alice&page=0', 'GET /user-activity?page=0']);
      expect(result.current.error).toBeNull();
      expect(result.current.filters).toEqual({});
      expect(locationSearch()).toBe('');
    });

    it('leaves a refusal of the journal itself an error: only a refusal of the context filters speaks of the masked mode', async () => {
      // журнал в целом закрыт — и без фильтров контекста: это ошибка доступа, а не режим без контекста
      requestMock.mockImplementation(async (path: string) => {
        if (path.endsWith('/summary')) return summary;
        throw new ApiRequestError('forbidden: User activity journal is available to administrators and auditors only', 'forbidden', [], 403);
      });
      const { result } = renderHook(() => useUserActivity(), { wrapper: RouterWrapper });

      await waitFor(() => expect(result.current.error).toBeTruthy());
      expect(result.current.masked).toBe(false);
      expect(result.current.events).toEqual([]);
    });

    it('says the exported file has no context and data when the server masked the export', async () => {
      await i18n.changeLanguage('en');
      currentUser = admin;
      const success = vi.spyOn(message, 'success').mockImplementation(() => undefined);
      const warning = vi.spyOn(message, 'warning').mockImplementation(() => undefined);
      vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => undefined);
      Object.defineProperty(window.URL, 'createObjectURL', { value: vi.fn(() => 'blob:journal'), configurable: true });
      Object.defineProperty(window.URL, 'revokeObjectURL', { value: vi.fn(), configurable: true });
      // сервер отдал файл со столбцами [masked] и сказал об этом заголовком
      responseMock.mockResolvedValue(csvResponse({ 'X-Export-Rows': '5', 'X-Export-Truncated': 'false', 'X-Export-Masked': 'true' }));
      initialEntry = '/user-activity?q=alice&types=EXPORT';
      const { result } = renderHook(() => useUserActivity(), { wrapper: RouterWrapper });
      await waitFor(() => expect(result.current.events).toHaveLength(2));

      await act(async () => { await expect(result.current.exportCsv()).resolves.toBe(true); });

      // файл скачан, но сообщение не выдаёт его за выгрузку с контекстом и данными
      expect(success).toHaveBeenCalledWith('Journal exported to CSV without context and data');
      expect(success).not.toHaveBeenCalledWith('Journal exported to CSV');
      expect(warning).not.toHaveBeenCalled();
      // и в выгрузку фильтр контекста из ссылки не ушёл
      expect(responseMock).toHaveBeenCalledWith('/user-activity/export?types=EXPORT');
    });
  });
});
