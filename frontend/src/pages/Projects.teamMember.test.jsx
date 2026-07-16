import {
  afterEach, beforeEach, describe, expect, it, vi,
} from 'vitest';
import {
  fireEvent, render, screen, waitFor,
} from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import Projects from './Projects.jsx';
import { apiRequest } from '../api/request.js';

const authState = {
  user: {
    roles: ['TEAM_MEMBER'],
  },
};

vi.mock('../api/request.js', () => ({
  apiRequest: vi.fn(),
}));

vi.mock('../auth/AuthContext.jsx', () => ({
  useAuth: () => authState,
}));

vi.mock('../components/HeaderActionsPortal.jsx', () => ({
  default: ({ children }) => <>{children}</>,
}));

function renderPage() {
  return render(
    <MemoryRouter initialEntries={['/projects']}>
      <Projects />
    </MemoryRouter>,
  );
}

describe('Projects team member create flow', () => {
  const originalGetComputedStyle = window.getComputedStyle;

  beforeEach(() => {
    apiRequest.mockReset();
    authState.user = { roles: ['TEAM_MEMBER'] };
    window.getComputedStyle = (element) => originalGetComputedStyle(element);
    apiRequest.mockImplementation(async (path, options) => {
      if (path === '/projects' && !options) {
        return [];
      }
      if (path === '/teams') {
        return [{ id: 'team-1', name: 'Alpha Team' }];
      }
      if (path === '/settings/scm-providers') {
        return [{
          id: 'provider-1',
          name: 'Example Cloud',
          scm_provider: 'github',
          api_base_url: 'https://api.example.com',
          username: 'git-bot',
          token_masked: true,
        }];
      }
      if (path === '/projects' && options?.method === 'POST') {
        return {
          id: 'project-1',
          name: 'Team Member Project',
          description: '',
          repo_url: 'https://example.com/team-member.git',
          team_id: 'team-1',
          team_name: 'Alpha Team',
          scm_provider_id: 'provider-1',
          default_branch: 'main',
          repositories: [{
            alias: 'main',
            repo_url: 'https://example.com/team-member.git',
            default_branch: 'main',
          }],
          status: 'active',
        };
      }
      throw new Error(`Unexpected API call: ${path}`);
    });
  });

  afterEach(() => {
    vi.clearAllMocks();
    window.getComputedStyle = originalGetComputedStyle;
    document.body.innerHTML = '';
  });

  it('shows create action and submits the locked team id', async () => {
    const user = userEvent.setup();
    renderPage();

    await user.click(screen.getByText('New project').closest('button'));

    fireEvent.change(screen.getByLabelText('Name'), { target: { value: 'Team Member Project' } });
    fireEvent.change(screen.getByLabelText('Repository URL'), { target: { value: 'https://example.com/team-member.git' } });
    expect(screen.getByText('Alpha Team')).toBeInTheDocument();
    await screen.findByText('Example Cloud');

    await user.click(screen.getByRole('button', { name: 'Create' }));

    await waitFor(() => {
      expect(apiRequest).toHaveBeenCalledWith('/projects', expect.objectContaining({
        method: 'POST',
        body: JSON.stringify({
          name: 'Team Member Project',
          description: '',
          repo_url: 'https://example.com/team-member.git',
          default_branch: 'main',
          team_id: 'team-1',
          scm_provider_id: 'provider-1',
          repositories: [{
            alias: 'main',
            repo_url: 'https://example.com/team-member.git',
            default_branch: 'main',
          }],
        }),
      }));
    });
  });

  it('blocks creating a project when repository host does not match selected provider', async () => {
    const user = userEvent.setup();
    renderPage();

    await user.click(screen.getByText('New project').closest('button'));

    fireEvent.change(screen.getByLabelText('Name'), { target: { value: 'Team Member Project' } });
    fireEvent.change(screen.getByLabelText('Repository URL'), { target: { value: 'https://other.example.com/team-member.git' } });

    expect(await screen.findByText('Repository host other.example.com does not match selected SCM provider "Example Cloud" hosts: api.example.com, example.com.')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Create' })).toBeDisabled();
    expect(apiRequest.mock.calls.some(([path, options]) => path === '/projects' && options?.method === 'POST')).toBe(false);
  });

  it('shows the current team from /teams for team member', async () => {
    const user = userEvent.setup();
    renderPage();

    await waitFor(() => {
      expect(apiRequest.mock.calls.some(([path]) => path === '/teams')).toBe(true);
    });

    await user.click(screen.getByText('New project').closest('button'));

    expect(screen.getByText('Alpha Team')).toBeInTheDocument();
  });

  it('shows the current team from /teams for product owner', async () => {
    const user = userEvent.setup();
    authState.user = { roles: ['PRODUCT_OWNER'] };
    renderPage();

    await waitFor(() => {
      expect(apiRequest.mock.calls.some(([path]) => path === '/teams')).toBe(true);
    });

    await user.click(screen.getByText('New project').closest('button'));

    expect(screen.getByText('Alpha Team')).toBeInTheDocument();
  });
});
