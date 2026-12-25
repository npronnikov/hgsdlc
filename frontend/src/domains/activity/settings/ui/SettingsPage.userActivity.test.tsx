import { render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { describe, expect, it, vi } from 'vitest';
import { SettingsPage } from '@domains/platform/settings';

const auth = vi.hoisted(() => ({
  user: { roles: ['TEAM_MEMBER'], permissions: { settings_edit: false } } as { roles: string[]; permissions: Record<string, boolean> },
}));

vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  return {
    ...actual,
    useAuth: () => ({ user: auth.user }),
    useThemeMode: () => ({ isDark: false }),
  };
});

vi.mock('@domains/platform/settings/hooks', () => ({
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

vi.mock('@domains/platform/settings/ui/ServerStateSection', () => ({
  ServerStateSection: () => <div data-testid="monitoring-panel">monitoring</div>,
}));

vi.mock('@domains/activity', () => ({
  UserActivitySettingsSection: () => <div data-testid="journal-settings-panel">event types and retention</div>,
}));

const JOURNAL_SETTINGS = 'Audit Retention Settings';

function renderAt(url: string): void {
  render(<MemoryRouter initialEntries={[url]}><SettingsPage /></MemoryRouter>);
}

describe('SettingsPage: journal settings are for the administrator only', () => {
  it('does not list them for a regular user', () => {
    renderAt('/settings');
    expect(screen.queryByText(JOURNAL_SETTINGS)).toBeNull();
    expect(screen.queryByTestId('journal-settings-panel')).toBeNull();
  });

  it('does not render them for a regular user who opens the section address directly', () => {
    renderAt('/settings?section=user-activity');
    expect(screen.queryByTestId('journal-settings-panel')).toBeNull();
    expect(screen.queryByText(JOURNAL_SETTINGS)).toBeNull();
  });

  it('does not render them for the auditor', () => {
    auth.user = { roles: ['AUDITOR'], permissions: { user_activity_view: true } };
    renderAt('/settings?section=user-activity');
    expect(screen.queryByTestId('journal-settings-panel')).toBeNull();
  });

  it('does not list them for a non-administrator who holds the user-management permission', () => {
    auth.user = { roles: ['TEAM_MEMBER'], permissions: { users_manage: true, settings_edit: true } };
    renderAt('/settings?section=user-activity');
    expect(screen.queryByTestId('journal-settings-panel')).toBeNull();
    expect(screen.queryByText(JOURNAL_SETTINGS)).toBeNull();
  });

  it('lists them for the administrator ahead of the fixed tail of the settings menu', () => {
    auth.user = { roles: ['ADMIN'], permissions: { users_manage: true, settings_edit: true } };
    renderAt('/settings');
    const item = screen.getByText(JOURNAL_SETTINGS).closest('.settings-subnav-item');
    expect(item?.nextElementSibling).toHaveTextContent('Background Jobs');
    expect(item?.closest('.settings-subnav')?.lastElementChild).toHaveTextContent('Workers');
  });

  it('keeps the menu tail unchanged for a regular user as well', () => {
    auth.user = { roles: ['TEAM_MEMBER'], permissions: { settings_edit: false } };
    renderAt('/settings');
    const menu = screen.getByText('Workers').closest('.settings-subnav');
    expect(menu?.lastElementChild).toHaveTextContent('Workers');
    expect(menu).not.toHaveTextContent(JOURNAL_SETTINGS);
  });

  it('renders them for the administrator', () => {
    auth.user = { roles: ['ADMIN'], permissions: { users_manage: true, settings_edit: true } };
    renderAt('/settings?section=user-activity');
    expect(screen.getByTestId('journal-settings-panel')).toBeInTheDocument();
    expect(screen.getByRole('heading', { name: JOURNAL_SETTINGS })).toBeInTheDocument();
  });
});
