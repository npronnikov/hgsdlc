import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import userEvent from '@testing-library/user-event';
import { ApiRequestError, apiRequest, apiRequestBlobResponse, i18n, message } from '@shared/index';
import { fetchUserActivityEvent, searchUserActivityActors } from '../api';
import { UserActivityPage } from './UserActivityPage';
import type { ActivityPage, UserActivityEvent, UserActivityFact, UserActivitySummary } from '../model';

// карточка события и подсказки пользователей читаются своими функциями api/: остальное идёт через apiRequest
vi.mock('../api', async () => {
  const actual = await vi.importActual<typeof import('../api')>('../api');
  return { ...actual, fetchUserActivityEvent: vi.fn(), searchUserActivityActors: vi.fn() };
});

vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  return { ...actual, apiRequest: vi.fn(), apiRequestBlobResponse: vi.fn(), useAuth: () => ({ user: currentUser }) };
});
vi.mock('@app/shell', () => ({ HeaderActionsPortal: ({ children }: { children: React.ReactNode }) => <>{children}</> }));

const requestMock = vi.mocked(apiRequest);
const responseMock = vi.mocked(apiRequestBlobResponse);
const cardMock = vi.mocked(fetchUserActivityEvent);
const actorsMock = vi.mocked(searchUserActivityActors);

/** Аудитор: полный журнал — с контекстом и данными событий; поиск и фильтры ссылки ему открыты. */
const auditor = { username: 'audit', roles: ['AUDITOR'], permissions: { user_activity_view: true } };

/** Администратор без роли аудитора (управляет учётными записями): видит только факт записи событий. */
const admin = { username: 'admin', roles: ['ADMIN'], permissions: { user_activity_view: true, users_manage: true } };

// журнал с контекстом — именами, адресами, поиском и фильтрами ссылки — читает аудитор; режим без контекста — в тестах ниже
let currentUser: { username: string; roles: string[]; permissions: Record<string, boolean> } = auditor;

const base = {
  occurred_at: '2026-11-22T12:41:07Z', user_id: 'alice', username_snapshot: 'Alice', result: 'SUCCESS' as const,
};

const events: UserActivityEvent[] = [
  { ...base, seq: 3, event_type: 'LOGIN_FAILED', category: 'auth', action: 'auth.login', result: 'DENIED', ip: '203.0.113.42', details: { attempted_username: 'mallory' } },
  { ...base, seq: 2, event_type: 'JOURNAL_PURGED', category: 'export', action: 'journal.purged', on_behalf_of: 'system', ip: undefined, details: { reason: 'retention', rows: 120 } },
  { ...base, seq: 1, event_type: 'ADMIN_USER_CHANGED', category: 'admin', action: 'admin.users.update', entity_type: 'user', entity_title: 'svc-report', ip: '203.0.113.12', details: { changes: { global_role: { old: 'FLOW_CONFIGURATOR', new: null }, git_token: { changed: true } } } },
];

/**
 * Те же события с полным контекстом и данными, каким их видит аудитор: имена, адреса, сессия, запрос,
 * идентификаторы сущностей и проекта.
 */
const contextEvents: UserActivityEvent[] = [
  {
    ...events[0]!,
    entity_id: '00000001-0000-4000-8000-000000000001', project_id: 'b230b133-a144-48c3-b4eb-50a68b835b51',
    auth_method: 'session', session_id: '3d5b1a20-6c3e-4a6b-9f0a-2b1d7e9c4411', user_agent: 'Mozilla/5.0',
    http_method: 'POST', http_path: '/api/auth/login', status_code: 401,
    source_node: 'hgsdlc-7f9c6-x2lqb', request_id: 'req-0001',
    error_code: 'invalid_credentials',
  },
  { ...events[1]!, entity_id: '00000002-0000-4000-8000-000000000002', entity_title: 'nightly-main', project_id: 'b230b133-a144-48c3-b4eb-50a68b835b52' },
  { ...events[2]!, entity_id: '00000003-0000-4000-8000-000000000003', project_id: 'b230b133-a144-48c3-b4eb-50a68b835b53' },
];

/** Строки, как их сервер отдаёт не аудитору: только факт записи — без номера строки, контекста и данных. */
const maskedEvents: UserActivityFact[] = [
  { occurred_at: base.occurred_at, event_type: 'LOGIN_FAILED', category: 'auth', action: 'auth.login', result: 'DENIED', status_code: 401 },
  { occurred_at: base.occurred_at, event_type: 'JOURNAL_PURGED', category: 'export', action: 'journal.purged', result: 'SUCCESS' },
  { occurred_at: base.occurred_at, event_type: 'ADMIN_USER_CHANGED', category: 'admin', action: 'admin.users.update', result: 'SUCCESS' },
];

/** Объяснение режима без контекста — над таблицей и в карточке события. */
const MASKED_BANNER = 'You see only the fact that events were recorded. Who did what, to which object, from where and what changed is visible to the auditor only.';

/** Ответ выгрузки: файл и заголовки, которыми сервер говорит о нём. */
function csvResponse(headers: Record<string, string> = {}): Response {
  return new Response('csv', { status: 200, headers });
}

/** Ушёл ли запрос с фильтром контекста — поиском или выборкой по пользователю, проекту и сущности. */
function hasContextFilter(url: string): boolean {
  return /[?&](q|user|project_id|entity_type|entity_id)=/.test(url);
}

const summary: UserActivitySummary = {
  total_24h: 1284, failed_logins_24h: 7, failed_writes: 3, pending_writes: 0,
  disabled_categories: ['user_view'],
};

let page: ActivityPage;
let summaryData: UserActivitySummary;

function journalCalls(): string[] {
  return requestMock.mock.calls.map(([url]) => String(url)).filter((url) => url.startsWith('/user-activity?') || url === '/user-activity');
}

/** строка таблицы, в которой есть событие с данным описанием */
function rowWith(text: string): HTMLElement {
  const row = screen.getAllByTestId('user-activity-row').find((item) => within(item).queryByText(text));
  if (!row) throw new Error(`row not found: ${text}`);
  return row;
}

/** строка запроса текущего адреса страницы: журнал хранит в ней фильтры */
function LocationSearch(): JSX.Element {
  const location = useLocation();
  return <span data-testid="location-search">{location.search}</span>;
}

function locationSearch(): string {
  return screen.getByTestId('location-search').textContent ?? '';
}

/** Пункт фильтра типов с данным текстом: знак «✕» внутри пункта — отдельный элемент со своим названием для экранного диктора. */
async function typeOption(text: string): Promise<HTMLElement> {
  return waitFor(() => screen.getByText(
    (_, element) => Boolean(element?.classList.contains('ant-select-item-option-content') && element.textContent === text),
  ) as HTMLElement);
}

function renderPage(entry = '/user-activity'): void {
  render(
    <MemoryRouter initialEntries={[entry]}>
      <Routes>
        <Route path="/user-activity" element={<><UserActivityPage /><LocationSearch /></>} />
        <Route path="/settings" element={<div>settings destination</div>} />
      </Routes>
    </MemoryRouter>,
  );
}

describe('UserActivityPage', () => {
  beforeEach(async () => {
    await i18n.changeLanguage('en');
    requestMock.mockReset();
    responseMock.mockReset();
    currentUser = auditor;
    page = { items: events, next_cursor: null };
    summaryData = summary;
    requestMock.mockImplementation(async (path: string) => (path === '/user-activity/summary' ? summaryData : page));
    // карточка с сервера не прочитана: пока (и если тест не задал ответ) карточка показывает строку списка
    cardMock.mockReset();
    cardMock.mockImplementation(() => new Promise<UserActivityEvent>(() => undefined));
    actorsMock.mockReset();
    actorsMock.mockResolvedValue([]);
  });

  it('renders the summary and one readable sentence per event', async () => {
    renderPage();

    expect(await screen.findByText('Events · 24 h')).toBeInTheDocument();
    expect(screen.getByText('1284')).toBeInTheDocument();
    expect(screen.getByText('Failed logins · 24 h')).toBeInTheDocument();
    // список приходит после дебаунса — позже сводки
    expect(await screen.findAllByTestId('user-activity-row')).toHaveLength(3);
    expect(screen.getByText('Sign-in attempt for «mallory»')).toBeInTheDocument();
    expect(screen.getByText('Activity journal purged: retention period expired · 120 records')).toBeInTheDocument();
    expect(screen.getByText('Changed: user account')).toBeInTheDocument();
    expect(screen.getByText('203.0.113.42')).toBeInTheDocument();
  });

  it('does not stay silent about a disabled type and counts retried writes, not lost ones', async () => {
    // «Открыть настройки» журнала — у того, кто управляет учётными записями
    currentUser = admin;
    renderPage();

    expect(await screen.findByTestId('user-activity-disabled-alert')).toHaveTextContent('Disabled type: Views');
    // три события хранилище не приняло с первого раза — они дописаны повтором: карточка, а не тревога
    expect(screen.getByText('Retried').closest('.requests-summary-card')).toHaveTextContent('3');
    expect(screen.queryByTestId('user-activity-pending-alert')).toBeNull();
    expect(screen.queryByText(/were not written/)).toBeNull();
    // «Открыть настройки» — из предупреждения о выключенном типе
    fireEvent.click(within(screen.getByTestId('user-activity-disabled-alert')).getByText('Open settings'));
    expect(await screen.findByText('settings destination')).toBeInTheDocument();
  });

  it('warns while events are waiting for the store and keeps that apart from the retried count', async () => {
    summaryData = { ...summary, failed_writes: 12, pending_writes: 2 };
    renderPage();

    const alert = await screen.findByTestId('user-activity-pending-alert');
    expect(alert).toHaveTextContent('2 events are waiting for the store');
    expect(alert).toHaveTextContent('Writing to the journal is lagging: the events are queued and are being retried.');
    // ждущие события — не дописанные: число баннера не подменяется счётчиком карточки
    expect(alert).not.toHaveTextContent('12');
    expect(screen.getByText('Retried').closest('.requests-summary-card')).toHaveTextContent('12');
  });

  it('shows lost events apart from the ones written later by a retry', async () => {
    summaryData = { ...summary, failed_writes: 12, lost_writes: 5 };
    renderPage();

    const lost = await screen.findByText('Lost');
    expect(lost.closest('.requests-summary-card')).toHaveTextContent('5');
    // карточка «Дозаписано» не смешивает с потерями
    expect(screen.getByText('Retried').closest('.requests-summary-card')).toHaveTextContent('7');
  });

  it('shows events that never reached the journal apart from the lost and the retried ones', async () => {
    // собрать событие не удалось: оно не дошло до очереди писателя и в failed_writes не входит
    summaryData = { ...summary, failed_writes: 12, lost_writes: 5, dropped_writes: 4 };
    renderPage();

    const dropped = await screen.findByText('Not recorded');
    expect(dropped.closest('.requests-summary-card')).toHaveTextContent('4');
    expect(dropped.closest('.requests-summary-card')).toHaveClass('requests-summary-card-failed');
    // карточка тревожная, а не тихая: записать и повторить такие события нельзя
    expect(screen.getByText('Retried').closest('.requests-summary-card')).toHaveTextContent('7');
    expect(screen.getByText('Lost').closest('.requests-summary-card')).toHaveTextContent('5');
    // потерянные и не записанные считаются порознь: в баннере своя строка у каждого вида потери
    const banner = screen.getByTestId('user-activity-pending-alert');
    expect(within(banner).getByText('4 events were not recorded — they could not be assembled')).toBeInTheDocument();
    expect(within(banner).getByText('5 events lost — the store did not accept them')).toBeInTheDocument();
    expect(within(banner).getByText('They never reached the journal and cannot be recovered. The reason is in the application log of this node (user_activity_event_dropped).')).toBeInTheDocument();
    expect(within(banner).getByText(/an event is lost with the start of the node/)).toBeInTheDocument();
  });

  it('names the not recorded events in the banner without a line about the lost ones', async () => {
    summaryData = { ...summary, dropped_writes: 1 };
    renderPage();

    const banner = await screen.findByTestId('user-activity-pending-alert');
    expect(within(banner).getByText('1 event was not recorded — it could not be assembled')).toBeInTheDocument();
    expect(banner).not.toHaveTextContent('lost');
    // ничего не ждёт и ничего не потеряно хранилищем: их строки в баннере нет
    expect(within(banner).queryByText(/an event is lost with the start of the node/)).toBeNull();
    expect(screen.queryByText(/were not written/)).toBeNull();
  });

  it('agrees the not recorded count with its number in Russian', async () => {
    await i18n.changeLanguage('ru');
    summaryData = { ...summary, dropped_writes: 2 };
    renderPage();

    const banner = (): HTMLElement => screen.getByTestId('user-activity-pending-alert');
    // «2 события» и «5 событий» — разные формы множественного числа
    expect(await screen.findByTestId('user-activity-pending-alert', {}, { timeout: 2000 }))
      .toHaveTextContent('2 события не записаны — собрать их не удалось');
    expect(screen.getByText('Не записано').closest('.requests-summary-card')).toHaveTextContent('2');

    // список уже прочитан: пока он читается, кнопка обновления нажатий не принимает
    await screen.findAllByTestId('user-activity-row');
    summaryData = { ...summary, dropped_writes: 5 };
    fireEvent.click(screen.getByText('Обновить'));
    await waitFor(() => expect(banner()).toHaveTextContent('5 событий не записано — собрать их не удалось'), { timeout: 2000 });
  });

  it('agrees the waiting count with its number and explains the retried card on hover and on keyboard focus', async () => {
    summaryData = { ...summary, failed_writes: 0, pending_writes: 1 };
    renderPage();

    expect(await screen.findByTestId('user-activity-pending-alert')).toHaveTextContent('1 event is waiting for the store');
    const retried = screen.getByText('Retried').closest<HTMLElement>('.requests-summary-card')!;
    expect(retried).toHaveTextContent('0');
    // «Дозаписано» коротко: что посчитано — в подсказке у названия
    expect(retried).not.toHaveTextContent('24 h');
    const hint = 'Events the store did not accept on the first attempt, without the lost ones: they are written later by a retry';
    // подсказка видна и тому, кто ведёт мышью, и тому, кто идёт по странице с клавиатуры
    const caption = within(retried).getByText('Retried');
    fireEvent.mouseEnter(caption);
    expect(await screen.findByText(hint)).toBeInTheDocument();
    fireEvent.mouseLeave(caption);
    fireEvent.focus(caption);
    expect(await screen.findByText(hint)).toBeInTheDocument();
  });

  it('does not pretend to know the retried count before the summary arrives', async () => {
    let resolveSummary: (value: UserActivitySummary) => void = () => undefined;
    requestMock.mockImplementation((path: string) => (path === '/user-activity/summary'
      ? new Promise<UserActivitySummary>((resolve) => { resolveSummary = resolve; })
      : Promise.resolve(page)));

    renderPage();
    const retried = screen.getByText('Retried').closest<HTMLElement>('.requests-summary-card')!;
    expect(retried).toHaveTextContent('—');

    await act(async () => { resolveSummary(summary); });
    expect(retried).toHaveTextContent('3');
  });

  it('agrees the waiting count with its number in Russian', async () => {
    await i18n.changeLanguage('ru');
    summaryData = { ...summary, failed_writes: 12, pending_writes: 3 };
    renderPage();

    const alert = await screen.findByTestId('user-activity-pending-alert');
    expect(alert).toHaveTextContent('3 события ждут хранилища');
    expect(alert).toHaveTextContent('Запись в журнал отстаёт');
    const retried = screen.getByText('Дозаписано').closest<HTMLElement>('.requests-summary-card')!;
    expect(retried).toHaveTextContent('12');
  });

  it('agrees the disabled types banner with its number in Russian', async () => {
    await i18n.changeLanguage('ru');
    // выключены два типа: число в согласовании с родительным падежом множественного числа
    summaryData = { ...summary, disabled_categories: ['user_view', 'assistant'] };
    renderPage();

    const alert = await screen.findByTestId('user-activity-disabled-alert');
    expect(alert).toHaveTextContent('Отключено типов: 2 — Просмотры, Ассистент');
    expect(screen.getByText('Отключено типов').closest('.requests-summary-card')).toHaveTextContent('2');
  });

  it('offers the new event types in the type filter', async () => {
    renderPage();
    await screen.findByText('Events · 24 h');

    const typeSelect = screen.getByTestId('user-activity-type-select');
    fireEvent.mouseDown(typeSelect.querySelector('.ant-select-selector')!);
    fireEvent.click(await screen.findByText('Access denied', { selector: '.ant-select-item-option-content' }));

    await waitFor(() => expect(journalCalls().at(-1)).toContain('types=ACCESS_DENIED'));
  });

  it('shows the sign-in method, the session and the node that wrote the event', async () => {
    page = {
      items: [{
        ...base, seq: 9, event_type: 'USER_MUTATION', category: 'user_mutation', action: 'projects.create', result: 'FAILURE',
        entity_type: 'project', ip: '203.0.113.12', error_code: 'ValidationException',
        session_id: '3d5b1a20-6c3e-4a6b-9f0a-2b1d7e9c4411', auth_method: 'oidc', source_node: 'hgsdlc-7f9c6-x2lqb',
      }],
      next_cursor: null,
    };
    renderPage();

    fireEvent.click(await screen.findByText('Created: project'));

    const drawer = await screen.findByTestId('user-activity-drawer');
    expect(within(drawer).getByText('Sign-in method')).toBeInTheDocument();
    expect(within(drawer).getByText('OIDC')).toBeInTheDocument();
    expect(within(drawer).getByText('Session')).toBeInTheDocument();
    expect(within(drawer).getByText('3d5b1a20-6c3e-4a6b-9f0a-2b1d7e9c4411')).toBeInTheDocument();
    expect(within(drawer).getByText('Source node')).toBeInTheDocument();
    expect(within(drawer).getByText('hgsdlc-7f9c6-x2lqb')).toBeInTheDocument();
    expect(within(drawer).getByText('Error code').closest('tr')).toHaveTextContent('ValidationException');
  });

  it('names an API key request as its sign-in method and adds no rows for fields the event lacks', async () => {
    page = {
      items: [{ ...base, seq: 8, event_type: 'USER_MUTATION', category: 'user_mutation', action: 'runs.create', entity_type: 'run', auth_method: 'api_key', ip: '203.0.113.12' }],
      next_cursor: null,
    };
    renderPage();

    fireEvent.click(await screen.findByText('Created: run'));

    const drawer = await screen.findByTestId('user-activity-drawer');
    expect(within(drawer).getByText('Sign-in method')).toBeInTheDocument();
    expect(within(drawer).getByText('API key')).toBeInTheDocument();
    expect(within(drawer).queryByText('Session')).toBeNull();
    expect(within(drawer).queryByText('Source node')).toBeNull();
  });

  it('sends the preset filters to the server', async () => {
    renderPage();
    await screen.findByText('Events · 24 h');

    fireEvent.click(screen.getByTestId('user-activity-preset-failedLogins'));

    await waitFor(() => expect(journalCalls().at(-1)).toContain('types=LOGIN_FAILED'));
  });

  it('keeps the quick filters and list actions inside the table card', async () => {
    renderPage();
    await screen.findByText('Events · 24 h');

    const card = screen.getByTestId('user-activity-table-card');
    const toolbar = within(card).getByTestId('user-activity-presets');
    expect(toolbar).toHaveTextContent('Quick filters');
    expect(within(toolbar).getAllByTestId(/user-activity-preset-/)).toHaveLength(4);
    expect(within(card).getByTestId('user-activity-export-csv')).toBeInTheDocument();
    expect(await within(card).findAllByTestId('user-activity-row')).toHaveLength(3);
    // пресеты и строки таблицы — соседние элементы, быстрые фильтры не разбивают таблицу
    expect(toolbar.compareDocumentPosition(screen.getByTestId('user-activity-table')) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    // в шапке только фильтры с обновлением: действия над списком живут у списка
    const header = document.querySelector('.activity-controls') as HTMLElement;
    expect(within(header).queryByTestId('user-activity-export-csv')).toBeNull();
    expect(within(header).queryByTestId('user-activity-toolbar-reset')).toBeNull();
    expect(within(header).getByTestId('user-activity-search')).toBeInTheDocument();
  });

  it('offers the reset next to the quick filters once a filter is active', async () => {
    renderPage();
    await screen.findByText('Events · 24 h');
    expect(screen.queryByTestId('user-activity-toolbar-reset')).toBeNull();

    fireEvent.change(screen.getByTestId('user-activity-search'), { target: { value: 'alice' } });

    expect(await screen.findByTestId('user-activity-toolbar-reset')).toHaveTextContent('Reset filters');
    fireEvent.click(screen.getByTestId('user-activity-toolbar-reset'));
    await waitFor(() => expect(screen.queryByTestId('user-activity-toolbar-reset')).toBeNull());
    expect(screen.getByTestId('user-activity-search')).toHaveValue('');
  });

  it('clears the active quick filter on a second click', async () => {
    renderPage();
    await screen.findByText('Events · 24 h');

    fireEvent.click(screen.getByTestId('user-activity-preset-failedLogins'));
    await waitFor(() => expect(journalCalls().at(-1)).toContain('types=LOGIN_FAILED'));
    fireEvent.click(screen.getByTestId('user-activity-preset-failedLogins'));

    await waitFor(() => expect(journalCalls().at(-1)).not.toContain('types='));
  });

  it('shows what changed when an administrative event is opened', async () => {
    renderPage();
    await screen.findByText('Changed: user account');

    fireEvent.click(rowWith('Changed: user account'));

    const drawer = await screen.findByTestId('user-activity-drawer');
    expect(within(drawer).getByText('What changed')).toBeInTheDocument();
    expect(within(drawer).getByText('FLOW_CONFIGURATOR')).toBeInTheDocument();
    expect(within(drawer).getByText('203.0.113.12')).toBeInTheDocument();
    expect(within(drawer).getByText('changed (value hidden)')).toBeInTheDocument();
  });

  it('has a single search field: a user name is looked up through it', async () => {
    renderPage();
    await screen.findByText('Events · 24 h');

    const header = document.querySelector('.activity-controls') as HTMLElement;
    // besides the search, only the two date inputs of the period filter are text boxes
    expect(within(header).getAllByRole('textbox').filter((el) => !/^(From|To)$/.test(el.getAttribute('placeholder') ?? ''))).toHaveLength(1);
    expect(screen.queryAllByRole('radio')).toHaveLength(0);
    const search = screen.getByTestId('user-activity-search');
    expect(search).toHaveAttribute('placeholder', 'User, entity, IP, id');

    fireEvent.change(search, { target: { value: 'alice' } });

    await waitFor(() => expect(journalCalls().at(-1)).toContain('q=alice'));
  });

  it('shows the auditor the whole journal, addresses and export included', async () => {
    currentUser = { username: 'audit', roles: ['AUDITOR'], permissions: { user_activity_view: true } };
    renderPage();

    expect(await screen.findAllByTestId('user-activity-row')).toHaveLength(3);
    expect(screen.getByText('IP', { selector: 'th' })).toBeInTheDocument();
    expect(screen.getByText('203.0.113.42')).toBeInTheDocument();
    expect(screen.getByTestId('user-activity-export-csv')).toBeInTheDocument();
    expect(screen.getByTestId('user-activity-presets')).toBeInTheDocument();
  });

  it('says why the list is empty when the selected type is switched off', async () => {
    // «Открыть настройки» из пустого состояния — у того, кто управляет учётными записями
    currentUser = admin;
    page = { items: [], next_cursor: null };
    renderPage();
    await screen.findByText('Events · 24 h');

    // выключенный тип остаётся в фильтре, но с пометкой
    const typeSelect = screen.getByTestId('user-activity-type-select');
    fireEvent.mouseDown(typeSelect.querySelector('.ant-select-selector')!);
    fireEvent.click(await typeOption('View · ✕'));

    await waitFor(() => expect(journalCalls().at(-1)).toContain('types=USER_VIEW'));
    const empty = await screen.findByTestId('user-activity-empty');
    expect(empty).toHaveTextContent('Type «View» is disabled in settings');
    expect(within(empty).getByRole('button')).toHaveTextContent('Open settings');
    expect(within(empty).queryByRole('button', { name: 'Reset filters' })).toBeNull();
  });

  it('says a type is not implemented yet, with no way to switch it on', async () => {
    page = { items: [], next_cursor: null };
    summaryData = {
      total_24h: 0, failed_logins_24h: 0, failed_writes: 0, disabled_categories: [],
      categories: [{ key: 'user_view' as const, retention_days: 90, capture_available: false }],
    };
    renderPage();
    await screen.findByText('Events · 24 h');

    // тип без захвата помечен в фильтре так же, как выключенный
    const typeSelect = screen.getByTestId('user-activity-type-select');
    fireEvent.mouseDown(typeSelect.querySelector('.ant-select-selector')!);
    fireEvent.click(await typeOption('View · ✕'));

    const empty = await screen.findByTestId('user-activity-empty');
    expect(empty).toHaveTextContent('Recording of type «View» is not implemented yet');
    expect(within(empty).queryByRole('button')).toBeNull();
  });

  it('names the journal type in the drawer instead of showing its key', async () => {
    page = {
      items: [{ ...base, seq: 9, event_type: 'ADMIN_AUDIT_TOGGLED', category: 'admin', action: 'audit.category.updated',
        entity_type: 'activity_category', entity_id: 'assistant', entity_title: 'assistant', details: { category: 'assistant' } }],
      next_cursor: null,
    };
    renderPage();

    fireEvent.click(await screen.findByText('Journal settings changed: Assistant'));

    const drawer = await screen.findByTestId('user-activity-drawer');
    expect(within(drawer).getByText('Assistant')).toBeInTheDocument();
    expect(drawer).not.toHaveTextContent('journal type');
  });

  it('offers to reset filters when nothing matches', async () => {
    page = { items: [], next_cursor: null };
    renderPage();
    await screen.findByText('Events · 24 h');
    fireEvent.change(screen.getByTestId('user-activity-search'), { target: { value: 'nothing-here' } });

    const empty = await screen.findByTestId('user-activity-empty');
    expect(empty).toHaveTextContent('No events in this period');
    expect(within(empty).getByRole('button')).toHaveTextContent('Reset filters');
  });

  it('shows when it happened in UTC with seconds, in the list and in the card', async () => {
    renderPage();

    // 12:41 UTC в поясе браузера UTC+3 — это 15:41; в журнале время одно, в секундах и с отметкой пояса
    expect(await screen.findAllByText('22.11.2026 12:41:07 UTC')).toHaveLength(3);
    expect(screen.getByText('Time (UTC)', { selector: 'th' })).toBeInTheDocument();

    fireEvent.click(rowWith('Sign-in attempt for «mallory»'));
    const drawer = await screen.findByTestId('user-activity-drawer');
    expect(within(drawer).getByText('22.11.2026 12:41:07 UTC')).toBeInTheDocument();
  });

  it('reads the period in the same calendar days the time column shows', async () => {
    // 26.11 21:00 UTC — в поясе UTC+3 уже 27-е; выбор периода показывает 26-е, как колонка времени
    renderPage('/user-activity?from=2026-11-26T21:00:00Z&to=2026-11-28T21:00:00Z');

    await screen.findByText('Events · 24 h');
    const periodInputs = within(document.querySelector('.activity-controls') as HTMLElement)
      .getAllByRole('textbox').filter((el) => /^(From|To)$/.test(el.getAttribute('placeholder') ?? ''));
    expect(periodInputs.map((el) => (el as HTMLInputElement).value)).toEqual(['2026-11-26', '2026-11-28']);
    // границы уходят на сервер теми же моментами, что пришли из адреса
    await waitFor(() => expect(journalCalls().at(-1)).toContain('from=2026-11-26T21%3A00%3A00Z'));
    expect(journalCalls().at(-1)).toContain('to=2026-11-28T21%3A00%3A00Z');
  });

  it('sends a period picked by days to the server up to the last microsecond of the last day', async () => {
    renderPage();
    await screen.findAllByTestId('user-activity-row');
    const pick = (): HTMLInputElement[] => within(document.querySelector('.activity-controls') as HTMLElement)
      .getAllByRole('textbox').filter((el) => /^(From|To)$/.test(el.getAttribute('placeholder') ?? '')) as HTMLInputElement[];
    const [from, to] = pick() as [HTMLInputElement, HTMLInputElement];
    fireEvent.focus(from);
    fireEvent.change(from, { target: { value: '2026-12-13' } });
    fireEvent.keyDown(from, { key: 'Enter', code: 'Enter' });
    fireEvent.change(to, { target: { value: '2026-12-13' } });
    fireEvent.keyDown(to, { key: 'Enter', code: 'Enter' });

    // хранилище держит время до микросекунды и сравнивает включительно: …999Z терял последнюю тысячу микросекунд суток
    await waitFor(() => expect(journalCalls().at(-1)).toContain('from=2026-12-13T00%3A00%3A00.000Z'));
    expect(journalCalls().at(-1)).toContain('to=2026-12-13T23%3A59%3A59.999999Z');
    expect(locationSearch()).toContain('to=2026-12-13T23%3A59%3A59.999999Z');
  });

  it('does not show a sign-in method or a session for a sign-in that never authenticated anyone', async () => {
    page = {
      items: [{
        ...base, seq: 3, event_type: 'LOGIN_FAILED', category: 'auth', action: 'auth.login', result: 'DENIED', auth_method: 'session',
        ip: '203.0.113.42', error_code: 'invalid_credentials', details: { attempted_username: 'mallory' },
      }],
      next_cursor: null,
    };
    renderPage();

    fireEvent.click(await screen.findByText('Sign-in attempt for «mallory»'));

    const drawer = await screen.findByTestId('user-activity-drawer');
    expect(within(drawer).queryByText('Sign-in method')).toBeNull();
    expect(within(drawer).queryByText('Session')).toBeNull();
    expect(within(drawer).getByText('Error code').closest('tr')).toHaveTextContent('invalid_credentials');
  });

  it('names a denial by the request when the route is unknown, and by the entity when it has a name', async () => {
    page = {
      items: [
        {
          ...base, seq: 3, event_type: 'ACCESS_DENIED', category: 'auth', action: 'http.get', result: 'DENIED', ip: '127.0.0.1',
          http_method: 'GET', http_path: '/api/settings/user-activity', status_code: 403, error_code: 'access_denied',
          details: { resource: '/api/settings/user-activity', reason: 'journal_own_rule' },
        },
        {
          ...base, seq: 2, event_type: 'ACCESS_DENIED', category: 'auth', action: 'runtime.acp.processes.get', result: 'DENIED', ip: '127.0.0.1',
          entity_type: 'processe', http_method: 'GET', http_path: '/api/runtime/acp/processes', status_code: 403, error_code: 'ForbiddenException',
          details: { resource: '/api/runtime/acp/processes', reason: 'operator_only', required_role: 'ADMIN' },
        },
      ],
      next_cursor: null,
    };
    renderPage();

    // адрес запроса — в строке, а не только в карточке; обрывок «processe» не показывается
    expect(await screen.findByText('Access denied: GET request /api/settings/user-activity')).toBeInTheDocument();
    expect(screen.getByText('Access denied: GET request /api/runtime/acp/processes')).toBeInTheDocument();
    expect(screen.queryByText('Access denied: processe')).toBeNull();
    expect(screen.queryByText('Access denied: GET request')).toBeNull();
  });

  it.each([
    ['a denial that names only the type of the object', {
      ...base, seq: 7, event_type: 'ACCESS_DENIED', category: 'auth', action: 'projects.get', result: 'DENIED', entity_type: 'project',
      project_id: 'b230b133-a144-48c3-b4eb-50a68b835b52', ip: '127.0.0.1',
    }, 'Access denied: project'],
    ['a journal export', {
      ...base, seq: 8, event_type: 'EXPORT', category: 'export', action: 'user_activity.export.csv', entity_type: 'user_activity', details: { rows: 4 },
    }, 'Journal exported to CSV (4 rows)'],
    ['a journal purge', {
      ...base, seq: 9, event_type: 'JOURNAL_PURGED', category: 'export', action: 'journal.purged', entity_type: 'user_activity', details: { rows: 2, reason: 'retention' },
    }, 'Activity journal purged: retention period expired · 2 records'],
    ['a view of a list', {
      ...base, seq: 10, event_type: 'USER_VIEW', category: 'user_view', action: 'flows.get', entity_type: 'flow', ip: '127.0.0.1', details: { view_kind: 'resource', records_number: 6 },
    }, 'Viewed: flow · 6 records'],
  ])('adds no entity row to the card of %s', async (_name, event, caption) => {
    page = { items: [event as UserActivityEvent], next_cursor: null };
    renderPage();

    fireEvent.click(await screen.findByText(caption));

    const drawer = await screen.findByTestId('user-activity-drawer');
    expect(within(drawer).queryByText('Entity')).toBeNull();
    expect(within(drawer).queryByTestId('user-activity-history-entity')).toBeNull();
  });

  it('keeps the entity row when the event has an object', async () => {
    renderPage();

    fireEvent.click(await screen.findByText('Changed: user account'));

    const drawer = await screen.findByTestId('user-activity-drawer');
    expect(within(drawer).getByText('Entity').closest('tr')).toHaveTextContent('svc-report');
  });

  it('shows a denial with its code as it came and the missing role as rows of the card', async () => {
    page = {
      items: [{
        ...base, seq: 7, event_type: 'ACCESS_DENIED', category: 'auth', action: 'projects.get', result: 'DENIED', entity_type: 'project',
        project_id: 'b230b133-a144-48c3-b4eb-50a68b835b52', ip: '127.0.0.1', http_method: 'GET',
        http_path: '/api/projects/b230b133-a144-48c3-b4eb-50a68b835b52', status_code: 404,
        error_code: 'some_reason_code_nobody_has_seen_yet', details: { resource: '/api/projects/{projectId}', reason: 'foreign_object', required_role: 'ADMIN' },
      }],
      next_cursor: null,
    };
    renderPage();

    fireEvent.click(await screen.findByText('Access denied: project'));

    const drawer = await screen.findByTestId('user-activity-drawer');
    // код показывается как пришёл: интерфейс не угадывает ни имён классов, ни новых кодов причины
    expect(within(drawer).getByText('Error code').closest('tr')).toHaveTextContent('some_reason_code_nobody_has_seen_yet');
    // недостающая роль — строкой карточки; код причины отказа остаётся контекстом
    expect(within(drawer).queryByText('Reason')).toBeNull();
    expect(within(drawer).getByText('Required role').closest('tr')).toHaveTextContent('ADMIN');
    const context = drawer.querySelector('.activity-drawer-context');
    expect(context).toHaveTextContent('foreign_object');
    expect(context).not.toHaveTextContent('required_role');
    // шаблон маршрута остаётся в контексте: реальный путь уже показан строкой «Запрос»
    expect(context).toHaveTextContent('/api/projects/{projectId}');
  });

  it('shows the number of terminated sign-ins as a row of the card, not as raw context', async () => {
    page = {
      items: [{
        ...base, seq: 9, event_type: 'ADMIN_USER_CHANGED', category: 'admin', action: 'admin.users.update', entity_type: 'user', entity_title: 'bob',
        details: { enabled: { old: true, new: false }, sessions_terminated: 3 },
      }],
      next_cursor: null,
    };
    renderPage();

    fireEvent.click(await screen.findByText('Changed: user account'));

    const drawer = await screen.findByTestId('user-activity-drawer');
    expect(within(drawer).getByText('Sign-ins terminated').closest('tr')).toHaveTextContent('3');
    // разница поля остаётся разницей
    expect(within(drawer).getByText('enabled')).toBeInTheDocument();
    // всё, что событие сказало строками, из сырого контекста ушло — блока «Контекст» нет
    expect(drawer.querySelector('.activity-drawer-context')).toBeNull();
    expect(drawer).not.toHaveTextContent('sessions_terminated');
  });

  it('keeps the filters in the page address', async () => {
    renderPage();
    await screen.findByText('Events · 24 h');
    expect(locationSearch()).toBe('');

    fireEvent.change(screen.getByTestId('user-activity-search'), { target: { value: 'alice' } });
    await waitFor(() => expect(locationSearch()).toBe('?q=alice'));

    fireEvent.mouseDown(screen.getByTestId('user-activity-type-select').querySelector('.ant-select-selector')!);
    fireEvent.click(await screen.findByText('Access denied', { selector: '.ant-select-item-option-content' }));
    await waitFor(() => expect(locationSearch()).toBe('?types=ACCESS_DENIED&q=alice'));

    fireEvent.mouseDown(screen.getByTestId('user-activity-result-select').querySelector('.ant-select-selector')!);
    fireEvent.click(await screen.findByText('Denied', { selector: '.ant-select-item-option-content' }));
    await waitFor(() => expect(locationSearch()).toBe('?types=ACCESS_DENIED&q=alice&result=DENIED'));

    // у пресета «Последний час» граница — момент нажатия: в адресе она абсолютная, ссылка открывает тот же период
    fireEvent.click(screen.getByTestId('user-activity-preset-lastHour'));
    await waitFor(() => expect(locationSearch()).toMatch(/^\?from=\d{4}-\d{2}-\d{2}T\d{2}%3A\d{2}[^&]*&preset=lastHour$/));
    // пресет — только подсветка чипа, на сервер не уходит
    await waitFor(() => expect(journalCalls().at(-1)).toMatch(/^\/user-activity\?from=[^&]+&page=0$/));
    const from = locationSearch().split('from=')[1]!.split('&')[0]!;
    expect(journalCalls().at(-1)).toContain(`from=${from}`);

    fireEvent.click(screen.getByTestId('user-activity-toolbar-reset'));
    await waitFor(() => expect(locationSearch()).toBe(''));
  });

  it('opens a selection that came by a link with all of its filters', async () => {
    renderPage('/user-activity?types=LOGIN_FAILED&result=DENIED&q=mallory&user=mallory&project_id=b230b133&entity_type=team&entity_id=15c64ce4');

    await waitFor(() => expect(journalCalls().at(-1))
      .toBe('/user-activity?types=LOGIN_FAILED&q=mallory&result=DENIED&user=mallory&project_id=b230b133&entity_type=team&entity_id=15c64ce4&page=0'));
    // поля фильтров показывают состояние адреса (типы — выбранной меткой в запросе выше: в jsdom чипы множественного выбора не умещаются)
    expect(screen.getByTestId('user-activity-search')).toHaveValue('mallory');
    expect(screen.getByTestId('user-activity-result-select')).toHaveTextContent('Denied');

    // фильтры, у которых нет своего поля, видны в строке инструментов — и снимаются там же
    const card = screen.getByTestId('user-activity-table-card');
    expect(within(card).getByTestId('user-activity-scope-user')).toHaveTextContent('User: mallory');
    expect(within(card).getByTestId('user-activity-scope-entity')).toHaveTextContent('Entity: team 15c64ce4');
    expect(within(card).getByTestId('user-activity-scope-project')).toHaveTextContent('Project: b230b133');

    fireEvent.click(within(card).getByTestId('user-activity-scope-entity-close'));

    await waitFor(() => expect(journalCalls().at(-1)).not.toContain('entity_'));
    expect(locationSearch()).not.toContain('entity');
    expect(within(card).queryByTestId('user-activity-scope-entity')).toBeNull();
    expect(within(card).getByTestId('user-activity-scope-user')).toBeInTheDocument();
    // ссылка без фильтров поля и чипов не показывает
    fireEvent.click(screen.getByTestId('user-activity-toolbar-reset'));
    await waitFor(() => expect(locationSearch()).toBe(''));
    expect(within(card).queryByTestId('user-activity-scope-user')).toBeNull();
  });

  it('pages the journal like the runs list and keeps the page number in the address', async () => {
    // 121 строка выборки — три страницы по 50
    page = { items: events, total: 121, page: 0, size: 50 };
    renderPage();
    await waitFor(() => expect(journalCalls().at(-1)).toBe('/user-activity?page=0'));

    // пагинатор называет вторую страницу, сервер получает её с нуля; адрес меняется той же записью
    fireEvent.click(await screen.findByTitle('2'));
    await waitFor(() => expect(journalCalls().at(-1)).toBe('/user-activity?page=1'));
    await waitFor(() => expect(locationSearch()).toBe('?page=2'));
  });

  it('opens the history of the entity or of the project from the event card', async () => {
    page = {
      items: [{
        ...base, seq: 2, event_type: 'USER_MUTATION', category: 'user_mutation', action: 'runs.launch.create',
        entity_type: 'run', entity_id: '0b095e35-88dd-41fc-a667-a20e30fbe047', entity_title: 'nightly-main',
        project_id: '6b6fc84b-550c-4aa8-9a5d-efd21574db15',
      }],
      next_cursor: null,
    };
    renderPage();

    fireEvent.click(await screen.findByText('Created: run'));

    const drawer = await screen.findByTestId('user-activity-drawer');
    // настоящие ссылки: их можно открыть и в новой вкладке
    expect(within(drawer).getByTestId('user-activity-history-entity'))
      .toHaveAttribute('href', '/user-activity?entity_type=run&entity_id=0b095e35-88dd-41fc-a667-a20e30fbe047');
    expect(within(drawer).getByTestId('user-activity-history-project'))
      .toHaveAttribute('href', '/user-activity?project_id=6b6fc84b-550c-4aa8-9a5d-efd21574db15');

    fireEvent.click(within(drawer).getByTestId('user-activity-history-project'));

    // карточка закрыта, журнал показывает выборку по проекту — фильтр виден в адресе и в строке инструментов
    await waitFor(() => expect(journalCalls().at(-1)).toBe('/user-activity?project_id=6b6fc84b-550c-4aa8-9a5d-efd21574db15&page=0'));
    expect(locationSearch()).toBe('?project_id=6b6fc84b-550c-4aa8-9a5d-efd21574db15');
    expect(screen.queryByTestId('user-activity-drawer')).toBeNull();
    expect(screen.getByTestId('user-activity-scope-project')).toHaveTextContent('Project: 6b6fc84b');
  });

  it('offers no history link from the card of an event that has no object', async () => {
    page = { items: [{ ...base, seq: 8, event_type: 'EXPORT', category: 'export', action: 'user_activity.export.csv', entity_type: 'user_activity', details: { rows: 4 } }], next_cursor: null };
    renderPage();

    fireEvent.click(await screen.findByText('Journal exported to CSV (4 rows)'));

    const drawer = await screen.findByTestId('user-activity-drawer');
    expect(within(drawer).queryByTestId('user-activity-history-entity')).toBeNull();
    expect(within(drawer).queryByTestId('user-activity-history-project')).toBeNull();
    expect(within(drawer).queryByText('Open in the journal')).toBeNull();
  });

  it('lets an administrator switch the recording of views right on the journal page', async () => {
    currentUser = admin;
    summaryData = {
      ...summary, disabled_categories: ['user_view'],
      categories: [{ key: 'user_view', enabled: false, retention_days: 365, capture_available: true }],
    };
    requestMock.mockImplementation(async (path: string, options?: { method?: string }) => {
      if (options?.method === 'PATCH') {
        summaryData = { ...summaryData, disabled_categories: [], categories: [{ key: 'user_view', enabled: true, retention_days: 365 }] };
        return { key: 'user_view', enabled: true, retention_days: 365 };
      }
      return path === '/user-activity/summary' ? summaryData : page;
    });
    renderPage();

    const control = await screen.findByTestId('user-activity-views-switch');
    expect(screen.getByText('Show views')).toBeInTheDocument();
    expect(control).toHaveAttribute('aria-checked', 'false');
    // переключатель — в строке инструментов журнала, рядом с действиями над списком
    expect(screen.getByTestId('user-activity-table-card')).toContainElement(control);
    // пока просмотры выключены, страница говорит об этом
    expect(screen.getByTestId('user-activity-disabled-alert')).toHaveTextContent('Disabled type: Views');

    fireEvent.click(control);

    await waitFor(() => expect(requestMock).toHaveBeenCalledWith('/settings/user-activity/user_view', { method: 'PATCH', body: { enabled: true } }));
    // то же API и то же состояние, что в разделе настроек журнала: страница перечитывает сводку
    await waitFor(() => expect(screen.queryByTestId('user-activity-disabled-alert')).toBeNull());
    expect(screen.getByTestId('user-activity-views-switch')).toHaveAttribute('aria-checked', 'true');
  });

  it('keeps the switch where the server has it when it refuses the change, and says so', async () => {
    currentUser = admin;
    const errorSpy = vi.spyOn(message, 'errorFrom').mockImplementation(() => undefined);
    summaryData = { ...summary, categories: [{ key: 'user_view', enabled: true, retention_days: 365 }] };
    requestMock.mockImplementation(async (path: string, options?: { method?: string }) => {
      if (options?.method === 'PATCH') throw new Error('400');
      return path === '/user-activity/summary' ? summaryData : page;
    });
    renderPage();

    fireEvent.click(await screen.findByTestId('user-activity-views-switch'));

    await waitFor(() => expect(errorSpy).toHaveBeenCalled());
    expect(screen.getByTestId('user-activity-views-switch')).toHaveAttribute('aria-checked', 'true');
    errorSpy.mockRestore();
  });

  it('does not offer to switch off a view type that the policy made mandatory', async () => {
    // переключатель записи просмотров — у того, кто управляет учётными записями
    currentUser = admin;
    summaryData = { ...summary, disabled_categories: [], categories: [{ key: 'user_view', enabled: true, retention_days: 365, mandatory: true }] };
    renderPage();

    const control = await screen.findByTestId('user-activity-views-switch');
    expect(control).toHaveAttribute('aria-checked', 'true');
    expect(control).toBeDisabled();
  });

  it('does not offer the switch while the state of the type is unknown', async () => {
    currentUser = admin;
    let resolveSummary: (value: UserActivitySummary) => void = () => undefined;
    requestMock.mockImplementation((path: string) => (path === '/user-activity/summary'
      ? new Promise<UserActivitySummary>((resolve) => { resolveSummary = resolve; })
      : Promise.resolve(page)));
    renderPage();

    expect(screen.getByTestId('user-activity-views-switch')).toBeDisabled();

    await act(async () => { resolveSummary({ ...summary, categories: [{ key: 'user_view', enabled: false, retention_days: 365 }] }); });
    expect(screen.getByTestId('user-activity-views-switch')).toBeEnabled();
  });

  it('tells a non-manager that views are off and who can switch them on, instead of offering the switch', async () => {
    currentUser = { username: 'audit', roles: ['AUDITOR'], permissions: { user_activity_view: true } };
    renderPage();

    const alert = await screen.findByTestId('user-activity-disabled-alert');
    expect(alert).toHaveTextContent('Disabled type: Views');
    expect(alert).toHaveTextContent('Views are not being journaled. An administrator can switch them on in the journal settings.');
    expect(within(alert).queryByText('Open settings')).toBeNull();
    expect(screen.queryByTestId('user-activity-views-switch')).toBeNull();
  });

  it('opens the event card from the keyboard: the caption of a row is a button that answers to Enter and Space', async () => {
    const user = userEvent.setup();
    renderPage();
    await screen.findAllByTestId('user-activity-row');
    const open = within(rowWith('Sign-in attempt for «mallory»')).getByRole('button', { name: 'Sign-in attempt for «mallory»' });
    expect(open).toHaveAttribute('type', 'button');

    open.focus();
    await user.keyboard('{Enter}');

    expect(await screen.findByTestId('user-activity-drawer')).toHaveTextContent('Sign-in attempt for «mallory»');
    fireEvent.click(document.querySelector('.ant-drawer-close') as HTMLElement);
    await waitFor(() => expect(screen.queryByTestId('user-activity-drawer')).toBeNull());

    open.focus();
    await user.keyboard(' ');

    expect(await screen.findByTestId('user-activity-drawer')).toHaveTextContent('Sign-in attempt for «mallory»');
    // клик по подписи не открывает карточку дважды через обработчик строки
    fireEvent.click(open);
    expect(screen.getAllByTestId('user-activity-drawer')).toHaveLength(1);
  });

  it('offers the quick filters as toggle buttons whose pressed state is named', async () => {
    const user = userEvent.setup();
    renderPage();
    await screen.findAllByTestId('user-activity-row');
    const failed = screen.getByTestId('user-activity-preset-failedLogins');

    // быстрые фильтры — настоящие кнопки: на них можно попасть табуляцией и нажать Enter или пробел
    expect(failed.tagName).toBe('BUTTON');
    expect(failed).toHaveAttribute('aria-pressed', 'false');
    failed.focus();
    await user.keyboard('{Enter}');
    await waitFor(() => expect(journalCalls().at(-1)).toContain('types=LOGIN_FAILED'));
    expect(screen.getByTestId('user-activity-preset-failedLogins')).toHaveAttribute('aria-pressed', 'true');

    await user.keyboard(' ');
    await waitFor(() => expect(journalCalls().at(-1)).toBe('/user-activity?page=0'));
    expect(screen.getByTestId('user-activity-preset-failedLogins')).toHaveAttribute('aria-pressed', 'false');
  });

  it('names the search field and the mark of a type that is not recorded for a screen reader', async () => {
    renderPage();
    await screen.findByText('Events · 24 h');

    // поле поиска названо не только заполнителем; заполнитель и подсказка говорят, что можно вставить идентификатор
    const search = screen.getByRole('textbox', { name: 'Search the journal' });
    expect(search).toHaveAttribute('placeholder', 'User, entity, IP, id');
    expect(search).toHaveAttribute('title', 'Paste a whole identifier to find every event that names it: run, project, flow, gate, schedule, conversation or team');
    // знак «✕» у выключенного типа читается словами
    fireEvent.mouseDown(screen.getByTestId('user-activity-type-select').querySelector('.ant-select-selector')!);
    expect(within(await typeOption('View · ✕')).getByRole('img', { name: 'not recorded' })).toHaveTextContent('✕');
  });

  it('explains on keyboard focus why the views switch is locked', async () => {
    currentUser = admin;
    summaryData = { ...summary, disabled_categories: [], categories: [{ key: 'user_view', enabled: true, retention_days: 365, mandatory: true }] };
    renderPage();
    const control = await screen.findByTestId('user-activity-views-switch');

    // заблокированный переключатель: причина — в подсказке, которая открывается и без мыши
    fireEvent.focus(control);
    expect(await screen.findByText('Mandatory type: it cannot be switched off.')).toBeInTheDocument();
  });

  it('keeps the last summary values and says that a refresh failed instead of blanking the cards', async () => {
    let failSummary = false;
    requestMock.mockImplementation((path: string) => {
      if (path === '/user-activity/summary') {
        return failSummary ? Promise.reject(new Error('500')) : Promise.resolve({ ...summary, pending_writes: 2 });
      }
      return Promise.resolve(page);
    });
    renderPage();

    expect(await screen.findByTestId('user-activity-pending-alert')).toHaveTextContent('2 events are waiting for the store');
    expect(screen.getByText('1284')).toBeInTheDocument();
    // кнопка обновления нажимается после первой страницы: пока список грузится, она занята
    await screen.findAllByTestId('user-activity-row');

    failSummary = true;
    fireEvent.click(screen.getByText('Refresh'));

    const alert = await screen.findByTestId('user-activity-summary-alert');
    expect(alert).toHaveTextContent('The summary could not be refreshed');
    expect(alert).toHaveTextContent('The cards show the values received before the failure.');
    // прежние значения на месте, баннер о ждущих событиях не пропадает
    expect(screen.getByText('1284')).toBeInTheDocument();
    expect(screen.getByTestId('user-activity-pending-alert')).toHaveTextContent('2 events are waiting for the store');
    expect(screen.getByText('Retried').closest('.requests-summary-card')).toHaveTextContent('3');

    failSummary = false;
    fireEvent.click(within(alert).getByText('Retry'));

    await waitFor(() => expect(screen.queryByTestId('user-activity-summary-alert')).toBeNull());
  });

  it('says that the summary is unavailable when it never loaded, with dashes in the cards', async () => {
    requestMock.mockImplementation((path: string) => (path === '/user-activity/summary' ? Promise.reject(new Error('500')) : Promise.resolve(page)));
    renderPage();

    const alert = await screen.findByTestId('user-activity-summary-alert');
    expect(alert).toHaveTextContent('The summary could not be refreshed');
    expect(within(alert).queryByText('The cards show the values received before the failure.')).toBeNull();
    expect(screen.getByText('Retried').closest('.requests-summary-card')).toHaveTextContent('—');
  });

  it('does not say that there are no events under the error banner when the list failed to load', async () => {
    let failList = true;
    let list: ActivityPage = { items: [], next_cursor: null };
    requestMock.mockImplementation((path: string) => {
      if (path === '/user-activity/summary') return Promise.resolve(summary);
      return failList ? Promise.reject(new Error('500')) : Promise.resolve(list);
    });
    renderPage('/user-activity?types=LOGIN');

    // первое чтение не удалось: «Событий нет за период» и сброс фильтров говорили бы о пустой выборке — а она не прочитана
    await screen.findByText('Failed to load the activity journal');
    await waitFor(() => expect(screen.getByText('The rows are not loaded')).toBeInTheDocument());
    expect(screen.queryByTestId('user-activity-empty')).toBeNull();
    expect(screen.queryByTestId('user-activity-reset-filters')).toBeNull();
    expect(screen.queryByText('No events in this period')).toBeNull();

    // строки прочитаны, затем обновление не удалось: строки остаются на месте, а не исчезают под баннером
    list = page;
    failList = false;
    fireEvent.click(screen.getByText('Retry'));
    expect(await screen.findAllByTestId('user-activity-row')).toHaveLength(3);
    failList = true;
    fireEvent.click(screen.getByText('Refresh'));

    await screen.findByText('Failed to load the activity journal');
    expect(screen.getAllByTestId('user-activity-row')).toHaveLength(3);
    expect(screen.queryByText('The rows are not loaded')).toBeNull();
    expect(screen.queryByTestId('user-activity-empty')).toBeNull();

    // повтор прочёл пустую выборку — теперь пустое состояние на месте
    page = { items: [], next_cursor: null };
    list = page;
    failList = false;
    fireEvent.click(screen.getByText('Retry'));

    const empty = await screen.findByTestId('user-activity-empty');
    expect(empty).toHaveTextContent('No events in this period');
    expect(within(empty).getByTestId('user-activity-reset-filters')).toBeInTheDocument();
  });

  it('shows the waiting banner from the writer counters while the table of the journal cannot be read', async () => {
    // переключатель записи просмотров — у того, кто управляет учётными записями
    currentUser = admin;
    // деградировавшая сводка — ответ 200 ровно в таком виде, пока таблица журнала не читается
    summaryData = {
      counts_available: false, failed_writes: 0, lost_writes: 0, dropped_writes: 1, pending_writes: 3, categories: [],
    } as unknown as UserActivitySummary;
    renderPage();

    const banner = await screen.findByTestId('user-activity-pending-alert');
    expect(banner).toHaveTextContent('3 events are waiting for the store');
    // сводка прочлась — красного баннера о её сбое нет; непрочитанные числа — прочерки, а не нули
    expect(screen.queryByTestId('user-activity-summary-alert')).toBeNull();
    for (const label of ['Events · 24 h', 'Failed logins · 24 h', 'Disabled types']) {
      expect(within(screen.getByText(label).closest<HTMLElement>('.requests-summary-card')!).getByText('—'), label).toBeInTheDocument();
    }
    // счётчики писателя прочитаны: потерянных и ждущих повтора — ноль, и это известно, а не предположено
    expect(screen.getByText('Lost').closest('.requests-summary-card')).toHaveTextContent('0');
    expect(screen.getByText('Retried').closest('.requests-summary-card')).toHaveTextContent('0');
    // не записанное событие названо и тогда, когда таблица журнала не читается
    expect(screen.getByText('Not recorded').closest('.requests-summary-card')).toHaveTextContent('1');
    // пустой список типов — не «просмотры выключены»: состояние типа неизвестно, переключатель не обещает ничего
    expect(screen.queryByTestId('user-activity-disabled-alert')).toBeNull();
    expect(screen.getByTestId('user-activity-views-switch')).toBeDisabled();
  });

  it('does not take numbers that arrive with counts_available false for read counts', async () => {
    summaryData = {
      counts_available: false, total_24h: 0, failed_logins_24h: 0, disabled_categories: ['user_view'],
      failed_writes: 0, lost_writes: 0, pending_writes: 0, categories: [],
    } as unknown as UserActivitySummary;
    renderPage();

    // флаг важнее полей: нули с флагом «неизвестно» остаются прочерками
    await waitFor(() => expect(screen.getByText('Events · 24 h').closest('.requests-summary-card')).toHaveTextContent('—'));
    await screen.findAllByTestId('user-activity-row');
    expect(screen.getByText('Disabled types').closest('.requests-summary-card')).toHaveTextContent('—');
    expect(screen.getByText('Events · 24 h').closest('.requests-summary-card')).toHaveTextContent('—');
    expect(screen.queryByTestId('user-activity-disabled-alert')).toBeNull();
    expect(screen.queryByTestId('user-activity-pending-alert')).toBeNull();
  });

  it('shows the usual summary when counts are available', async () => {
    summaryData = { ...summary, counts_available: true, lost_writes: 0 };
    renderPage();

    expect(await screen.findByText('1284')).toBeInTheDocument();
    expect(screen.getByText('Disabled types').closest('.requests-summary-card')).toHaveTextContent('1');
  });

  it('names the lost events in the banner when nothing is waiting for the store', async () => {
    summaryData = { pending_writes: 0, lost_writes: 2 } as unknown as UserActivitySummary;
    renderPage();

    // «0 событий ждут хранилища» не показывается: потерянное названо потерянным
    const banner = await screen.findByTestId('user-activity-pending-alert');
    expect(within(banner).getByText('2 events lost — the store did not accept them')).toBeInTheDocument();
    expect(banner).not.toHaveTextContent('0 events');
    expect(screen.getByText('Lost').closest('.requests-summary-card')).toHaveTextContent('2');
  });

  it('names the lost events in the banner in Russian', async () => {
    await i18n.changeLanguage('ru');
    summaryData = { pending_writes: 0, lost_writes: 2 } as unknown as UserActivitySummary;
    renderPage();

    expect(await screen.findByTestId('user-activity-pending-alert')).toHaveTextContent('2 события потеряны — хранилище их не приняло');
  });

  it('names the limit of the export in the hint of its button', async () => {
    renderPage();
    await screen.findByText('Events · 24 h');

    fireEvent.mouseEnter(screen.getByTestId('user-activity-export-csv'));

    expect(await screen.findByText('At most 10,000 rows — the limit of the export on the server')).toBeInTheDocument();
  });

  it('shows a dash, not zero, in every card while the summary is unknown — the disabled types included', async () => {
    let resolveSummary: (value: UserActivitySummary) => void = () => undefined;
    requestMock.mockImplementation((path: string) => (path === '/user-activity/summary'
      ? new Promise<UserActivitySummary>((resolve) => { resolveSummary = resolve; })
      : Promise.resolve(page)));
    renderPage();
    await screen.findAllByTestId('user-activity-row');

    // «0» у выключенных типов говорил бы, что журнал пишется целиком, — а это ещё не известно
    for (const label of ['Events · 24 h', 'Failed logins · 24 h', 'Retried', 'Lost', 'Not recorded', 'Disabled types']) {
      expect(within(screen.getByText(label).closest<HTMLElement>('.requests-summary-card')!).getByText('—'), label).toBeInTheDocument();
    }

    await act(async () => { resolveSummary({ ...summary, disabled_categories: ['user_view', 'assistant'] }); });
    expect(screen.getByText('Disabled types').closest('.requests-summary-card')).toHaveTextContent('2');
  });

  it('keeps the number of disabled types on its card when the summary failed to refresh', async () => {
    let failSummary = false;
    requestMock.mockImplementation((path: string) => {
      if (path === '/user-activity/summary') {
        return failSummary ? Promise.reject(new Error('500')) : Promise.resolve({ ...summary, disabled_categories: ['user_view'] });
      }
      return Promise.resolve(page);
    });
    renderPage();
    const card = (): HTMLElement => (screen.getByText('Disabled types').closest('.requests-summary-card') as HTMLElement);
    expect(await screen.findByText('Disabled types')).toBeInTheDocument();
    expect(card()).toHaveTextContent('1');

    // сводка не перечиталась: карточка держит прежнее значение, а не «—»
    await screen.findAllByTestId('user-activity-row');
    failSummary = true;
    fireEvent.click(screen.getByText('Refresh'));
    await screen.findByTestId('user-activity-summary-alert');
    expect(card()).toHaveTextContent('1');
  });

  it('renders a row that arrives without a result as a plain row', async () => {
    // сервер прислал строку без результата: строка остаётся на месте, тона результата у неё нет
    const { result: _result, ...withoutResult } = events[0]!;
    page = { items: [{ ...withoutResult } as unknown as UserActivityEvent, ...events.slice(1)] };

    renderPage();
    const rows = await screen.findAllByTestId('user-activity-row');
    expect(rows).toHaveLength(3);

    expect(within(rows[0]!).getByText('Sign-in attempt for «mallory»')).toBeInTheDocument();
    expect(rows[0]).toHaveClass('activity-row');
    expect([...rows[0]!.classList].filter((name) => name.startsWith('activity-row-'))).toEqual([]);
    // остальные строки раскрашены по результату, как прежде
    expect(rows[2]).toHaveClass('activity-row-success');
  });

  describe('event card', () => {
    it('keeps the list row in the card while the card is being read', async () => {
      renderPage();
      fireEvent.click(await screen.findByText('Sign-in attempt for «mallory»'));

      const drawer = await screen.findByTestId('user-activity-drawer');
      expect(within(drawer).getByTestId('user-activity-drawer-loading')).toHaveTextContent('Loading the event card');
      expect(within(drawer).queryByText('Error code')).toBeNull();
    });

    it('reads the card by the row number and shows it instead of the list row, once per opened row', async () => {
      // карточка с сервера отличается от строки списка: у неё есть код ошибки и поле, которого в строке нет
      cardMock.mockResolvedValue({
        ...events[0]!, error_code: 'card_code', details: { attempted_username: 'mallory', card_only: 'from-server' },
      });
      renderPage();
      fireEvent.click(await screen.findByText('Sign-in attempt for «mallory»'));

      const drawer = await screen.findByTestId('user-activity-drawer');
      await waitFor(() => expect(drawer).toHaveTextContent('from-server'));
      expect(within(drawer).getByText('Error code').closest('tr')).toHaveTextContent('card_code');
      expect(screen.queryByTestId('user-activity-drawer-loading')).toBeNull();
      // по номеру строки — и один раз: перерисовка страницы карточку не перечитывает
      expect(cardMock).toHaveBeenCalledTimes(1);
      expect(cardMock.mock.calls[0]![0]).toBe(3);
      fireEvent.change(screen.getByTestId('user-activity-search'), { target: { value: 'alice' } });
      await waitFor(() => expect(journalCalls().at(-1)).toContain('q=alice'));
      expect(cardMock).toHaveBeenCalledTimes(1);
    });

    it('says the event is not found instead of showing the row, when the server has no such row', async () => {
      cardMock.mockRejectedValue(new ApiRequestError('not_found: no such row', 'not_found', [], 404));
      renderPage();
      fireEvent.click(await screen.findByText('Sign-in attempt for «mallory»'));

      expect(await screen.findByTestId('user-activity-drawer-missing'))
        .toHaveTextContent('The event is not found: it was deleted or the journal was purged. Refresh the list.');
      // устаревшая строка списка не выдаёт себя за карточку
      expect(screen.queryByTestId('user-activity-drawer')).toBeNull();
      expect(screen.queryByTestId('user-activity-drawer-retry')).toBeNull();
    });

    it('offers a retry when the card cannot be read, and shows the card once the retry succeeds', async () => {
      cardMock
        .mockRejectedValueOnce(new ApiRequestError('internal: store is unavailable', 'internal', [], 500))
        .mockResolvedValueOnce({ ...events[0]!, error_code: 'after_retry' });
      renderPage();
      fireEvent.click(await screen.findByText('Sign-in attempt for «mallory»'));

      const failed = await screen.findByTestId('user-activity-drawer-failed');
      expect(failed).toHaveTextContent('Failed to load the event card');
      // строка списка остаётся под объяснением о сбое
      expect(within(screen.getByTestId('user-activity-drawer')).getByText('Sign-in attempt for «mallory»')).toBeInTheDocument();

      fireEvent.click(within(failed).getByTestId('user-activity-drawer-retry'));

      await waitFor(() => expect(screen.getByTestId('user-activity-drawer')).toHaveTextContent('after_retry'));
      expect(screen.queryByTestId('user-activity-drawer-failed')).toBeNull();
      expect(cardMock).toHaveBeenCalledTimes(2);
    });
  });

  describe('filter by user', () => {
    function userSelect(): HTMLElement {
      return screen.getByTestId('user-activity-user-select');
    }

    it('suggests the recorded users after a pause in typing and filters the journal by the user id', async () => {
      actorsMock.mockResolvedValue([{ user_id: 'u-42', username_snapshot: 'Alice' }]);
      renderPage();
      await screen.findByText('Events · 24 h');

      fireEvent.mouseDown(userSelect().querySelector('.ant-select-selector')!);
      fireEvent.change(userSelect().querySelector('input')!, { target: { value: 'Al' } });
      fireEvent.change(userSelect().querySelector('input')!, { target: { value: 'Ali' } });
      // буквы набраны подряд: один запрос — по последнему тексту
      const option = await typeOption('Alice (u-42)');
      expect(actorsMock).toHaveBeenCalledTimes(1);
      expect(actorsMock.mock.calls[0]![0]).toBe('Ali');

      fireEvent.click(option);
      await waitFor(() => expect(journalCalls().at(-1)).toContain('user=u-42'));
      expect(locationSearch()).toContain('user=u-42');
      expect(screen.getByTestId('user-activity-scope-user')).toHaveTextContent('User: u-42');
    });

    it('asks the server for nothing while fewer than two characters are typed, even after the filter was focused', async () => {
      renderPage();
      await screen.findByText('Events · 24 h');

      // фильтр получили фокусом с пустым вводом: один запрос — недавние субъекты, с пустым поиском
      fireEvent.focus(userSelect().querySelector('input')!);
      await act(async () => { await new Promise((resolve) => setTimeout(resolve, 450)); });
      expect(actorsMock).toHaveBeenCalledTimes(1);
      expect(actorsMock.mock.calls[0]![0]).toBe('');

      fireEvent.change(userSelect().querySelector('input')!, { target: { value: 'a' } });
      // дольше паузы подсказок (300 мс)
      await act(async () => { await new Promise((resolve) => setTimeout(resolve, 450)); });

      expect(actorsMock).toHaveBeenCalledTimes(1);
    });

    it('offers the recent users when the filter is focused with an empty query, after the same pause', async () => {
      actorsMock.mockResolvedValue([{ user_id: 'u-7', username_snapshot: 'Recent' }]);
      renderPage();
      await screen.findByText('Events · 24 h');

      // до фокуса пустой ввод — не запрос
      await act(async () => { await new Promise((resolve) => setTimeout(resolve, 450)); });
      expect(actorsMock).not.toHaveBeenCalled();
      fireEvent.mouseDown(userSelect().querySelector('.ant-select-selector')!);
      fireEvent.focus(userSelect().querySelector('input')!);
      // раньше паузы подсказок (300 мс) запроса нет
      await act(async () => { await new Promise((resolve) => setTimeout(resolve, 150)); });
      expect(actorsMock).not.toHaveBeenCalled();

      const option = await typeOption('Recent (u-7)');
      expect(actorsMock).toHaveBeenCalledTimes(1);
      expect(actorsMock.mock.calls[0]![0]).toBe('');

      fireEvent.click(option);
      await waitFor(() => expect(journalCalls().at(-1)).toContain('user=u-7'));
    });
  });

  describe('journal without context', () => {
    it('reads no card from the server for a reader without context, however the row came', async () => {
      // строка пришла с номером или без: тому, кто видит только факт записи, карточка с сервера ничего не добавит
      currentUser = admin;
      page = { items: contextEvents, total: 3, masked: true };
      renderPage();

      fireEvent.click((await screen.findAllByTestId('user-activity-row'))[0]!);
      const drawer = await screen.findByTestId('user-activity-drawer');
      expect(within(drawer).getByText('User').closest('tr')).toHaveTextContent('Hidden');
      expect(cardMock).not.toHaveBeenCalled();
      expect(screen.queryByTestId('user-activity-drawer-loading')).toBeNull();
      // поиск субъектов закрыт вместе с контекстом: поля с подсказками нет
      expect(screen.queryByTestId('user-activity-user-select')).toBeNull();
      expect(actorsMock).not.toHaveBeenCalled();
    });
    it('shows an administrator who is not an auditor only the fact of an event, whatever the row carries', async () => {
      // роль известна до ответа сервера: контекст не показывается, даже если строка пришла с ним целиком
      currentUser = admin;
      page = { items: contextEvents, total: 3, page: 0, size: 50, masked: true };
      renderPage();

      const rows = await screen.findAllByTestId('user-activity-row');
      expect(rows).toHaveLength(3);
      // страница говорит у самой таблицы, что в ней видно и кто видит остальное
      expect(screen.getByTestId('user-activity-masked-alert')).toHaveTextContent(MASKED_BANNER);
      // свободный поиск сервер закрыл — поля нет
      expect(screen.queryByTestId('user-activity-search')).toBeNull();
      expect(screen.queryByRole('textbox', { name: 'Search the journal' })).toBeNull();
      const header = document.querySelector('.activity-controls') as HTMLElement;
      expect(within(header).queryByTestId('user-activity-search')).toBeNull();
      // фильтры о самом событии остаются
      expect(within(header).getByTestId('user-activity-type-select')).toBeInTheDocument();
      expect(within(header).getByTestId('user-activity-result-select')).toBeInTheDocument();
      // «Кто» и «IP» — «Скрыто»: пустая ячейка читалась бы как системное событие, прочерк — как отсутствие адреса
      for (const row of rows) {
        expect(within(row).getAllByText('Hidden')).toHaveLength(2);
        expect(within(row).queryByText('—')).toBeNull();
      }
      expect(screen.getByText('IP', { selector: 'th' })).toBeInTheDocument();
      // подпись — название типа события: во фразе о событии остались бы пустые имена
      expect(rows.map((row) => within(row).getByTestId('user-activity-event-open').textContent))
        .toEqual(['Login failed', 'Journal purge', 'Admin · Accounts']);
      // технический код действия — факт записи: остаётся под подписью
      expect(within(rows[0]!).getByText('auth.login')).toBeInTheDocument();
      // ни имён, ни адресов, ни названий и идентификаторов сущностей
      const table = screen.getByTestId('user-activity-table');
      for (const hidden of [
        'Alice', 'mallory', 'svc-report', 'nightly-main', '203.0.113.42', '203.0.113.12',
        '00000001', 'b230b133', 'Sign-in attempt', 'Journal purged', 'Changed: user account',
      ]) {
        expect(table, hidden).not.toHaveTextContent(hidden);
      }

      fireEvent.click(rows[0]!);

      const drawer = await screen.findByTestId('user-activity-drawer');
      // заголовок — тип события; «Кто» и «IP» — «Скрыто»; время — факт записи
      expect(drawer.querySelector('.activity-drawer-title')).toHaveTextContent('Login failed');
      expect(within(drawer).getByText('User').closest('tr')).toHaveTextContent('Hidden');
      expect(within(drawer).getByText('IP / User-Agent').closest('tr')).toHaveTextContent('Hidden');
      expect(within(drawer).getByText('22.11.2026 12:41:07 UTC')).toBeInTheDocument();
      // то же объяснение, что над таблицей
      expect(within(drawer).getByTestId('user-activity-drawer-masked-alert')).toHaveTextContent(MASKED_BANNER);
      // ни контекста, ни данных, ни ссылок на историю: выборка по сущности и проекту этому читателю закрыта
      for (const absent of [
        'Entity', 'Project', 'Sign-in method', 'Session', 'Request', 'Source node', 'Request ID',
        'What changed', 'Open in the journal',
      ]) {
        expect(within(drawer).queryByText(absent), absent).toBeNull();
      }
      expect(within(drawer).queryByTestId('user-activity-history-entity')).toBeNull();
      expect(within(drawer).queryByTestId('user-activity-history-project')).toBeNull();
      expect(drawer.querySelector('.activity-drawer-context')).toBeNull();
      expect(drawer.querySelector('.activity-diff')).toBeNull();
      // код ошибки в факт записи не входит — строки «Код ошибки» у карточки нет, что бы ни несла строка
      expect(within(drawer).queryByText('Error code')).toBeNull();
      for (const hidden of ['Alice', 'mallory', '203.0.113.42', '3d5b1a20', 'hgsdlc-7f9c6-x2lqb', '/api/auth/login', 'Mozilla/5.0']) {
        expect(drawer, hidden).not.toHaveTextContent(hidden);
      }
    });

    it('trusts the server: a masked page shows the auditor the journal without context', async () => {
      // роль ещё говорит «аудитор», а страница пришла без контекста: правду о режиме говорит сервер
      currentUser = auditor;
      page = { items: maskedEvents, total: 3, page: 0, size: 50, masked: true };
      renderPage();

      const rows = await screen.findAllByTestId('user-activity-row');
      expect(screen.getByTestId('user-activity-masked-alert')).toHaveTextContent(MASKED_BANNER);
      expect(screen.queryByTestId('user-activity-search')).toBeNull();
      for (const row of rows) {
        expect(within(row).getAllByText('Hidden')).toHaveLength(2);
      }

      // строка без контекста несёт только факт записи: у карточки нет данных события
      fireEvent.click(rows[1]!);
      const purge = await screen.findByTestId('user-activity-drawer');
      expect(within(purge).getByTestId('user-activity-drawer-masked-alert')).toHaveTextContent(MASKED_BANNER);
      expect(purge.querySelector('.activity-drawer-title')).toHaveTextContent('Journal purge');

      fireEvent.click(document.querySelector('.ant-drawer-close') as HTMLElement);

      fireEvent.click(rows[0]!);
      const failed = await screen.findByTestId('user-activity-drawer');
      expect(failed.querySelector('.activity-drawer-title')).toHaveTextContent('Login failed');
      expect(within(failed).queryByText('Error code')).toBeNull();
    });

    it('drops the context filters of a link for an administrator who is not an auditor before the first request', async () => {
      currentUser = admin;
      // ссылка, переданная аудитором: поиск, пользователь, проект и сущность — с ними сервер ответил бы 403
      renderPage('/user-activity?types=LOGIN_FAILED&result=DENIED&q=mallory&user=mallory&project_id=b230b133&entity_type=team&entity_id=15c64ce4');

      await waitFor(() => expect(journalCalls().at(-1)).toBe('/user-activity?types=LOGIN_FAILED&result=DENIED&page=0'));
      // ни один запрос не ушёл с фильтром контекста
      expect(journalCalls().filter(hasContextFilter)).toEqual([]);
      expect(screen.getByTestId('user-activity-masked-alert')).toBeInTheDocument();
      // поиска и чипов ссылки нет; фильтры самого события читателю видны
      expect(screen.queryByTestId('user-activity-search')).toBeNull();
      expect(screen.queryByTestId('user-activity-scope-filters')).toBeNull();
      expect(screen.queryByTestId('user-activity-scope-user')).toBeNull();
      expect(screen.queryByTestId('user-activity-scope-entity')).toBeNull();
      expect(screen.queryByTestId('user-activity-scope-project')).toBeNull();
      expect(screen.getByTestId('user-activity-result-select')).toHaveTextContent('Denied');
      // из адреса фильтры контекста ушли — заменой, а не записью в истории
      expect(locationSearch()).toBe('?types=LOGIN_FAILED&result=DENIED');

      // фильтры о самом событии по-прежнему меняют выборку
      fireEvent.mouseDown(screen.getByTestId('user-activity-result-select').querySelector('.ant-select-selector')!);
      fireEvent.click(await screen.findByText('Success', { selector: '.ant-select-item-option-content' }));

      await waitFor(() => expect(journalCalls().at(-1)).toBe('/user-activity?types=LOGIN_FAILED&result=SUCCESS&page=0'));
      expect(journalCalls().filter(hasContextFilter)).toEqual([]);
      expect(locationSearch()).toBe('?types=LOGIN_FAILED&result=SUCCESS');
    });

    it('names the hidden values and the reason in Russian', async () => {
      await i18n.changeLanguage('ru');
      currentUser = admin;
      page = { items: maskedEvents, masked: true };
      renderPage();

      const rows = await screen.findAllByTestId('user-activity-row');
      expect(screen.getByTestId('user-activity-masked-alert')).toHaveTextContent(
        'Вы видите только факт записи событий. Кто и над чем действовал, что изменилось и откуда — видит только аудитор.',
      );
      for (const row of rows) {
        expect(within(row).getAllByText('Скрыто')).toHaveLength(2);
      }
      expect(within(rows[0]!).getByTestId('user-activity-event-open')).toHaveTextContent('Вход не выполнен');

      fireEvent.click(rows[0]!);

      const drawer = await screen.findByTestId('user-activity-drawer');
      expect(within(drawer).getByText('Пользователь').closest('tr')).toHaveTextContent('Скрыто');
      expect(within(drawer).getByTestId('user-activity-drawer-masked-alert'))
        .toHaveTextContent('Вы видите только факт записи событий.');
    });

    it('says the exported file has no context and data, and sends no filter of the context with it', async () => {
      currentUser = admin;
      const success = vi.spyOn(message, 'success').mockImplementation(() => undefined);
      vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => undefined);
      Object.defineProperty(window.URL, 'createObjectURL', { value: vi.fn(() => 'blob:journal'), configurable: true });
      Object.defineProperty(window.URL, 'revokeObjectURL', { value: vi.fn(), configurable: true });
      // сервер отдал файл со столбцами [masked] и сказал об этом заголовком
      responseMock.mockResolvedValue(csvResponse({ 'X-Export-Rows': '3', 'X-Export-Truncated': 'false', 'X-Export-Masked': 'true' }));
      renderPage('/user-activity?q=mallory&user=mallory&types=LOGIN_FAILED');
      await screen.findAllByTestId('user-activity-row');

      fireEvent.click(screen.getByTestId('user-activity-export-csv'));

      // файл скачан, но сообщение не выдаёт его за выгрузку с контекстом и данными
      await waitFor(() => expect(success).toHaveBeenCalledWith('Journal exported to CSV without context and data'));
      expect(success).not.toHaveBeenCalledWith('Journal exported to CSV');
      expect(responseMock).toHaveBeenCalledWith('/user-activity/export?types=LOGIN_FAILED');
    });
  });
});
