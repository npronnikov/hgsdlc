import {
  afterEach, beforeEach, describe, expect, it, vi,
} from 'vitest';
import {
  fireEvent, render, screen, waitFor,
} from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import ProjectRules from './ProjectRules.jsx';
import Projects from './Projects.jsx';
import { apiRequest } from '../api/request.js';

const authState = {
  user: { roles: ['TEAM_MEMBER'] },
};

const navigateMock = vi.fn();

vi.mock('../api/request.js', () => ({
  apiRequest: vi.fn(),
}));

vi.mock('../auth/AuthContext.jsx', () => ({
  useAuth: () => authState,
}));

vi.mock('../components/HeaderActionsPortal.jsx', () => ({
  default: ({ children }) => <>{children}</>,
}));

vi.mock('../theme/ThemeContext.jsx', () => ({
  useThemeMode: () => ({ isDark: false }),
}));

vi.mock('@monaco-editor/react', () => ({
  default: ({ value = '', onChange }) => (
    <textarea
      aria-label="Project rules editor"
      value={value}
      onChange={(event) => onChange?.(event.target.value)}
    />
  ),
}));

vi.mock('../utils/monacoTheme.js', async () => {
  const actual = await vi.importActual('../utils/monacoTheme.js');
  return {
    ...actual,
    configureMonacoThemes: vi.fn(),
    getMonacoThemeName: vi.fn(() => 'vs'),
  };
});

vi.mock('react-router-dom', async () => {
  const actual = await vi.importActual('react-router-dom');
  return {
    ...actual,
    useNavigate: () => navigateMock,
  };
});

function renderRulesPage() {
  return render(
    <MemoryRouter initialEntries={['/projects/project-1/rules']}>
      <Routes>
        <Route path="/projects/:projectId/rules" element={<ProjectRules />} />
      </Routes>
    </MemoryRouter>,
  );
}

function renderProjectsPage() {
  return render(
    <MemoryRouter initialEntries={['/projects']}>
      <Projects />
    </MemoryRouter>,
  );
}

describe('ProjectRules page', () => {
  const originalGetComputedStyle = window.getComputedStyle;

  beforeEach(() => {
    authState.user = { roles: ['TEAM_MEMBER'] };
    navigateMock.mockReset();
    apiRequest.mockReset();
    window.getComputedStyle = (element) => originalGetComputedStyle(element);
  });

  afterEach(() => {
    vi.clearAllMocks();
    window.getComputedStyle = originalGetComputedStyle;
    document.body.innerHTML = '';
  });

  it('loads project rules and saves markdown with materialization policy', async () => {
    const user = userEvent.setup();
    apiRequest.mockImplementation(async (path, options) => {
      if (path === '/projects/project-1/rules' && !options) {
        return {
          id: 'project-1',
          rules_markdown: '# Team rules',
          rules_materialization_policy: 'REPO_DEFINED',
          resource_version: 7,
        };
      }
      if (path === '/projects/project-1/rules' && options?.method === 'PATCH') {
        return {
          id: 'project-1',
          rules_markdown: '# Updated team rules',
          rules_materialization_policy: 'PROJECT_DEFINED',
          resource_version: 8,
        };
      }
      throw new Error(`Unexpected API path: ${path}`);
    });

    renderRulesPage();

    expect(await screen.findByDisplayValue('# Team rules')).toBeInTheDocument();

    const editor = screen.getByLabelText('Project rules editor');
    fireEvent.change(editor, { target: { value: '# Updated team rules' } });
    await user.click(screen.getByRole('button', { name: /Project defined/i }));
    await user.click(screen.getByRole('button', { name: 'Save' }));

    await waitFor(() => {
      expect(apiRequest).toHaveBeenCalledWith('/projects/project-1/rules', {
        method: 'PATCH',
        body: JSON.stringify({
          rules_markdown: '# Updated team rules',
          rules_materialization_policy: 'PROJECT_DEFINED',
          resource_version: 7,
        }),
      });
    });

    expect(await screen.findByDisplayValue('# Updated team rules')).toBeInTheDocument();
  });

  it('renders frontmatter as a dedicated block in rules preview', async () => {
    apiRequest.mockImplementation(async (path, options) => {
      if (path === '/projects/project-1/rules' && !options) {
        return {
          id: 'project-1',
          rules_markdown: `---
scope: project-rules
target_agent: codex
runtime_file: AGENTS.md
---

# Project rules

## Delivery
- keep tests green
`,
          rules_materialization_policy: 'PROJECT_DEFINED',
          resource_version: 3,
        };
      }
      throw new Error(`Unexpected API path: ${path}`);
    });

    const { container } = renderRulesPage();

    expect(await screen.findByDisplayValue(/scope: project-rules/)).toBeInTheDocument();
    expect(container.querySelector('.frontmatter-block')).not.toBeNull();
    expect(screen.getByRole('heading', { name: 'Project rules' })).toBeInTheDocument();
  });

  it('shows project rules action for team member and navigates to dedicated route', async () => {
    const user = userEvent.setup();
    apiRequest.mockImplementation(async (path, options) => {
      if (path === '/projects' && !options) {
        return [{
          id: 'project-1',
          name: 'Alpha',
          description: '',
          repo_url: 'https://example.com/alpha.git',
          team_id: 'team-1',
          team_name: 'Alpha Team',
          default_branch: 'main',
          status: 'active',
          resource_version: 3,
        }];
      }
      if (path === '/teams') {
        return [{ id: 'team-1', name: 'Alpha Team' }];
      }
      throw new Error(`Unexpected API path: ${path}`);
    });

    const { container } = renderProjectsPage();

    await screen.findByText('Alpha');
    await user.click(container.querySelector('.resource-card-menu'));
    await user.click(await screen.findByText('Rules'));

    expect(navigateMock).toHaveBeenCalledWith('/projects/project-1/rules');
  });

  it('does not show project rules action for product owner', async () => {
    const user = userEvent.setup();
    authState.user = { roles: ['PRODUCT_OWNER'] };
    apiRequest.mockImplementation(async (path, options) => {
      if (path === '/projects' && !options) {
        return [{
          id: 'project-1',
          name: 'Alpha',
          description: '',
          repo_url: 'https://example.com/alpha.git',
          team_id: 'team-1',
          team_name: 'Alpha Team',
          default_branch: 'main',
          status: 'active',
          resource_version: 3,
        }];
      }
      if (path === '/teams') {
        return [{ id: 'team-1', name: 'Alpha Team' }];
      }
      throw new Error(`Unexpected API path: ${path}`);
    });

    const { container } = renderProjectsPage();

    await screen.findByText('Alpha');
    await user.click(container.querySelector('.resource-card-menu'));

    expect(screen.queryByText('Rules')).not.toBeInTheDocument();
  });
});
