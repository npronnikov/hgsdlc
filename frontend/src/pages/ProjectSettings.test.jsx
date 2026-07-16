import {
  afterEach, beforeEach, describe, expect, it, vi,
} from 'vitest';
import {
  fireEvent, render, screen, waitFor, within,
} from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import ProjectSettings from './ProjectSettings.jsx';
import { apiRequest } from '../api/request.js';

vi.mock('@monaco-editor/react', () => ({
  default: ({ value, onChange, 'aria-label': ariaLabel }) => (
    <textarea
      aria-label={ariaLabel || 'monaco-editor'}
      value={value ?? ''}
      onChange={(event) => onChange?.(event.target.value)}
    />
  ),
}));

vi.mock('../utils/monacoTheme.js', async () => {
  const actual = await vi.importActual('../utils/monacoTheme.js');
  return {
    ...actual,
    configureMonacoThemes: () => {},
    getMonacoThemeName: () => 'vs',
  };
});

vi.mock('../api/request.js', () => ({
  apiRequest: vi.fn(),
}));

vi.mock('../auth/AuthContext.jsx', () => ({
  useAuth: () => ({ user: { roles: ['TEAM_MEMBER'] } }),
}));

vi.mock('../theme/ThemeContext.jsx', () => ({
  useThemeMode: () => ({ isDark: false }),
}));

vi.mock('../components/HeaderActionsPortal.jsx', () => ({
  default: ({ children }) => <>{children}</>,
}));

function renderPage() {
  return render(
    <MemoryRouter initialEntries={['/projects/project-1/settings']}>
      <Routes>
        <Route path="/projects/:projectId/settings" element={<ProjectSettings />} />
      </Routes>
    </MemoryRouter>,
  );
}

describe('ProjectSettings', () => {
  beforeEach(() => {
    apiRequest.mockReset();
    apiRequest.mockImplementation(async (path, options) => {
      if (path === '/projects/project-1' && !options) {
        return {
          id: 'project-1',
          name: 'Runtime Project',
          description: '',
          repo_url: 'https://example.com/main.git',
          default_branch: 'main',
          team_id: 'team-1',
          scm_provider_id: 'provider-1',
          resource_version: 7,
          repositories: [{
            alias: 'main',
            repo_url: 'https://example.com/main.git',
            default_branch: 'main',
          }],
        };
      }
      if (path === '/projects/project-1' && options?.method === 'PATCH') {
        return {
          id: 'project-1',
          name: 'Runtime Project',
          description: '',
          team_id: 'team-1',
          resource_version: 8,
          ...JSON.parse(options.body),
        };
      }
      if (path === '/settings/scm-providers' && !options) {
        return [
          {
            id: 'provider-1',
            name: 'Example Cloud',
            scm_provider: 'github',
            api_base_url: 'https://api.example.com',
            username: 'git-bot',
            token_masked: true,
          },
          {
            id: 'provider-2',
            name: 'Bitbucket Server',
            scm_provider: 'bitbucket',
            api_base_url: 'https://api.example.com/rest/api/1.0',
            username: 'bb-bot',
            token_masked: true,
          },
        ];
      }
      if (path === '/projects/project-1/publication-templates' && !options) {
        return {
          project_id: 'project-1',
          publish_commit_message_template: 'Commit ${run.id}',
          publish_pr_title_template: 'Title ${run.id}',
          publish_pr_body_template: 'Body ${run.feature_request}',
          human_approval_commit_message_template: 'Approve ${gate.id}',
          publish_commit_message_is_default: true,
          publish_pr_title_is_default: true,
          publish_pr_body_is_default: true,
          human_approval_commit_message_is_default: true,
        };
      }
      if (path === '/projects/project-1/publication-templates' && options?.method === 'PUT') {
        return JSON.parse(options.body);
      }
      if (path === '/projects/project-1/rules' && !options) {
        return {
          id: 'project-1',
          rules_bootstrap_markdown: '# Team rules',
          project_type: 'MONOREPO',
          repositories: [{
            alias: 'main',
            repo_url: 'https://example.com/main.git',
            default_branch: 'main',
          }],
          generated_repository_rules_markdown: '## Repository rules\n\n- main:\n  - main/AGENTS.md\n',
          resource_version: 12,
        };
      }
      throw new Error(`Unexpected API call: ${path}`);
    });
  });

  afterEach(() => {
    vi.clearAllMocks();
    document.body.innerHTML = '';
  });

  it('loads and saves commit message templates', async () => {
    const user = userEvent.setup();
    renderPage();

    await screen.findByRole('heading', { name: 'Commit message templates' });
    expect(apiRequest).toHaveBeenCalledWith('/projects/project-1/publication-templates');

    await user.click(screen.getByRole('button', { name: 'Save' }));

    await waitFor(() => {
      expect(apiRequest).toHaveBeenCalledWith('/projects/project-1/publication-templates', expect.objectContaining({
        method: 'PUT',
        body: JSON.stringify({
          publish_commit_message_template: 'Commit ${run.id}',
          publish_pr_title_template: 'Title ${run.id}',
          publish_pr_body_template: 'Body ${run.feature_request}',
          human_approval_commit_message_template: 'Approve ${gate.id}',
        }),
      }));
    });
  });

  it('opens project rules from the settings subnav', async () => {
    const user = userEvent.setup();
    renderPage();

    await screen.findByRole('heading', { name: 'Commit message templates' });
    await user.click(screen.getByText('Project rules'));

    expect(await screen.findByRole('heading', { name: 'Project rules' })).toBeInTheDocument();
    expect(await screen.findByDisplayValue('# Team rules')).toBeInTheDocument();
    expect(apiRequest).toHaveBeenCalledWith('/projects/project-1/rules');
  });

  it('blocks saving repository settings when repository host does not match selected provider', async () => {
    const user = userEvent.setup();
    renderPage();

    await screen.findByRole('heading', { name: 'Commit message templates' });
    await user.click(screen.getByText('Repositories'));

    expect(await screen.findByDisplayValue('https://example.com/main.git')).toBeInTheDocument();
    fireEvent.change(screen.getByLabelText('Repository URL'), { target: { value: 'https://other.example.com/main.git' } });

    expect(await screen.findByText('Repository host other.example.com does not match selected SCM provider "Example Cloud" hosts: api.example.com, example.com.')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Save' })).toBeDisabled();
    expect(apiRequest.mock.calls.some(([path, options]) => path === '/projects/project-1' && options?.method === 'PATCH')).toBe(false);
  });

  it('saves project repositories from settings', async () => {
    const user = userEvent.setup();
    renderPage();

    await screen.findByRole('heading', { name: 'Commit message templates' });
    await user.click(screen.getByText('Repositories'));

    expect(await screen.findByDisplayValue('https://example.com/main.git')).toBeInTheDocument();

    await user.click(screen.getByText('Repository').closest('button'));
    await user.type(screen.getByLabelText('Repository URL 2'), 'git@example.com:org/api.git');
    await user.tab();
    await user.click(screen.getByRole('button', { name: 'Save' }));

    await waitFor(() => {
      expect(apiRequest).toHaveBeenCalledWith('/projects/project-1', expect.objectContaining({
        method: 'PATCH',
        body: JSON.stringify({
          name: 'Runtime Project',
          description: '',
          repo_url: 'https://example.com/main.git',
          default_branch: 'main',
          team_id: 'team-1',
          scm_provider_id: 'provider-1',
          resource_version: 7,
          repositories: [
            {
              alias: 'main',
              repo_url: 'https://example.com/main.git',
              default_branch: 'main',
            },
            {
              alias: 'api',
              repo_url: 'git@example.com:org/api.git',
              default_branch: 'main',
            },
          ],
        }),
      }));
    });
  });

  it('saves selected SCM provider from repository settings', async () => {
    const user = userEvent.setup();
    renderPage();

    await screen.findByRole('heading', { name: 'Commit message templates' });
    await user.click(screen.getByText('Repositories'));

    expect(await screen.findByText('Example Cloud')).toBeInTheDocument();
    const providerItem = screen.getByText('SCM provider').closest('.ant-form-item');
    fireEvent.mouseDown(within(providerItem).getByRole('combobox'));
    await user.click(await screen.findByText('Bitbucket Server'));
    await user.click(screen.getByRole('button', { name: 'Save' }));

    await waitFor(() => {
      const updateCall = apiRequest.mock.calls.find(([path, options]) => path === '/projects/project-1' && options?.method === 'PATCH');
      expect(updateCall).toBeTruthy();
      expect(JSON.parse(updateCall[1].body)).toMatchObject({
        name: 'Runtime Project',
        description: '',
        repo_url: 'https://example.com/main.git',
        default_branch: 'main',
        team_id: 'team-1',
        scm_provider_id: 'provider-2',
        resource_version: 7,
        repositories: [
          {
            alias: 'main',
            repo_url: 'https://example.com/main.git',
            default_branch: 'main',
          },
        ],
      });
    });
  });
});
