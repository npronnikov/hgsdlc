import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import Settings, { defaultAgentLaunchCommand } from './Settings.jsx';
import { apiRequest } from '../api/request.js';

const authState = {
  user: { roles: ['ADMIN'] },
};

vi.mock('../api/request.js', () => ({ apiRequest: vi.fn() }));
vi.mock('../ui/notifications.js', () => ({
  message: {
    success: vi.fn(),
    error: vi.fn(),
    warning: vi.fn(),
    errorFrom: vi.fn(),
  },
}));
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

describe('Settings Git provider selection', () => {
  let catalogProviderId;

  beforeEach(() => {
    authState.user = { roles: ['ADMIN'] };
    catalogProviderId = 'provider-1';
    apiRequest.mockReset();
    apiRequest.mockImplementation(async (path, options = {}) => {
      if (path === '/settings/runtime') {
        return {
          workspace_root: '/tmp/workspace',
          coding_agent: 'qwen',
          ai_timeout_seconds: 900,
          allow_parallel_runs: true,
          prompt_language: 'en',
          agent_launch_command: 'qwen --acp',
          agent_init_command: 'qwen -p "/init"',
          agent_settings_json: '',
          agent_settings_json_enabled: false,
          agent_login_shell_enabled: true,
          catalog_repo_url: 'https://bitbucket.example.com/scm/PRJ/catalog.git',
          catalog_default_branch: 'main',
          catalog_verify_checksum: true,
          catalog_scm_provider_id: catalogProviderId,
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
      if (path === '/settings/scm-providers') {
        return [
          {
            id: 'provider-1',
            name: 'GitHub Enterprise',
            scm_provider: 'github',
            api_base_url: 'https://github.example.com/api/v3',
            username: 'git-bot',
            token_masked: true,
          },
          {
            id: 'provider-2',
            name: 'Bitbucket Server',
            scm_provider: 'bitbucket',
            api_base_url: 'https://bitbucket.example.com/rest/api/1.0',
            username: 'bb-bot',
            token_masked: true,
          },
        ];
      }
      if (path === '/settings/catalog') {
        return JSON.parse(options.body);
      }
      if (path === '/projects') {
        return [
          {
            id: 'project-1',
            name: 'Runtime Project',
            scm_provider_id: 'provider-1',
          },
          {
            id: 'project-2',
            name: 'Other Project',
            scm_provider_id: 'provider-2',
          },
        ];
      }
      if (path === '/settings/scm-providers/provider-1' && options.method === 'DELETE') {
        return null;
      }
      throw new Error(`Unexpected API path: ${path}`);
    });
  });

  afterEach(() => {
    vi.clearAllMocks();
    document.body.innerHTML = '';
  });

  it('allows selecting a configured provider for catalog settings', async () => {
    const user = userEvent.setup();
    renderPage();

    await user.click(await screen.findByText('Catalog Settings'));
    await user.click(screen.getByRole('combobox'));
    await user.click(await screen.findByText('Bitbucket Server'));
    await user.click(screen.getByRole('button', { name: 'Save' }));

    const catalogRequest = apiRequest.mock.calls.find(([path]) => path === '/settings/catalog');
    expect(catalogRequest).toBeTruthy();
    expect(JSON.parse(catalogRequest[1].body)).toMatchObject({
      catalog_scm_provider_id: 'provider-2',
    });
  });

  it('requires selecting a provider for catalog settings', async () => {
    const user = userEvent.setup();
    catalogProviderId = '';
    renderPage();

    await user.click(await screen.findByText('Catalog Settings'));
    expect(within(screen.getByText('SCM provider').parentElement).getByText('*')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Save' }));

    expect(await screen.findByText('Select SCM provider')).toBeInTheDocument();
    expect(apiRequest.mock.calls.some(([path]) => path === '/settings/catalog')).toBe(false);
  });

  it('renders configured SCM providers in Git settings', async () => {
    const user = userEvent.setup();
    renderPage();

    await user.click(await screen.findByText('Git Settings'));

    expect(await screen.findByText('GitHub Enterprise')).toBeInTheDocument();
    expect(screen.getAllByText('Bitbucket Server').length).toBeGreaterThan(0);
    expect(screen.getAllByText('https://github.example.com/api/v3').length).toBeGreaterThan(0);
    expect(screen.queryByText('token saved')).not.toBeInTheDocument();
    expect(screen.getAllByText('********').length).toBeGreaterThan(0);
  });

  it('renders Add SCM provider before Save in the Git settings header', async () => {
    const user = userEvent.setup();
    renderPage();

    await user.click(await screen.findByText('Git Settings'));

    const addProviderButton = screen.getByRole('button', { name: 'Add SCM provider' });
    const saveButton = screen.getByRole('button', { name: 'Save' });
    const headerActions = saveButton.closest('.ant-space');

    expect(headerActions).toContainElement(addProviderButton);
    expect([...headerActions.querySelectorAll('button')]).toEqual([addProviderButton, saveButton]);

    await user.click(addProviderButton);
    expect(screen.getByRole('dialog')).toHaveTextContent('Add SCM provider');
  });

  it('prefills API base URL when selecting SCM provider type', async () => {
    const user = userEvent.setup();
    renderPage();

    await user.click(await screen.findByText('Git Settings'));
    await user.click(screen.getByRole('button', { name: 'Add SCM provider' }));
    const modal = screen.getByRole('dialog');
    expect(within(modal).getByLabelText('API base URL')).toHaveValue('https://api.github.com');

    const providerField = within(modal).getByLabelText('SCM provider');
    await user.click(providerField);
    await user.click(await screen.findByText('GitVerse'));

    expect(within(modal).getByLabelText('API base URL')).toHaveValue('https://api.gitverse.ru');
  });

  it('uses masked API token placeholder when editing a provider with saved token', async () => {
    const user = userEvent.setup();
    renderPage();

    await user.click(await screen.findByText('Git Settings'));
    const providerRow = (await screen.findByText('GitHub Enterprise')).closest('details');
    await user.click(within(providerRow).getByRole('button', { name: 'Edit' }));
    const modal = screen.getByRole('dialog');
    const tokenField = within(modal).getByLabelText('API token');

    expect(tokenField).toHaveValue('********');
    expect(modal.querySelector('.ant-input-password-icon')).toBeNull();

    await user.click(within(modal).getByRole('button', { name: 'Save' }));

    await waitFor(() => {
      expect(apiRequest).toHaveBeenCalledWith('/settings/scm-providers/provider-1', expect.objectContaining({
        method: 'PATCH',
        body: expect.any(String),
      }));
    });
    const updateCall = apiRequest.mock.calls.find(([path, options]) => (
      path === '/settings/scm-providers/provider-1' && options?.method === 'PATCH'
    ));
    expect(JSON.parse(updateCall[1].body)).toMatchObject({
      api_token: null,
    });
  });

  it('confirms deleting an SCM provider and warns about dependent projects and catalog', async () => {
    renderPage();

    fireEvent.click(await screen.findByText('Git Settings'));
    const providerRow = (await screen.findByText('GitHub Enterprise')).closest('details');
    fireEvent.click(within(providerRow).getByRole('button', { name: 'Delete' }));

    expect(await screen.findByText('Delete SCM provider')).toBeInTheDocument();
    expect(await screen.findByText('Runtime Project')).toBeInTheDocument();
    expect(screen.getByText('Catalog Settings uses this provider.')).toBeInTheDocument();
    expect(screen.getByText(/assign another provider/i)).toBeInTheDocument();

    const modal = screen.getByRole('dialog');
    const confirmDeleteButton = within(modal).getByRole('button', { name: 'Delete' });
    await waitFor(() => {
      expect(confirmDeleteButton).not.toBeDisabled();
    });
    fireEvent.click(confirmDeleteButton);

    await waitFor(() => {
      expect(apiRequest).toHaveBeenCalledWith('/settings/scm-providers/provider-1', { method: 'DELETE' });
    });
    await waitFor(() => {
      expect(document.querySelectorAll('details')).toHaveLength(1);
    });
  });

  it('loads the native GigaCode ACP launch command by default', async () => {
    expect(defaultAgentLaunchCommand('gigacode')).toBe('gigacode --acp');
  });

  it('loads the native OpenCode ACP launch command by default', async () => {
    expect(defaultAgentLaunchCommand('opencode')).toBe('opencode acp');
  });
});
