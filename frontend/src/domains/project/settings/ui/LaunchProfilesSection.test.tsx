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

vi.mock('@domains/runtime/run-launch/api', async () => {
  const actual = await vi.importActual<typeof import('@domains/runtime/run-launch/api')>(
    '@domains/runtime/run-launch/api',
  );
  return {
    ...actual,
    fetchProjectLaunchProfiles: vi.fn(),
    deleteProjectLaunchProfile: (...args: Parameters<typeof deleteProjectLaunchProfile>) => deleteMock(...args),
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
} as const;

function renderSection(): void {
  render(<App><LaunchProfilesSection projectId="proj-1" /></App>);
}

describe('LaunchProfilesSection', () => {
  beforeEach(async () => {
    await i18next.changeLanguage('en');
    fetchMock.mockReset().mockResolvedValue([profile as never]);
    deleteMock.mockReset().mockResolvedValue(undefined);
    apiRequestMock.mockReset();
  });

  afterEach(async () => {
    await i18next.changeLanguage('en');
  });

  it('renders saved profiles with flow, modes and delete for launch-capable user', async () => {
    renderSection();

    expect(await screen.findByText('Ночная сборка')).toBeInTheDocument();
    expect(screen.getByText('payments@1.0')).toBeInTheDocument();
    expect(screen.getByText('pr')).toBeInTheDocument();
    expect(screen.getByText('require_all_gates')).toBeInTheDocument();
    expect(screen.getByTestId('launch-profile-delete-p1')).toBeInTheDocument();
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
