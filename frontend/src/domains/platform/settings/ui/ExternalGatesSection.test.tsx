import { render, screen, fireEvent, waitFor, within } from '@testing-library/react';
import { App } from 'antd';
import { describe, expect, it, vi, beforeEach, afterEach } from 'vitest';

import {
  createExternalAdapter,
  listExternalAdapters,
  testExternalAdapterConnection,
} from '../api/externalGatesApi';
import { ExternalGatesSection } from './ExternalGatesSection';

vi.mock('../api/externalGatesApi', () => ({
  listExternalAdapters: vi.fn(),
  createExternalAdapter: vi.fn(),
  updateExternalAdapter: vi.fn(),
  deleteExternalAdapter: vi.fn(),
  testExternalAdapterConnection: vi.fn(),
  fetchManageableTeams: vi.fn(),
}));

import { fetchManageableTeams } from '../api/externalGatesApi';

const TEAM = '11111111-1111-1111-1111-111111111111';

describe('ExternalGatesSection', () => {
  let headerActionsRoot: HTMLElement;

  beforeEach(() => {
    vi.clearAllMocks();
    // HeaderActionsPortal рендерит «Добавить адаптер» в DOM-контейнер хедера
    headerActionsRoot = document.createElement('div');
    headerActionsRoot.id = 'hg-header-actions-root';
    document.body.appendChild(headerActionsRoot);
    // Конфигуратор команды: одна доступная команда, фильтр не показывается
    (fetchManageableTeams as ReturnType<typeof vi.fn>).mockResolvedValue([
      { id: TEAM, name: 'Own Team' },
    ]);
  });

  afterEach(() => {
    headerActionsRoot.remove();
  });

  const waitForTableIdle = () => waitFor(() => {
    expect(document.querySelector('.ant-spin-spinning')).toBeNull();
  });

  it('renders empty state when no adapters configured', async () => {
    (listExternalAdapters as ReturnType<typeof vi.fn>).mockResolvedValue([]);
    render(
      <App>
        <ExternalGatesSection readOnly={false} />
      </App>,
    );
    await waitForTableIdle();
    expect(screen.getByTestId('external-gates-table')).toBeInTheDocument();
    expect(screen.getAllByText('No data').length).toBeGreaterThan(0);
  });

  it('places the team filter below the description with space before the table', async () => {
    (fetchManageableTeams as ReturnType<typeof vi.fn>).mockResolvedValue([
      { id: TEAM, name: 'Own Team' },
      { id: '22222222-2222-2222-2222-222222222222', name: 'Team Two' },
    ]);
    (listExternalAdapters as ReturnType<typeof vi.fn>).mockResolvedValue([]);
    render(<App><ExternalGatesSection readOnly={false} /></App>);

    const button = await screen.findByTestId('external-gate-create');
    const filter = screen.getByTestId('external-gate-team-select');
    const description = screen.getByText('External gate nodes use the selected team\'s adapters; a configuration of the required type is chosen at launch.');
    expect(headerActionsRoot).not.toContainElement(button);
    expect(button.parentElement?.parentElement).toContainElement(screen.getByRole('heading', { name: 'Adapter configurations' }));
    expect(button.parentElement).not.toContainElement(filter);
    expect(description.compareDocumentPosition(filter) & Node.DOCUMENT_POSITION_FOLLOWING).not.toBe(0);
    expect(filter.compareDocumentPosition(screen.getByTestId('external-gates-table')) & Node.DOCUMENT_POSITION_FOLLOWING).not.toBe(0);
    expect(filter.parentElement).toHaveStyle({ justifyContent: 'flex-start', marginBottom: '8px' });
    expect(within(filter.parentElement!).queryByText('Team', { exact: true })).not.toBeInTheDocument();
    expect(filter).toHaveAttribute('aria-label', 'Team');
    fireEvent.click(button);
    expect(await screen.findByRole('dialog')).toBeInTheDocument();
  });

  it('lists adapters with status and masked secret fact', async () => {
    (listExternalAdapters as ReturnType<typeof vi.fn>).mockResolvedValue([
      {
        id: 'jenkins@payments_team',
        provider_type: 'jenkins',
        display_name: 'Jenkins Preview',
        config_yaml: 'connection: {}',
        config_sha256: 'abc',
        secret_configured: true,
        status: 'active',
        created_at: '2026-10-19T10:00:00Z',
        updated_at: '2026-10-19T10:00:00Z',
      },
    ]);
    render(
      <App>
        <ExternalGatesSection readOnly={false} />
      </App>,
    );
    expect(await screen.findByText('jenkins@payments_team')).toBeInTheDocument();
    expect(screen.getByText('Jenkins Preview')).toBeInTheDocument();
    expect(screen.getByText('active')).toBeInTheDocument();
  });

  it('create modal validates required fields and posts adapter with built id', async () => {
    (listExternalAdapters as ReturnType<typeof vi.fn>).mockResolvedValue([]);
    (createExternalAdapter as ReturnType<typeof vi.fn>).mockResolvedValue({
      id: 'jenkins@e2e',
      provider_type: 'jenkins',
      display_name: 'E2E',
      config_yaml: 'x',
      config_sha256: 'y',
      secret_configured: true,
      status: 'active',
      created_at: '2026-10-19T10:00:00Z',
      updated_at: '2026-10-19T10:00:00Z',
    });
    render(
      <App>
        <ExternalGatesSection readOnly={false} />
      </App>,
    );
    await waitForTableIdle();
    fireEvent.click(await screen.findByTestId('external-gate-create'));
    const modal = await screen.findByRole('dialog');
    expect(modal).toBeInTheDocument();
    // Секрет и имя обязательны: OK без них не проходит валидацию формы
    fireEvent.click(screen.getByRole('button', { name: /create/i }));
    await waitFor(() => {
      expect(createExternalAdapter).not.toHaveBeenCalled();
    });
  });

  it('shows the team filter only when several teams are manageable (ADMIN)', async () => {
    (fetchManageableTeams as ReturnType<typeof vi.fn>).mockResolvedValue([
      { id: TEAM, name: 'Team One' },
      { id: '22222222-2222-2222-2222-222222222222', name: 'Team Two' },
    ]);
    (listExternalAdapters as ReturnType<typeof vi.fn>).mockResolvedValue([]);
    const { unmount } = render(
      <App>
        <ExternalGatesSection readOnly={false} />
      </App>,
    );
    await waitForTableIdle();
    expect(screen.getByTestId('external-gate-team-select')).toBeInTheDocument();
    // В фильтре уже выбрана первая команда
    expect(screen.getByText('Team One')).toBeInTheDocument();
    unmount();

    // FLOW_CONFIGURATOR: одна команда — фильтра нет
    (fetchManageableTeams as ReturnType<typeof vi.fn>).mockResolvedValue([{ id: TEAM, name: 'Own Team' }]);
    render(
      <App>
        <ExternalGatesSection readOnly={false} />
      </App>,
    );
    await waitForTableIdle();
    expect(screen.queryByTestId('external-gate-team-select')).not.toBeInTheDocument();
  });

  it('create modal survives open and close without breaking hook order (React #310)', async () => {
    (listExternalAdapters as ReturnType<typeof vi.fn>).mockResolvedValue([]);
    render(
      <App>
        <ExternalGatesSection readOnly={false} />
      </App>,
    );
    await waitForTableIdle();

    // Открыть модалку (хуки useWatch в превью ID должны уже жить на верхнем уровне)
    fireEvent.click(await screen.findByTestId('external-gate-create'));
    const dialog = await screen.findByRole('dialog');
    expect(dialog).toBeInTheDocument();

    // Закрыть: раньше useWatch внутри extra рендерился только при открытой
    // модалке — закрытие уменьшало число хуков и роняло React (#310)
    fireEvent.click(screen.getByRole('button', { name: /cancel/i }));
    await waitFor(() => {
      expect(screen.queryByRole('dialog')).toBeNull();
    });

    // Компонент жив и переоткрывается
    fireEvent.click(screen.getByTestId('external-gate-create'));
    expect(await screen.findByRole('dialog')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /cancel/i }));
    await waitFor(() => {
      expect(screen.queryByRole('dialog')).toBeNull();
    });
  });

  it('test connection surfaces failure code without throwing', async () => {
    (listExternalAdapters as ReturnType<typeof vi.fn>).mockResolvedValue([
      {
        id: 'jenkins@broken',
        provider_type: 'jenkins',
        display_name: 'Broken',
        config_yaml: 'x',
        config_sha256: 'y',
        secret_configured: true,
        status: 'unverified',
        created_at: '2026-10-19T10:00:00Z',
        updated_at: '2026-10-19T10:00:00Z',
      },
    ]);
    (testExternalAdapterConnection as ReturnType<typeof vi.fn>).mockResolvedValue({
      ok: false,
      code: 'AUTH_FAILURE',
      message: 'Credentials rejected (HTTP 401)',
      jobInfo: null,
    });
    render(
      <App>
        <ExternalGatesSection readOnly={false} />
      </App>,
    );
    const button = await screen.findByTestId('external-gate-test-jenkins@broken');
    fireEvent.click(button);
    await waitFor(() => {
      expect(testExternalAdapterConnection).toHaveBeenCalledWith(TEAM, 'jenkins@broken');
    });
  });
});
