import {
  describe, it, expect, vi, beforeEach, afterEach,
} from 'vitest';
import {
  render, screen, waitFor, within,
} from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, useLocation } from 'react-router-dom';
import Users from './Users.jsx';

vi.mock('../auth/AuthContext.jsx', () => ({
  useAuth: () => ({ user: { id: 999, roles: ['ADMIN'] } }),
}));

vi.mock('../components/HeaderActionsPortal.jsx', () => ({
  default: ({ children }) => <>{children}</>,
}));

vi.mock('../api/teams.js', () => ({
  listAdminTeams: vi.fn(),
  createTeam: vi.fn(),
  updateTeam: vi.fn(),
}));

vi.mock('../api/users.js', () => ({
  listUsers: vi.fn(),
  createUser: vi.fn(),
  updateUser: vi.fn(),
  changePassword: vi.fn(),
  deleteUser: vi.fn(),
}));

vi.mock('../api/request.js', () => ({
  apiRequest: vi.fn(),
}));

import { listAdminTeams } from '../api/teams.js';
import { createTeam, updateTeam } from '../api/teams.js';
import { listUsers, updateUser } from '../api/users.js';
import { apiRequest } from '../api/request.js';

function LocationSearchProbe() {
  const location = useLocation();
  return <div data-testid="location-search">{location.search}</div>;
}

function renderUsers(route = '/users') {
  return render(
    <MemoryRouter initialEntries={[route]}>
      <Users />
      <LocationSearchProbe />
    </MemoryRouter>
  );
}

describe('Users summary cards', () => {
  const originalGetComputedStyle = window.getComputedStyle;

  beforeEach(() => {
    listAdminTeams.mockResolvedValue([
      {
        id: 101,
        name: 'Alpha Team',
        key: 'alpha',
        status: 'active',
        resource_version: 1,
      },
      {
        id: 202,
        name: 'Beta Team',
        key: 'beta',
        status: 'active',
        resource_version: 1,
      },
    ]);
    listUsers.mockResolvedValue([
      {
        id: 1,
        username: 'owner',
        display_name: 'Owner',
        enabled: true,
        created_at: '2026-07-01T00:00:00Z',
        team_id: 101,
        team_role: 'PRODUCT_OWNER',
      },
      {
        id: 3,
        username: 'member',
        display_name: 'Member',
        enabled: false,
        created_at: '2026-07-02T00:00:00Z',
        team_id: 202,
        team_role: 'TEAM_MEMBER',
      },
      {
        id: 2,
        username: 'admin',
        display_name: 'Admin',
        enabled: true,
        created_at: '2026-07-01T00:00:00Z',
        global_role: 'ADMIN',
      },
    ]);
    apiRequest.mockImplementation((path) => {
      if (path === '/projects') {
        return Promise.resolve([
          {
            id: 501,
            name: 'Roadmap',
            team_id: 101,
            repo_url: 'https://example.test/repo',
            default_branch: 'main',
            status: 'active',
          },
          {
            id: 502,
            name: 'Backlog',
            team_id: 202,
            repo_url: 'https://example.test/repo-beta',
            default_branch: 'main',
            status: 'active',
          },
        ]);
      }
      return Promise.resolve([]);
    });
    createTeam.mockResolvedValue({});
    updateTeam.mockResolvedValue({});
    updateUser.mockResolvedValue({});
    window.getComputedStyle = (element) => originalGetComputedStyle(element);
  });

  afterEach(() => {
    vi.clearAllMocks();
    window.getComputedStyle = originalGetComputedStyle;
    document.body.innerHTML = '';
  });

  it('uses the same compact summary card in team and global workspace modes', async () => {
    const user = userEvent.setup();
    const { container } = renderUsers();

    await waitFor(() => {
      expect(container.querySelector('.users-summary-title')?.textContent).toBe('Alpha Team');
    });
    expect(container.querySelector('.users-summary-card--compact')).not.toBeNull();

    const workspaceSelect = screen.getAllByRole('combobox')[0];
    await user.click(workspaceSelect);
    await user.click(await screen.findByText('Global accounts'));

    await waitFor(() => {
      expect(container.querySelector('.users-summary-title')?.textContent).toBe('Global accounts');
    });
    expect(container.querySelector('.users-summary-card--compact')).not.toBeNull();
  });

  it('binds the enabled switch in the edit dialog and saves the updated value', async () => {
    const user = userEvent.setup();
    const { container } = renderUsers();

    await waitFor(() => {
      expect(container.querySelector('.users-summary-title')?.textContent).toBe('Alpha Team');
    });
    const ownerRow = screen.getByText('owner').closest('tr');
    await user.click(within(ownerRow).getByRole('button'));
    await user.click(await screen.findByText('Edit'));

    const enabledSwitch = await screen.findByRole('switch');
    expect(enabledSwitch).toHaveAttribute('aria-checked', 'true');

    await user.click(enabledSwitch);
    expect(enabledSwitch).toHaveAttribute('aria-checked', 'false');

    await user.click(screen.getByRole('button', { name: 'Save' }));

    await waitFor(() => {
      expect(updateUser).toHaveBeenCalledWith(1, expect.objectContaining({ enabled: false }));
    });
  });

  it('hides the team key in the new team dialog and derives it from the name', async () => {
    const user = userEvent.setup();
    const { container } = renderUsers();

    await waitFor(() => {
      expect(container.querySelector('.users-summary-title')?.textContent).toBe('Alpha Team');
    });
    await user.click(screen.getByRole('button', { name: /New team/i }));

    expect(screen.queryByText(/^Key$/)).toBeNull();

    await user.type(screen.getByLabelText('Name'), 'Delivery Team');
    await user.click(screen.getByRole('button', { name: 'Create' }));

    await waitFor(() => {
      expect(createTeam).toHaveBeenCalledWith({
        name: 'Delivery Team',
      });
    });
  });

  it('shows a disabled default team checkbox in edit team dialog without exposing key editing', async () => {
    const user = userEvent.setup();
    listAdminTeams.mockResolvedValue([
      {
        id: 101,
        name: 'Default Team',
        status: 'active',
        default_team: true,
        resource_version: 1,
      },
    ]);
    const { container } = renderUsers();

    await waitFor(() => {
      expect(container.querySelector('.users-summary-title')?.textContent).toBe('Default Team');
    });

    const teamCard = screen.getAllByText('Default Team')[0].closest('.users-team-card');
    await user.click(within(teamCard).getByRole('button'));
    await user.click(await screen.findByText('Edit'));

    expect(screen.queryByText(/^Key$/)).toBeNull();
    const checkbox = await screen.findByLabelText('Default team');
    expect(checkbox).toBeDisabled();
    expect(checkbox).toBeChecked();
  });

  it('restores the selected team from the URL and keeps the selection in the query string', async () => {
    const user = userEvent.setup();
    const { container } = renderUsers('/users?teamId=202');

    await waitFor(() => {
      expect(container.querySelector('.users-summary-title')?.textContent).toBe('Beta Team');
      expect(screen.getByTestId('location-search')).toHaveTextContent('?teamId=202');
    });

    const alphaCard = screen.getAllByText('Alpha Team')[0].closest('.users-team-card');
    await user.click(alphaCard);

    await waitFor(() => {
      expect(screen.getByTestId('location-search')).toHaveTextContent('?teamId=101');
    });
  });
});
