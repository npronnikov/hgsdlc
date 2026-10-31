import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { App } from 'antd';
import i18next from 'i18next';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { LaunchProfilesSection } from './LaunchProfilesSection';
import { apiRequest } from '@shared/api/request';
import { deleteProjectLaunchProfile } from '@domains/runtime/run-launch/api';

vi.mock('@shared/api/request', async () => {
  const actual = await vi.importActual<typeof import('@shared/api/request')>('@shared/api/request');
  return { ...actual, apiRequest: vi.fn() };
});

vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  return {
    ...actual,
    useAuth: () => ({
      user: { username: 'dev', roles: ['DEV'], permissions: { run_console: true, catalog_view: true } },
    }),
  };
});

const apiRequestMock = vi.mocked(apiRequest);
const deleteMock = vi.fn();
const accessMock = vi.fn();

vi.mock('@domains/runtime/run-launch/api', async () => {
  const actual = await vi.importActual<typeof import('@domains/runtime/run-launch/api')>(
    '@domains/runtime/run-launch/api',
  );
  return {
    ...actual,
    fetchProjectLaunchProfiles: vi.fn(),
    deleteProjectLaunchProfile: (...args: Parameters<typeof deleteProjectLaunchProfile>) => deleteMock(...args),
    setProductOwnerProfileAccess: (...args: unknown[]) => accessMock(...args),
  };
});

import { fetchProjectLaunchProfiles } from '@domains/runtime/run-launch/api';
const fetchMock = vi.mocked(fetchProjectLaunchProfiles);

const profile = {
  id: 'p1',
  project_id: 'proj-1',
  name: 'Ночная сборка',
  flow_canonical_name: 'payments@1.0',
  flow_status: 'ok',
  flow_repository_alias: 'artifacts',
  publish_mode: 'pr',
  gate_mode: 'require_all_gates',
  external_gate_bindings: { 'gate-a': 'jenkins@ci' },
  repository_alias_status: 'ok',
  bindings_health: [
    { node_id: 'gate-a', adapter_id: 'jenkins@ci', status: 'ok' },
  ],
  created_by: 'tester',
  created_at: '2026-10-20T10:00:00Z',
  updated_at: '2026-10-20T10:00:00Z',
  resource_version: 3,
  shared_with_product_owner: false,
  product_owner_repository_alias: null,
} as const;

function renderSection(): void {
  render(<App><LaunchProfilesSection projectId="proj-1" /></App>);
}

describe('LaunchProfilesSection', () => {
  beforeEach(async () => {
    await i18next.changeLanguage('en');
    fetchMock.mockReset().mockResolvedValue([profile as never]);
    deleteMock.mockReset().mockResolvedValue(undefined);
    accessMock.mockReset().mockResolvedValue({ ...profile, shared_with_product_owner: true,
      product_owner_repository_alias: 'artifacts', resource_version: 4 });
    apiRequestMock.mockReset();
  });

  afterEach(async () => {
    await i18next.changeLanguage('en');
  });

  it('renders saved profiles with flow, modes and delete for launch-capable user', async () => {
    renderSection();

    const name = await screen.findByText('Ночная сборка');
    const scenario = screen.getByText('payments@1.0');
    expect(screen.getByRole('columnheader', { name: 'Name/Scenario' })).toBeInTheDocument();
    expect(screen.getAllByRole('columnheader')).toHaveLength(5);
    expect(screen.queryByRole('columnheader', { name: 'Scenario' })).not.toBeInTheDocument();
    expect(name.closest('td')).toBe(scenario.closest('td'));
    expect(name.compareDocumentPosition(scenario) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    expect(screen.getByRole('columnheader', { name: 'PO access' })).toBeInTheDocument();
    expect(screen.getByRole('columnheader', { name: 'Actions' })).toHaveStyle({ textAlign: 'left' });
    expect(screen.getByRole('button', { name: 'Share with PO' }).closest('td'))
      .toHaveStyle({ textAlign: 'left' });
    expect(screen.getByText('Pull request')).toBeInTheDocument();
    expect(screen.getByText('Require all gates')).toBeInTheDocument();
    expect(screen.getByTestId('launch-profile-delete-p1')).toBeInTheDocument();
  });

  it('opens configuration to product owners after showing launch parameters and repository', async () => {
    render(<App><LaunchProfilesSection projectId="proj-1" repositoryAliases={['artifacts']} /></App>);
    await screen.findByText('Ночная сборка');
    fireEvent.click(screen.getByRole('button', { name: 'Share with PO' }));
    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).getByText('payments@1.0')).toBeInTheDocument();
    expect(within(dialog).getByText('pr')).toBeInTheDocument();
    expect(within(dialog).getByText('require_all_gates')).toBeInTheDocument();
    fireEvent.click(within(dialog).getByRole('button', { name: 'Open access' }));
    await waitFor(() => expect(accessMock).toHaveBeenCalledWith('proj-1', 'p1', {
      shared_with_product_owner: true, product_owner_repository_alias: 'artifacts',
      expected_resource_version: 3,
    }));
  });

  it('requires a repository choice when the project has several repositories', async () => {
    fetchMock.mockResolvedValue([{ ...profile, flow_repository_alias: null } as never]);
    render(<App><LaunchProfilesSection projectId="proj-1"
      repositoryAliases={['main', 'secondary']} /></App>);
    await screen.findByText('Ночная сборка');
    fireEvent.click(screen.getByRole('button', { name: 'Share with PO' }));
    const dialog = await screen.findByRole('dialog');
    const confirm = within(dialog).getByRole('button', { name: 'Open access' });
    expect(confirm).toBeDisabled();
    fireEvent.mouseDown(within(dialog).getByRole('combobox'));
    fireEvent.click(screen.getAllByText('secondary').find((item) =>
      item.classList.contains('ant-select-item-option-content'))!);
    await waitFor(() => expect(confirm).toBeEnabled());
    fireEvent.click(confirm);
    await waitFor(() => expect(accessMock).toHaveBeenCalledWith('proj-1', 'p1', {
      shared_with_product_owner: true, product_owner_repository_alias: 'secondary',
      expected_resource_version: 3,
    }));
  });

  it('shows readable Russian labels for every publish and gate mode in the table', async () => {
    await i18next.changeLanguage('ru');
    fetchMock.mockResolvedValue([
      { ...profile, id: 'branch', name: 'branch', publish_mode: 'branch', gate_mode: 'require_all_gates' },
      { ...profile, id: 'push', name: 'push', publish_mode: 'direct_push', gate_mode: 'skip_all_gates' },
      { ...profile, id: 'pr', name: 'pr', publish_mode: 'pr', gate_mode: 'require_po_gates_only' },
      { ...profile, id: 'local', name: 'local', publish_mode: 'local', gate_mode: 'require_all_gates' },
    ] as never);
    renderSection();

    await screen.findByText('branch');
    expect(screen.getByRole('columnheader', { name: 'Имя/Сценарий' })).toBeInTheDocument();
    expect(screen.getByRole('columnheader', { name: 'Доступ ВП' })).toBeInTheDocument();
    expect(screen.getAllByRole('button', { name: 'Поделиться с ВП' })).toHaveLength(4);
    expect(screen.getByText('Ветка')).toBeInTheDocument();
    expect(screen.getByText('Прямая отправка')).toBeInTheDocument();
    expect(screen.getByText('Запрос на слияние')).toBeInTheDocument();
    expect(screen.getByText('Без публикации')).toBeInTheDocument();
    expect(screen.getAllByText('Требовать все гейты')).toHaveLength(2);
    expect(screen.getByText('Пропустить все гейты')).toBeInTheDocument();
    expect(screen.getByText('Только PO-гейты')).toBeInTheDocument();
  });

  it('shows every saved launch parameter in a read-only details dialog', async () => {
    renderSection();
    await screen.findByText('Ночная сборка');

    fireEvent.click(screen.getByRole('button', { name: 'View configuration Ночная сборка' }));
    const dialog = await screen.findByRole('dialog');
    expect(dialog).toHaveAccessibleName('Launch configuration: Ночная сборка');
    expect(within(dialog).getByText('payments@1.0')).toBeInTheDocument();
    expect(within(dialog).getByText('artifacts')).toBeInTheDocument();
    expect(within(dialog).getByText('pr')).toBeInTheDocument();
    expect(within(dialog).getByText('require_all_gates')).toBeInTheDocument();
    expect(within(dialog).getByText('gate-a → jenkins@ci')).toBeInTheDocument();
    expect(within(dialog).getByText('tester')).toBeInTheDocument();
    fireEvent.click(within(dialog).getByText('Close'));
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    expect(apiRequestMock).not.toHaveBeenCalled();
  });

  it('shows unset repository and automatic gate binding defaults in details', async () => {
    fetchMock.mockResolvedValue([{ ...profile, flow_repository_alias: null, external_gate_bindings: {} } as never]);
    renderSection();
    await screen.findByText('Ночная сборка');

    fireEvent.click(screen.getByRole('button', { name: 'View configuration Ночная сборка' }));
    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).getByText('not set')).toBeInTheDocument();
    expect(within(dialog).getByText('auto')).toBeInTheDocument();
  });

  it('confirms deletion in a modal, allows cancellation, then reloads after deletion', async () => {
    renderSection();
    await screen.findByText('Ночная сборка');

    fireEvent.click(screen.getByTestId('launch-profile-delete-p1'));
    const dialog = await screen.findByRole('dialog');
    expect(dialog).toHaveAccessibleName('Delete this launch configuration?');
    expect(within(dialog).getByText('Launch configuration “Ночная сборка” will be deleted from this project and will no longer appear in the launch configurations list.')).toBeInTheDocument();
    const confirm = within(dialog).getByRole('button', { name: 'Delete' });
    expect(confirm).toHaveClass('ant-btn-dangerous');
    fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }));
    expect(deleteMock).not.toHaveBeenCalled();

    fireEvent.click(screen.getByTestId('launch-profile-delete-p1'));
    fireEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Delete' }));

    await waitFor(() => expect(deleteMock).toHaveBeenCalledWith('proj-1', 'p1'));
    await waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(2));
  });

  it('explains in Russian which configuration disappears from the list', async () => {
    await i18next.changeLanguage('ru');
    renderSection();
    await screen.findByText('Ночная сборка');

    fireEvent.click(screen.getByTestId('launch-profile-delete-p1'));
    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).getByText('Конфигурация запуска «Ночная сборка» будет удалена из проекта и больше не будет отображаться в списке конфигураций запуска.')).toBeInTheDocument();
  });

  it('marks profiles whose flow was removed', async () => {
    fetchMock.mockResolvedValue([{
      ...profile,
      flow_status: 'missing',
    } as never]);
    renderSection();

    expect(await screen.findByText('payments@1.0')).toBeInTheDocument();
    expect(screen.getByText(/flow removed|флоу удалён/i)).toBeInTheDocument();
  });

  it('omits artifact repository and external gate columns', async () => {
    fetchMock.mockResolvedValue([{
      ...profile,
      bindings_health: [{ node_id: 'gate-a', adapter_id: 'jenkins@gone', status: 'missing' }],
    } as never]);
    renderSection();

    await screen.findByText('Ночная сборка');
    expect(screen.getAllByRole('columnheader')).toHaveLength(5);
    expect(screen.queryByText(/Artifacts repo|Репозиторий артефактов/i)).not.toBeInTheDocument();
    expect(screen.queryByText(/External gate bindings|Привязки внешних гейтов/i)).not.toBeInTheDocument();
    expect(screen.queryByText('artifacts')).not.toBeInTheDocument();
    expect(screen.queryByText(/gate-a → jenkins@gone/)).not.toBeInTheDocument();
  });
});
