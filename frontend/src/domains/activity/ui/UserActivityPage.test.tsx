import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { apiRequest, i18n } from '@shared/index';
import { UserActivityPage } from './UserActivityPage';
import type { ActivityPage, UserActivityEvent, UserActivitySummary } from '../model';

vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  return { ...actual, apiRequest: vi.fn(), useAuth: () => ({ user: currentUser }) };
});
vi.mock('@app/shell', () => ({ HeaderActionsPortal: ({ children }: { children: React.ReactNode }) => <>{children}</> }));

const requestMock = vi.mocked(apiRequest);
let currentUser: { username: string; roles: string[]; permissions: Record<string, boolean> } = {
  username: 'admin', roles: ['ADMIN'], permissions: { user_activity_view: true, users_manage: true },
};

const base = {
  occurred_at: '2026-11-22T12:41:07Z', user_id: 'alice', username_snapshot: 'Alice', result: 'SUCCESS' as const,
};

const events: UserActivityEvent[] = [
  { ...base, seq: 3, event_type: 'LOGIN_FAILED', category: 'auth', action: 'auth.login', result: 'DENIED', ip: '203.0.113.42', details: { attempted_username: 'mallory' } },
  { ...base, seq: 2, event_type: 'SCHEDULER_MUTATION', category: 'scheduler_mutation', action: 'run.launched', is_scheduled: true, on_behalf_of: 'system', ip: undefined, details: { flow: 'nightly-main' } },
  { ...base, seq: 1, event_type: 'ADMIN_ROLE_CHANGED', category: 'admin', action: 'admin.user.role_changed', entity_type: 'user', entity_title: 'svc-report', ip: '10.24.8.12', details: { changes: { global_role: { old: 'FLOW_CONFIGURATOR', new: null }, git_token: { changed: true } } } },
];

const summary: UserActivitySummary = {
  total_24h: 1284, failed_logins_24h: 7, scheduled_24h: 43, failed_writes: 3, pending_writes: 0,
  disabled_categories: ['user_view', 'secret_view'],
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

function renderPage(): void {
  render(
    <MemoryRouter initialEntries={['/user-activity']}>
      <Routes>
        <Route path="/user-activity" element={<UserActivityPage />} />
        <Route path="/settings" element={<div>settings destination</div>} />
      </Routes>
    </MemoryRouter>,
  );
}

describe('UserActivityPage', () => {
  beforeEach(async () => {
    await i18n.changeLanguage('en');
    requestMock.mockReset();
    currentUser = { username: 'admin', roles: ['ADMIN'], permissions: { user_activity_view: true, users_manage: true } };
    page = { items: events, next_cursor: null };
    summaryData = summary;
    requestMock.mockImplementation(async (path: string) => (path === '/user-activity/summary' ? summaryData : page));
  });

  it('renders the summary and one readable sentence per event', async () => {
    renderPage();

    expect(await screen.findByText('Events · 24 h')).toBeInTheDocument();
    expect(screen.getByText('1284')).toBeInTheDocument();
    expect(screen.getByText('Failed logins · 24 h')).toBeInTheDocument();
    // список приходит после дебаунса — позже сводки
    expect(await screen.findAllByTestId('user-activity-row')).toHaveLength(3);
    expect(screen.getByText('Sign-in attempt for «mallory»')).toBeInTheDocument();
    expect(screen.getByText('Scheduled launch: flow «nightly-main»')).toBeInTheDocument();
    expect(screen.getByText('Role changed for account «svc-report»')).toBeInTheDocument();
    expect(screen.getByText('203.0.113.42')).toBeInTheDocument();
    expect(screen.getByText('by schedule')).toBeInTheDocument();
  });

  it('does not stay silent about a disabled secret view and counts retried writes, not lost ones', async () => {
    renderPage();

    expect(await screen.findByTestId('user-activity-secret-alert')).toHaveTextContent('Secret views are not being journaled');
    expect(screen.getByTestId('user-activity-disabled-alert')).toHaveTextContent('Disabled type: Page views');
    // три события хранилище не приняло с первого раза — они дописаны повтором: карточка, а не тревога
    expect(screen.getByText('Retried').closest('.requests-summary-card')).toHaveTextContent('3');
    expect(screen.queryByTestId('user-activity-pending-alert')).toBeNull();
    expect(screen.queryByText(/were not written/)).toBeNull();
    fireEvent.click(within(screen.getByTestId('user-activity-secret-alert')).getByText('Open settings'));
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

  it('agrees the waiting count with its number and explains the retried card on hover', async () => {
    summaryData = { ...summary, failed_writes: 0, pending_writes: 1 };
    renderPage();

    expect(await screen.findByTestId('user-activity-pending-alert')).toHaveTextContent('1 event is waiting for the store');
    const retried = screen.getByText('Retried').closest<HTMLElement>('.requests-summary-card')!;
    expect(retried).toHaveTextContent('0');
    // «Дозаписано» коротко: что посчитано — в подсказке у названия
    expect(retried).not.toHaveTextContent('24 h');
    expect(within(retried).getByText('Retried')).toHaveAttribute('title', 'Events the store did not accept on the first attempt, without the lost ones: they are written later by a retry');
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

  it('offers the new event types in the type filter', async () => {
    renderPage();
    await screen.findByText('Events · 24 h');

    const typeSelect = screen.getByTestId('user-activity-type-select');
    fireEvent.mouseDown(typeSelect.querySelector('.ant-select-selector')!);
    fireEvent.click(await screen.findByText('Access denied', { selector: '.ant-select-item-option-content' }));

    await waitFor(() => expect(journalCalls().at(-1)).toContain('types=ACCESS_DENIED'));
  });

  it('reads a system event as a sentence about the run it belongs to', async () => {
    page = {
      items: [{
        ...base, seq: 5, event_type: 'RUN_EVENT', category: 'system', action: 'run.node_failed', result: 'FAILURE',
        user_id: 'system', username_snapshot: 'system', on_behalf_of: 'system', ip: undefined,
        entity_type: 'run', entity_id: '9f1c2d3e-0000-4000-8000-000000000001', entity_title: 'nightly-main', details: { node_id: 'build' },
      }],
      next_cursor: null,
    };
    renderPage();

    const row = await screen.findByTestId('user-activity-row');
    expect(within(row).getByText('Run node failed: flow «nightly-main», node build')).toBeInTheDocument();
    expect(within(row).getByText('Run event')).toBeInTheDocument();
  });

  it('shows the sign-in method, the session, the node that wrote the event and the error text', async () => {
    page = {
      items: [{
        ...base, seq: 9, event_type: 'USER_MUTATION', category: 'user_mutation', action: 'projects.create', result: 'FAILURE',
        entity_type: 'project', ip: '10.24.8.12', error_code: 'ValidationException', error_message: 'Repository URL is not reachable',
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
    expect(within(drawer).getByText('Error message')).toBeInTheDocument();
    expect(within(drawer).getByText('Repository URL is not reachable')).toBeInTheDocument();
  });

  it('names an API key request as its sign-in method and adds no rows for fields the event lacks', async () => {
    page = {
      items: [{ ...base, seq: 8, event_type: 'USER_MUTATION', category: 'user_mutation', action: 'runs.create', entity_type: 'run', auth_method: 'api_key', ip: '10.24.8.12' }],
      next_cursor: null,
    };
    renderPage();

    fireEvent.click(await screen.findByText('Created: run'));

    const drawer = await screen.findByTestId('user-activity-drawer');
    expect(within(drawer).getByText('Sign-in method')).toBeInTheDocument();
    expect(within(drawer).getByText('API key')).toBeInTheDocument();
    expect(within(drawer).queryByText('Session')).toBeNull();
    expect(within(drawer).queryByText('Source node')).toBeNull();
    expect(within(drawer).queryByText('Error message')).toBeNull();
  });

  it('tells an auditor to ask an administrator instead of offering settings', async () => {
    currentUser = { username: 'audit', roles: ['AUDITOR'], permissions: { user_activity_view: true } };
    renderPage();

    const alert = await screen.findByTestId('user-activity-secret-alert');
    expect(alert).toHaveTextContent('Ask your administrator.');
    expect(within(alert).queryByText('Open settings')).toBeNull();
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
    expect(within(toolbar).getAllByTestId(/user-activity-preset-/)).toHaveLength(5);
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
    await screen.findByText('Role changed for account «svc-report»');

    fireEvent.click(rowWith('Role changed for account «svc-report»'));

    const drawer = await screen.findByTestId('user-activity-drawer');
    expect(within(drawer).getByText('What changed')).toBeInTheDocument();
    expect(within(drawer).getByText('FLOW_CONFIGURATOR')).toBeInTheDocument();
    expect(within(drawer).getByText('10.24.8.12')).toBeInTheDocument();
    expect(within(drawer).getByText('changed (value hidden)')).toBeInTheDocument();
  });

  it('explains that the run came from a schedule when a scheduled event is opened', async () => {
    renderPage();
    await screen.findByText('Scheduled launch: flow «nightly-main»');

    fireEvent.click(rowWith('Scheduled launch: flow «nightly-main»'));

    const drawer = await screen.findByTestId('user-activity-drawer');
    expect(within(drawer).getByText('system')).toBeInTheDocument();
    expect(within(drawer).getByText('no browser request was made')).toBeInTheDocument();
    expect(within(drawer).getByText(/belongs to the schedule author/)).toBeInTheDocument();
  });

  it('has a single search field: a user name is looked up through it', async () => {
    renderPage();
    await screen.findByText('Events · 24 h');

    const header = document.querySelector('.activity-controls') as HTMLElement;
    // besides the search, only the two date inputs of the period filter are text boxes
    expect(within(header).getAllByRole('textbox').filter((el) => !/^(From|To)$/.test(el.getAttribute('placeholder') ?? ''))).toHaveLength(1);
    expect(screen.queryAllByRole('radio')).toHaveLength(0);
    const search = screen.getByTestId('user-activity-search');
    expect(search).toHaveAttribute('placeholder', 'User, entity, IP');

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
    page = { items: [], next_cursor: null };
    renderPage();
    await screen.findByText('Events · 24 h');

    // выключенный тип остаётся в фильтре, но с пометкой
    const typeSelect = screen.getByTestId('user-activity-type-select');
    fireEvent.mouseDown(typeSelect.querySelector('.ant-select-selector')!);
    fireEvent.click(await screen.findByText('Page view · ✕', { selector: '.ant-select-item-option-content' }));

    await waitFor(() => expect(journalCalls().at(-1)).toContain('types=USER_VIEW'));
    const empty = await screen.findByTestId('user-activity-empty');
    expect(empty).toHaveTextContent('Type «Page view» is disabled in settings');
    expect(within(empty).getByRole('button')).toHaveTextContent('Open settings');
    expect(within(empty).queryByRole('button', { name: 'Reset filters' })).toBeNull();
  });

  it('says a type is not implemented yet, with no way to switch it on', async () => {
    page = { items: [], next_cursor: null };
    summaryData = {
      total_24h: 0, failed_logins_24h: 0, scheduled_24h: 0, failed_writes: 0, disabled_categories: [],
      categories: [{ key: 'user_view' as const, retention_days: 90, capture_available: false }],
    };
    renderPage();
    await screen.findByText('Events · 24 h');

    // тип без захвата помечен в фильтре так же, как выключенный
    const typeSelect = screen.getByTestId('user-activity-type-select');
    fireEvent.mouseDown(typeSelect.querySelector('.ant-select-selector')!);
    fireEvent.click(await screen.findByText('Page view · ✕', { selector: '.ant-select-item-option-content' }));

    const empty = await screen.findByTestId('user-activity-empty');
    expect(empty).toHaveTextContent('Recording of type «Page view» is not implemented yet');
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
});
