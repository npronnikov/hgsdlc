import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import Settings from './Settings.jsx';
import { apiRequest } from '../api/request.js';

const authState = {
  user: { roles: ['TEAM_MEMBER'] },
};

vi.mock('../api/request.js', () => ({ apiRequest: vi.fn() }));
vi.mock('../auth/AuthContext.jsx', () => ({
  useAuth: () => authState,
}));
vi.mock('../theme/ThemeContext.jsx', () => ({
  useThemeMode: () => ({ isDark: false }),
}));
vi.mock('../components/HeaderActionsPortal.jsx', () => ({
  default: ({ children }) => <>{children}</>,
}));
vi.mock('@monaco-editor/react', () => ({
  default: ({ value = '', onChange }) => (
    <textarea
      aria-label="monaco-editor"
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

function renderPage() {
  return render(
    <MemoryRouter initialEntries={['/settings']}>
      <Settings />
    </MemoryRouter>,
  );
}

describe('Settings read-only mode for non-admin users', () => {
  const originalGetComputedStyle = window.getComputedStyle;

  beforeEach(() => {
    authState.user = { roles: ['TEAM_MEMBER'] };
    apiRequest.mockReset();
    window.getComputedStyle = (element) => originalGetComputedStyle(element);
    apiRequest.mockImplementation(async (path) => {
      if (path === '/settings/runtime') {
        return {
          workspace_root: '/tmp/workspace',
          coding_agent: 'qwen',
          ai_timeout_seconds: 900,
          allow_parallel_runs: true,
          prompt_language: 'en',
          agent_launch_command: 'qwen --acp',
          agent_settings_json: '{\n  "agent": "qwen"\n}',
          agent_settings_json_enabled: true,
          agent_login_shell_enabled: true,
          catalog_repo_url: 'https://github.com/npronnikov/catalog.git',
          catalog_default_branch: 'main',
          catalog_verify_checksum: true,
          git_username: 'git-bot',
          scm_provider: 'github',
          scm_api_base_url: 'https://api.github.com',
          scm_api_token: 'secret',
          local_git_username: 'hgsdlc',
          local_git_email: 'hgsdlc@example.com',
          scm_providers: [
            { value: 'github', label: 'GitHub', default_provider: true, default_api_base_url: 'https://api.github.com' },
            { value: 'gitea', label: 'GitVerse', default_provider: false, default_api_base_url: 'https://api.gitverse.ru' },
            { value: 'bitbucket', label: 'Bitbucket Server', default_provider: false, default_api_base_url: '' },
          ],
        };
      }
      if (path === '/settings/api-keys') {
        return [];
      }
      if (path === '/projects') {
        return [];
      }
      if (path === '/webhooks/settings') {
        return { inbound_enabled: true, outbound_enabled: true };
      }
      if (path === '/webhooks/outbound') {
        return [];
      }
      if (path === '/webhooks/inbound') {
        return [];
      }
      throw new Error(`Unexpected API path: ${path}`);
    });
  });

  afterEach(() => {
    vi.clearAllMocks();
    window.getComputedStyle = originalGetComputedStyle;
    document.body.innerHTML = '';
  });

  it('disables settings actions and controls across all sections for non-admin roles', async () => {
    const user = userEvent.setup();
    renderPage();

    expect(await screen.findByRole('button', { name: 'Save' })).toBeDisabled();
    expect(screen.getByDisplayValue('/tmp/workspace')).toBeDisabled();
    expect(screen.queryByText('Init command')).not.toBeInTheDocument();
    expect(screen.queryByText('Rules policy')).not.toBeInTheDocument();
    expect(screen.queryByText('Agent Settings JSON')).not.toBeInTheDocument();
    expect(screen.queryByText('Enable settings.json initialization')).not.toBeInTheDocument();

    await user.click(screen.getByText('API Keys Settings'));
    expect(await screen.findByRole('button', { name: 'Generate API Key' })).toBeDisabled();

    await user.click(screen.getByText('Webhooks Settings'));
    expect(await screen.findByRole('button', { name: 'Save' })).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Add outgoing hook' })).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Add incoming hook' })).toBeDisabled();
    await waitFor(() => {
      expect(screen.getAllByRole('switch').every((element) => element.hasAttribute('disabled'))).toBe(true);
    });

    await user.click(screen.getByText('System Cleanup'));
    expect(await screen.findByRole('button', { name: 'Preview' })).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Delete' })).toBeDisabled();
  });

  it('shows allowed project names from the api keys payload without depending on /projects', async () => {
    const user = userEvent.setup();
    const projectId = '7f6d7e4b-2aa8-4c60-8f4b-8f8e3d2a9c11';
    apiRequest.mockImplementation(async (path) => {
      if (path === '/settings/runtime') {
        return {
          workspace_root: '/tmp/workspace',
          coding_agent: 'qwen',
          ai_timeout_seconds: 900,
          scm_providers: [
            { value: 'github', label: 'GitHub', default_provider: true, default_api_base_url: 'https://api.github.com' },
            { value: 'gitea', label: 'GitVerse', default_provider: false, default_api_base_url: 'https://api.gitverse.ru' },
            { value: 'bitbucket', label: 'Bitbucket Server', default_provider: false, default_api_base_url: '' },
          ],
        };
      }
      if (path === '/settings/api-keys') {
        return [{
          id: '0fd7ed96-ef3f-458b-a0e4-b1ac5f167000',
          name: 'CI key',
          key_prefix: 'abc12345',
          expires_at: '2026-07-03T00:00:00Z',
          revoked_at: null,
          last_used_at: null,
          created_at: '2026-07-02T00:00:00Z',
          created_by: 'admin',
          allowed_project_ids: [projectId],
          allowed_projects: [{ id: projectId, name: 'Roadmap' }],
        }];
      }
      if (path === '/projects') {
        throw new Error('projects endpoint should not be used for api key name resolution');
      }
      if (path === '/webhooks/settings') {
        return { inbound_enabled: true, outbound_enabled: true };
      }
      if (path === '/webhooks/outbound') {
        return [];
      }
      if (path === '/webhooks/inbound') {
        return [];
      }
      throw new Error(`Unexpected API path: ${path}`);
    });

    renderPage();
    await user.click(await screen.findByText('API Keys Settings'));

    expect(await screen.findByText('Roadmap')).toBeInTheDocument();
  });
});
