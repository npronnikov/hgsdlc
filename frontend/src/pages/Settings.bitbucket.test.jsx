import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import Settings, { defaultAgentLaunchCommand } from './Settings.jsx';
import { apiRequest } from '../api/request.js';

const authState = {
  user: { roles: ['ADMIN'] },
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

describe('Settings Git provider selection', () => {
  beforeEach(() => {
    authState.user = { roles: ['ADMIN'] };
    apiRequest.mockReset();
    apiRequest.mockImplementation(async (path, options = {}) => {
      if (path === '/settings/runtime') {
        return {
          workspace_root: '/tmp/workspace',
          coding_agent: 'qwen',
          ai_timeout_seconds: 900,
          allow_parallel_runs: true,
          prompt_language: 'en',
          agent_launch_command: 'qwen --model {{MODEL}} {{PROMPT}}',
          agent_init_command: 'qwen -p "/init"',
          agent_settings_json: '',
          agent_settings_json_enabled: false,
          agent_login_shell_enabled: true,
          catalog_repo_url: 'https://bitbucket.example.com/scm/PRJ/catalog.git',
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
      if (path === '/settings/catalog') {
        return JSON.parse(options.body);
      }
      throw new Error(`Unexpected API path: ${path}`);
    });
  });

  afterEach(() => {
    vi.clearAllMocks();
    document.body.innerHTML = '';
  });

  it('allows selecting Bitbucket Server in Git settings and submits it', async () => {
    const user = userEvent.setup();
    renderPage();

    await user.click(await screen.findByText('Git Settings'));
    await user.click(screen.getByRole('combobox'));
    await user.click(await screen.findByText('Bitbucket Server'));
    await user.click(screen.getByRole('button', { name: 'Save' }));

    const catalogRequest = apiRequest.mock.calls.find(([path]) => path === '/settings/catalog');
    expect(catalogRequest).toBeTruthy();
    expect(JSON.parse(catalogRequest[1].body)).toMatchObject({
      scm_provider: 'bitbucket',
      scm_api_base_url: '',
    });
  });

  it('loads the native GigaCode ACP launch command by default', async () => {
    expect(defaultAgentLaunchCommand('gigacode')).toBe('gigacode --acp');
  });
});
