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
  default: ({ value = '', onChange, height }) => (
    <textarea
      aria-label="Project rules editor"
      data-editor-height={height}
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

  it('loads project rules and saves bootstrap template with generated repository rules preview', async () => {
    const user = userEvent.setup();
    apiRequest.mockImplementation(async (path, options) => {
      if (path === '/projects/project-1/rules' && !options) {
        return {
          id: 'project-1',
          rules_bootstrap_markdown: '# Team rules',
          project_type: 'MULTIREPO',
          repositories: [
            { alias: 'main', repo_url: 'https://example.com/main.git', default_branch: 'main' },
            { alias: 'backend', repo_url: 'https://example.com/backend.git', default_branch: 'main' },
          ],
          generated_repository_rules_markdown: '## Repository rules\n\n- main:\n  - main/AGENTS.md\n- backend:\n  - backend/AGENTS.md\n',
          resource_version: 7,
        };
      }
      if (path === '/projects/project-1/rules' && options?.method === 'PATCH') {
        return {
          id: 'project-1',
          rules_bootstrap_markdown: '# Updated team rules',
          project_type: 'MULTIREPO',
          repositories: [
            { alias: 'main', repo_url: 'https://example.com/main.git', default_branch: 'main' },
            { alias: 'backend', repo_url: 'https://example.com/backend.git', default_branch: 'main' },
          ],
          generated_repository_rules_markdown: '## Repository rules\n\n- main:\n  - main/AGENTS.md\n- backend:\n  - backend/AGENTS.md\n',
          resource_version: 8,
        };
      }
      throw new Error(`Unexpected API path: ${path}`);
    });

    renderRulesPage();

    expect(await screen.findByDisplayValue('# Team rules')).toBeInTheDocument();

    const editor = screen.getByLabelText('Project rules editor');
    fireEvent.change(editor, { target: { value: '# Updated team rules' } });
    await user.click(screen.getByRole('button', { name: 'Save' }));

    await waitFor(() => {
      expect(apiRequest).toHaveBeenCalledWith('/projects/project-1/rules', {
        method: 'PATCH',
        body: JSON.stringify({
          rules_bootstrap_markdown: '# Updated team rules',
          resource_version: 7,
        }),
      });
    });

    expect(await screen.findByDisplayValue('# Updated team rules')).toBeInTheDocument();
    expect(screen.queryByText(/Runtime rules file/)).not.toBeInTheDocument();
    expect(screen.queryByText(/Project type: Multirepo/)).not.toBeInTheDocument();
    expect(screen.getByText(/At runtime, this section includes only repositories selected for the run/i)).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: /Show generated section/i }));
    expect(screen.getByText(/backend\/AGENTS\.md/)).toBeInTheDocument();
    expect(screen.getByRole('heading', { name: 'Bootstrap template' })).toBeInTheDocument();
  });

  it('loads markdown frontmatter into the bootstrap editor', async () => {
    apiRequest.mockImplementation(async (path, options) => {
      if (path === '/projects/project-1/rules' && !options) {
        return {
          id: 'project-1',
          rules_bootstrap_markdown: `---
scope: project-rules
target_agent: codex
runtime_file: AGENTS.md
---

# Project rules

## Delivery
- keep tests green
`,
          project_type: 'MONOREPO',
          repositories: [{ alias: 'main', repo_url: 'https://example.com/main.git', default_branch: 'main' }],
          generated_repository_rules_markdown: '## Repository rules\n\n- main:\n  - main/AGENTS.md\n',
          resource_version: 3,
        };
      }
      throw new Error(`Unexpected API path: ${path}`);
    });

    renderRulesPage();

    expect(await screen.findByDisplayValue(/scope: project-rules/)).toBeInTheDocument();
    expect(screen.getByDisplayValue(/runtime_file: AGENTS\.md/)).toBeInTheDocument();
  });

  it('gives the bootstrap editor a stable visible height', async () => {
    apiRequest.mockImplementation(async (path, options) => {
      if (path === '/projects/project-1/rules' && !options) {
        return {
          id: 'project-1',
          rules_bootstrap_markdown: '# Team rules',
          project_type: 'MONOREPO',
          repositories: [{ alias: 'main', repo_url: 'https://example.com/main.git', default_branch: 'main' }],
          generated_repository_rules_markdown: '## Repository rules\n\n- main:\n  - main/AGENTS.md\n',
          resource_version: 3,
        };
      }
      throw new Error(`Unexpected API path: ${path}`);
    });

    renderRulesPage();

    expect(await screen.findByLabelText('Project rules editor')).toHaveAttribute('data-editor-height', '360px');
  });

  it('keeps generated repository rules collapsed until opened', async () => {
    const user = userEvent.setup();
    apiRequest.mockImplementation(async (path, options) => {
      if (path === '/projects/project-1/rules' && !options) {
        return {
          id: 'project-1',
          rules_bootstrap_markdown: '# Team rules',
          project_type: 'MULTIREPO',
          repositories: [
            { alias: 'main', repo_url: 'https://example.com/main.git', default_branch: 'main' },
            { alias: 'backend', repo_url: 'https://example.com/backend.git', default_branch: 'main' },
          ],
          generated_repository_rules_markdown: '## Repository rules\n\n- main:\n  - main/AGENTS.md\n- backend:\n  - backend/AGENTS.md\n',
          resource_version: 3,
        };
      }
      throw new Error(`Unexpected API path: ${path}`);
    });

    renderRulesPage();

    const toggle = await screen.findByRole('button', { name: /Show generated section/i });
    expect(toggle).toHaveAttribute('aria-expanded', 'false');
    expect(screen.queryByText(/backend\/AGENTS\.md/)).not.toBeInTheDocument();

    await user.click(toggle);

    expect(screen.getByRole('button', { name: /Hide generated section/i })).toHaveAttribute('aria-expanded', 'true');
    expect(screen.getByText(/backend\/AGENTS\.md/)).toBeInTheDocument();
  });

  it('does not show dedicated project rules action in project menu', async () => {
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

    expect(screen.queryByText('Rules')).not.toBeInTheDocument();
    expect(await screen.findByText('Project Settings')).toBeInTheDocument();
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
