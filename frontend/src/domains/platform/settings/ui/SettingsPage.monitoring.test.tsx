import { fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { describe, expect, it, vi } from 'vitest';
import { SettingsPage } from './SettingsPage';

const auth = vi.hoisted(() => ({
  user: { roles: ['TEAM_MEMBER'], permissions: { settings_edit: false } },
}));

const workerApi = vi.hoisted(() => ({
  getServerStateWorkers: vi.fn().mockResolvedValue({
    selection_required: true,
    workers: [
      { worker_id: 'worker-a', incarnation_id: 'generation-a', online: true, state: 'READY', workspace_root: '/worker/a' },
      { worker_id: 'worker-b', incarnation_id: 'generation-b', online: true, state: 'READY', workspace_root: '/worker/b' },
    ],
  }),
  shutdownWorker: vi.fn().mockResolvedValue(undefined),
}));

vi.mock('../api', async () => ({
  ...await vi.importActual<typeof import('../api')>('../api'),
  ...workerApi,
}));

vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  return {
    ...actual,
    useAuth: () => ({ user: auth.user }),
    useThemeMode: () => ({ isDark: false }),
  };
});

vi.mock('../hooks', () => ({
  useSettings: () => ({
    loading: false,
    saving: false,
    initialValues: null,
    scmProviderOptions: [],
    scmProviderConfigs: [],
    setFormInstance: vi.fn(),
    editingProvider: null,
    providerModalOpen: false,
    repairModalOpen: false,
    deleteProviderUsage: { projects: [], catalog: false },
  }),
}));

vi.mock('./ServerStateSection', () => ({
  ServerStateSection: ({ mode }: { mode: string }) => <div data-testid="monitoring-panel">{mode}</div>,
}));

vi.mock('./AppLogsSection', () => ({
  AppLogsSection: () => <div data-testid="app-log-panel">server log</div>,
}));

describe('SettingsPage workers', () => {
  it('shows read-only worker details to team members and loads the selected panel', async () => {
    auth.user = { roles: ['TEAM_MEMBER'], permissions: { settings_edit: false } };
    render(<MemoryRouter><SettingsPage /></MemoryRouter>);

    fireEvent.click(screen.getByRole('button', { name: 'Workers' }));
    await screen.findByRole('button', { name: 'worker-a' });
    expect(screen.getByRole('region', { name: 'worker-a' })).toContainElement(screen.getByTestId('monitoring-panel'));
    expect(screen.getByRole('region', { name: 'worker-a' })).toHaveTextContent('/worker/a');
    expect(screen.queryByRole('button', { name: 'Stop worker' })).not.toBeInTheDocument();
    expect(screen.getByRole('tab', { name: 'Metrics' })).toBeInTheDocument();
    expect(screen.getByRole('tab', { name: 'Cleanup' })).toBeInTheDocument();
    expect(screen.queryByRole('tab', { name: 'Log' })).not.toBeInTheDocument();
    expect(screen.getByTestId('monitoring-panel')).toHaveTextContent('memory');

    fireEvent.click(screen.getByRole('tab', { name: 'Cleanup' }));
    expect(screen.getByTestId('monitoring-panel')).toHaveTextContent('cleanup');
  });

  it('shows the server log only to platform operators', () => {
    auth.user = { roles: ['FLOW_CONFIGURATOR'], permissions: { settings_edit: true } };
    render(<MemoryRouter><SettingsPage /></MemoryRouter>);

    fireEvent.click(screen.getByRole('button', { name: 'Workers' }));
    fireEvent.click(screen.getByRole('tab', { name: 'Log' }));
    expect(screen.getByTestId('app-log-panel')).toBeInTheDocument();
  });

  it('confirms the selected worker incarnation before requesting shutdown', async () => {
    auth.user = { roles: ['FLOW_CONFIGURATOR'], permissions: { settings_edit: true } };
    render(<MemoryRouter><SettingsPage /></MemoryRouter>);

    fireEvent.click(screen.getByRole('button', { name: 'Workers' }));
    fireEvent.click(await screen.findByRole('button', { name: 'worker-b' }));
    expect(screen.getByRole('region', { name: 'worker-b' })).toContainElement(screen.getByTestId('monitoring-panel'));
    expect(screen.getByRole('region', { name: 'worker-b' })).toHaveTextContent('/worker/b');
    fireEvent.click(screen.getByRole('button', { name: 'Stop worker' }));
    expect(await screen.findByRole('dialog')).toHaveTextContent('worker-b');
    expect(workerApi.shutdownWorker).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole('button', { name: 'Confirm stop' }));
    expect(workerApi.shutdownWorker).toHaveBeenCalledWith('worker-b', 'generation-b');
  });
});
