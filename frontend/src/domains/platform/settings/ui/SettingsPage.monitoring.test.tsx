import { fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { describe, expect, it, vi } from 'vitest';
import { SettingsPage } from './SettingsPage';

const auth = vi.hoisted(() => ({
  user: { roles: ['TEAM_MEMBER'], permissions: { settings_edit: false } },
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
    saveFeedback: {
      begin: () => 0,
      fail: () => true,
      record: () => undefined,
      clear: () => undefined,
      onFieldEdit: () => undefined,
      hasErrors: false,
      summaryError: null,
      fieldErrors: {},
    },
  }),
}));

vi.mock('./ServerStateSection', () => ({
  ServerStateSection: ({ mode }: { mode: string }) => <div data-testid="monitoring-panel">{mode}</div>,
}));

vi.mock('./AppLogsSection', () => ({
  AppLogsSection: () => <div data-testid="app-log-panel">server log</div>,
}));

describe('SettingsPage monitoring tabs', () => {
  it('shows memory and cleanup to team members and loads the selected panel', () => {
    auth.user = { roles: ['TEAM_MEMBER'], permissions: { settings_edit: false } };
    render(<MemoryRouter><SettingsPage /></MemoryRouter>);

    fireEvent.click(screen.getByText('Monitoring'));
    expect(screen.getByRole('tab', { name: 'Memory' })).toBeInTheDocument();
    expect(screen.getByRole('tab', { name: 'Cleanup' })).toBeInTheDocument();
    expect(screen.queryByRole('tab', { name: 'Log' })).not.toBeInTheDocument();
    expect(screen.getByTestId('monitoring-panel')).toHaveTextContent('memory');

    fireEvent.click(screen.getByRole('tab', { name: 'Cleanup' }));
    expect(screen.getByTestId('monitoring-panel')).toHaveTextContent('cleanup');
  });

  it('shows the server log only to platform operators', () => {
    auth.user = { roles: ['FLOW_CONFIGURATOR'], permissions: { settings_edit: true } };
    render(<MemoryRouter><SettingsPage /></MemoryRouter>);

    fireEvent.click(screen.getByText('Monitoring'));
    fireEvent.click(screen.getByRole('tab', { name: 'Log' }));
    expect(screen.getByTestId('app-log-panel')).toBeInTheDocument();
  });
});
