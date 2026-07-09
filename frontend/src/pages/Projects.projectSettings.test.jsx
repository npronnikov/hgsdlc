import {
  afterEach, beforeEach, describe, expect, it, vi,
} from 'vitest';
import {
  render, screen, waitFor,
} from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import Projects from './Projects.jsx';
import { apiRequest } from '../api/request.js';

const navigateMock = vi.fn();
const authState = {
  user: {
    roles: ['TEAM_MEMBER'],
  },
};

vi.mock('react-router-dom', async () => {
  const actual = await vi.importActual('react-router-dom');
  return {
    ...actual,
    useNavigate: () => navigateMock,
  };
});

vi.mock('../api/request.js', () => ({
  apiRequest: vi.fn(),
}));

vi.mock('../auth/AuthContext.jsx', () => ({
  useAuth: () => authState,
}));

vi.mock('../components/HeaderActionsPortal.jsx', () => ({
  default: ({ children }) => <>{children}</>,
}));

const projectFixture = {
  id: 'project-1',
  name: 'Runtime Project',
  description: '',
  repo_url: 'https://example.com/project.git',
  default_branch: 'main',
  team_id: 'team-1',
  team_name: 'Alpha Team',
  last_run_id: null,
  status: 'active',
};

function renderPage() {
  return render(
    <MemoryRouter initialEntries={['/projects']}>
      <Projects />
    </MemoryRouter>,
  );
}

describe('Projects project settings menu', () => {
  beforeEach(() => {
    navigateMock.mockReset();
    apiRequest.mockReset();
    authState.user = { roles: ['TEAM_MEMBER'] };
    apiRequest.mockImplementation(async (path) => {
      if (path === '/projects') {
        return [projectFixture];
      }
      if (path === '/teams') {
        return [{ id: 'team-1', name: 'Alpha Team' }];
      }
      throw new Error(`Unexpected API call: ${path}`);
    });
  });

  afterEach(() => {
    vi.clearAllMocks();
    document.body.innerHTML = '';
  });

  it('opens project settings from the project card menu for team members', async () => {
    const user = userEvent.setup();
    renderPage();

    await screen.findByText('Runtime Project');
    await user.click(screen.getByRole('button', { name: /more/i }));
    await user.click(await screen.findByText('Project Settings'));

    expect(navigateMock).toHaveBeenCalledWith('/projects/project-1/settings');
  });

  it('does not show project settings menu item for product owners', async () => {
    const user = userEvent.setup();
    authState.user = { roles: ['PRODUCT_OWNER'] };
    renderPage();

    await screen.findByText('Runtime Project');
    await user.click(screen.getByRole('button', { name: /more/i }));

    await waitFor(() => {
      expect(screen.queryByText('Project Settings')).not.toBeInTheDocument();
    });
  });
});
