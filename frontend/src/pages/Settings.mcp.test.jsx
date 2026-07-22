import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import Settings, { defaultMcpConfigTemplate } from './Settings.jsx';
import { apiRequest } from '../api/request.js';

vi.mock('../api/request.js', () => ({ apiRequest: vi.fn() }));
vi.mock('../auth/AuthContext.jsx', () => ({
  useAuth: () => ({ user: { roles: ['ADMIN'] } }),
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

function runtimeSettings() {
  return {
    workspace_root: '/tmp/workspace',
    coding_agent: 'qwen',
    ai_timeout_seconds: 900,
    scm_providers: [
      { value: 'github', label: 'GitHub', default_provider: true, default_api_base_url: 'https://api.github.com' },
    ],
  };
}

describe('Settings MCP servers', () => {
  beforeEach(() => {
    apiRequest.mockReset();
    apiRequest.mockImplementation(async (path) => {
      if (path === '/settings/runtime') return runtimeSettings();
      if (path === '/runtime/acp/processes') return { live_processes: 0, max_live_processes: 4, by_agent: {}, processes: [] };
      if (path === '/settings/scm-providers') return [];
      if (path === '/settings/mcp-servers') {
        return [{
          id: 'a7db452d-0c4e-4f15-8d49-37198d029601',
          canonical_name: 'github',
          description: 'Repository context',
          enabled: true,
          transport: 'STDIO',
          config: { command: 'npx', args: ['-y', '@modelcontextprotocol/server-github'] },
          required_env: ['GITHUB_TOKEN'],
          resource_version: 1,
        }];
      }
      throw new Error(`Unexpected API path: ${path}`);
    });
  });

  it('lists configured MCP servers in settings', async () => {
    const user = userEvent.setup();
    render(
      <MemoryRouter initialEntries={['/settings']}>
        <Settings />
      </MemoryRouter>,
    );

    await user.click(await screen.findByText('MCP Servers'));

    expect(await screen.findByText('github')).toBeInTheDocument();
    expect(screen.getByText('Repository context')).toBeInTheDocument();
    expect(screen.getByText('GITHUB_TOKEN')).toBeInTheDocument();
  });

  it('uses backend-compatible HTTP config template', () => {
    const config = JSON.parse(defaultMcpConfigTemplate('HTTP'));

    expect(config).toEqual({
      url: 'https://mcp.example.com',
      bearer_token_env_var: 'MCP_TOKEN',
      static_headers: {},
      env_headers: {},
    });
    expect(config).not.toHaveProperty('headers');
    expect(config).not.toHaveProperty('env_vars');
  });
});
