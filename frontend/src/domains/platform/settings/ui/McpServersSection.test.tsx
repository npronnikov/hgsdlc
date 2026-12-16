import { fireEvent, render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { apiRequest, type ApiRequestOptions } from '@shared/index';
import { McpServersSection } from './McpServersSection';

vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  return {
    ...actual,
    apiRequest: vi.fn(),
    configureMonacoThemes: vi.fn(),
    message: {
      success: vi.fn(),
      error: vi.fn(),
      errorFrom: vi.fn(),
    },
  };
});

// Локальный monaco-бандл в jsdom не грузим: гейт обёрток открывается сразу
vi.mock('@shared/lib/monacoBootstrap', () => ({
  ensureMonaco: () => Promise.resolve({}),
  isMonacoReady: () => true,
}));
vi.mock('@monaco-editor/react', () => ({
  default: ({ value = '', onChange }: { value?: string; onChange?: (value: string) => void }) => (
    <textarea
      aria-label="monaco-editor"
      value={value}
      onChange={(event) => onChange?.(event.target.value)}
    />
  ),
}));

function setupHeaderRoot(): void {
  const root = document.createElement('div');
  root.id = 'hg-header-actions-root';
  document.body.appendChild(root);
}

function removeHeaderRoot(): void {
  document.getElementById('hg-header-actions-root')?.remove();
}

describe('McpServersSection', () => {
  beforeEach(() => {
    setupHeaderRoot();
    vi.mocked(apiRequest).mockReset();
    vi.mocked(apiRequest).mockImplementation(async (path: string) => {
      if (path === '/settings/mcp-servers') {
        return [{
          id: 'server-1',
          canonical_name: 'github',
          description: 'Repository context',
          enabled: true,
          transport: 'STDIO',
          config: {
            connection: {
              type: 'LOCAL_COMMAND',
              command: 'npx',
              args: ['-y', '@modelcontextprotocol/server-github'],
              cwd: '${PROJECT_ROOT}',
            },
            environment: [
              {
                name: 'GITHUB_TOKEN',
                value: {
                  kind: 'SECRET',
                  secret_id: '00000000-0000-0000-0000-000000000001',
                },
              },
            ],
          },
          required_env: ['GITHUB_TOKEN'],
          resource_version: 1,
        }];
      }
      throw new Error(`Unexpected API path: ${path}`);
    });
  });

  afterEach(() => {
    removeHeaderRoot();
  });

  it('shows inherited servers read-only and sends project changes to its endpoint', async () => {
    vi.mocked(apiRequest).mockImplementation(async (path: string, options?: ApiRequestOptions) => {
      if (path === '/projects/project-a/mcp-servers' && !options) {
        return [
          { id: 'global', canonical_name: 'github', enabled: true, transport: 'STDIO',
            scope: 'GLOBAL', shadowed: true, resource_version: 0, config: {} },
          { id: 'local', canonical_name: 'github', enabled: true, transport: 'STDIO',
            scope: 'PROJECT', shadowed: false, resource_version: 0, config: {} },
        ];
      }
      if (path === '/projects/project-a/mcp-servers/local/enabled' && options?.method === 'PATCH') {
        return { id: 'local', canonical_name: 'github', enabled: false, transport: 'STDIO',
          scope: 'PROJECT', resource_version: 1, config: {} };
      }
      throw new Error(`Unexpected API path: ${path}`);
    });
    render(<McpServersSection readOnly={false} projectId="project-a" />);

    expect(await screen.findByText('Overridden')).toBeInTheDocument();
    const switches = screen.getAllByRole('switch');
    expect(switches[0]).toBeDisabled();
    expect(switches[1]).toBeEnabled();
    await userEvent.setup().click(switches[1]!);
    expect(apiRequest).toHaveBeenCalledWith('/projects/project-a/mcp-servers/local/enabled',
      expect.objectContaining({ method: 'PATCH' }));
  });

  it('renders table columns with server metadata and transport values', async () => {
    render(<McpServersSection readOnly={false} />);

    await screen.findByText('github');

    expect(screen.getByRole('columnheader', { name: 'Server name' })).toBeInTheDocument();
    expect(screen.getByRole('columnheader', { name: 'Connection type' })).toBeInTheDocument();
    expect(screen.getByRole('columnheader', { name: 'Command / endpoint' })).toBeInTheDocument();
    expect(screen.getByRole('columnheader', { name: 'Description' })).toBeInTheDocument();
    expect(screen.queryByRole('columnheader', { name: 'Environment' })).not.toBeInTheDocument();
    expect(screen.queryByRole('columnheader', { name: 'Name' })).not.toBeInTheDocument();
    expect(screen.queryByRole('columnheader', { name: 'Transport' })).not.toBeInTheDocument();
    expect(screen.queryByRole('columnheader', { name: 'Required env' })).not.toBeInTheDocument();
    expect(screen.getByText('STDIO')).toBeInTheDocument();
    expect(screen.getByText('npx -y @modelcontextprotocol/server-github')).toBeInTheDocument();
    expect(screen.getByText('Repository context')).toBeInTheDocument();
    expect(screen.queryByText('GITHUB_TOKEN')).not.toBeInTheDocument();

    ['Server name', 'Connection type', 'Command / endpoint', 'Description', 'Enabled'].forEach((header) => {
      expect(screen.getByRole('columnheader', { name: header })).toHaveStyle({ textAlign: 'center' });
    });
    ['github', 'STDIO', 'npx -y @modelcontextprotocol/server-github', 'Repository context'].forEach((value) => {
      expect(screen.getByRole('cell', { name: value })).toHaveStyle({ textAlign: 'center' });
    });
  });

  it('opens the constructor from the server definitions section', async () => {
    const user = userEvent.setup();
    render(<McpServersSection readOnly={false} />);

    const createButton = await screen.findByRole('button', { name: 'New MCP server' });
    expect(createButton.parentElement).toContainElement(screen.getByRole('heading', { name: 'Server Definitions' }));
    expect(document.getElementById('hg-header-actions-root')).not.toContainElement(createButton);
    await user.click(createButton);
    const dialog = await screen.findByRole('dialog');

    expect(within(dialog).getByLabelText('Server name')).toBeInTheDocument();
    expect(within(dialog).getByLabelText('Connection type')).toBeInTheDocument();
    expect(within(dialog).getByText('STDIO')).toBeInTheDocument();
    expect(within(dialog).queryByText('Local command')).not.toBeInTheDocument();
    expect(within(dialog).getByText('Arguments')).toBeInTheDocument();
    expect(within(dialog).getByText('Environment')).toBeInTheDocument();
    expect(within(dialog).getByText('Custom fields')).toBeInTheDocument();
    expect(within(dialog).getByLabelText('Command')).toHaveValue('');
    expect(within(dialog).queryByLabelText('Working directory')).not.toBeInTheDocument();
    expect(within(screen.getByTestId('mcp-arguments-section')).queryByDisplayValue('-y')).not.toBeInTheDocument();
    expect(within(screen.getByTestId('mcp-arguments-section')).queryByDisplayValue('@modelcontextprotocol/server-github')).not.toBeInTheDocument();
    expect(within(dialog).queryByLabelText('monaco-editor')).not.toBeInTheDocument();
    expect(within(dialog).queryByText('Enabled')).not.toBeInTheDocument();
  });

  it('adds arguments, environment, and custom fields without placeholders', async () => {
    const user = userEvent.setup();
    render(<McpServersSection readOnly={false} />);

    await user.click(await screen.findByRole('button', { name: 'New MCP server' }));
    await user.click(screen.getByRole('button', { name: /Add argument/ }));
    await user.click(screen.getByRole('button', { name: /Add env/ }));
    await user.click(screen.getByRole('button', { name: /Add field/ }));

    expect(within(screen.getByTestId('mcp-arguments-section')).queryByPlaceholderText('-y')).not.toBeInTheDocument();
    expect(within(screen.getByTestId('mcp-environment-section')).queryByPlaceholderText('GITHUB_TOKEN')).not.toBeInTheDocument();
    expect(within(screen.getByTestId('mcp-environment-section')).queryByPlaceholderText('Value')).not.toBeInTheDocument();
    expect(within(screen.getByTestId('mcp-custom-fields-section')).queryByPlaceholderText('timeout')).not.toBeInTheDocument();
    expect(within(screen.getByTestId('mcp-custom-fields-section')).queryByPlaceholderText('Value')).not.toBeInTheDocument();
  });

  it('shows line numbers in the editable generated JSON preview', async () => {
    const user = userEvent.setup();
    render(<McpServersSection readOnly={false} />);

    await user.click(await screen.findByRole('button', { name: 'New MCP server' }));
    const preview = await screen.findByLabelText('Generated JSON preview');

    const lineNumbers = within(screen.getByTestId('mcp-json-preview-line-numbers')).getAllByText(/^\d+$/);
    expect(lineNumbers.length).toBe((preview as HTMLTextAreaElement).value.split('\n').length);
    expect(lineNumbers[0]).toHaveTextContent('1');
  });

  it('renders selected coding agent preview through the backend renderer', async () => {
    const user = userEvent.setup();
    vi.mocked(apiRequest).mockImplementation(async (path: string, options?: ApiRequestOptions) => {
      if (path === '/settings/mcp-servers') {
        return [];
      }
      if (path === '/settings/mcp-servers/render-preview' && options?.method === 'POST') {
        return {
          coding_agent: 'codex',
          format: 'toml',
          path: '.codex-home/config.toml',
          content: '[mcp_servers.filesystem]\ncommand = "uvx"\n',
          additional_cli_args: [],
        };
      }
      throw new Error(`Unexpected API path: ${path}`);
    });
    render(<McpServersSection readOnly={false} />);

    await user.click(await screen.findByRole('button', { name: 'New MCP server' }));
    await user.clear(screen.getByLabelText('Server name'));
    await user.paste('filesystem');
    await user.clear(screen.getByLabelText('Command'));
    await user.paste('uvx');
    await user.click(screen.getByRole('combobox', { name: 'Preview mode' }));
    await user.click(await screen.findByText('Codex'));

    expect(await screen.findByText('.codex-home/config.toml')).toBeInTheDocument();
    const preview = screen.getByLabelText('Generated config preview');
    expect(preview).toHaveValue('[mcp_servers.filesystem]\ncommand = "uvx"\n');
    expect(preview).toHaveAttribute('readonly');
    const previewCall = vi.mocked(apiRequest).mock.calls.find(
      ([path, options]) => path === '/settings/mcp-servers/render-preview' && options?.method === 'POST',
    );
    expect(previewCall).toBeTruthy();
    expect(JSON.parse(String(previewCall?.[1]?.body))).toMatchObject({
      coding_agent: 'codex',
      canonical_name: 'filesystem',
      config: {
        connection: {
          type: 'LOCAL_COMMAND',
          command: 'uvx',
        },
      },
    });
  });

  it('masks stored secret values when editing a server and keeps secret_id in JSON', async () => {
    const user = userEvent.setup();
    render(<McpServersSection readOnly={false} />);

    await screen.findByText('github');
    await user.click(screen.getByRole('button', { name: 'Edit' }));

    const environmentSection = screen.getByTestId('mcp-environment-section');
    const secretValueInput = within(environmentSection).getByDisplayValue('********');

    expect(secretValueInput).toHaveAttribute('type', 'password');
    expect(within(environmentSection).queryByLabelText(/eye/i)).not.toBeInTheDocument();
    expect(JSON.parse((screen.getByLabelText('Generated JSON preview') as HTMLTextAreaElement).value).environment[0].value).toEqual({
      kind: 'SECRET',
      secret_id: '00000000-0000-0000-0000-000000000001',
    });
  });

  it('updates constructor fields when generated JSON preview is edited', async () => {
    const user = userEvent.setup();
    render(<McpServersSection readOnly={false} />);

    await user.click(await screen.findByRole('button', { name: 'New MCP server' }));
    const preview = await screen.findByLabelText('Generated JSON preview');

    fireEvent.change(preview, { target: { value: JSON.stringify({
      connection: {
        type: 'LOCAL_COMMAND',
        command: 'uvx',
        args: ['mcp-server'],
        cwd: '${PROJECT_ROOT}/tools',
        timeout: '30',
      },
      environment: [
        { name: 'API_TOKEN', value: { kind: 'SECRET', secret_id: '00000000-0000-0000-0000-000000000002' } },
      ],
    }) } });

    expect(screen.getByLabelText('Command')).toHaveValue('uvx');
    expect(screen.queryByLabelText('Working directory')).not.toBeInTheDocument();
    expect(within(screen.getByTestId('mcp-arguments-section')).getByDisplayValue('mcp-server')).toBeInTheDocument();
    expect(within(screen.getByTestId('mcp-environment-section')).getByDisplayValue('API_TOKEN')).toBeInTheDocument();
    expect(within(screen.getByTestId('mcp-custom-fields-section')).getByDisplayValue('cwd')).toBeInTheDocument();
    expect(within(screen.getByTestId('mcp-custom-fields-section')).getByDisplayValue('${PROJECT_ROOT}/tools')).toBeInTheDocument();
    expect(within(screen.getByTestId('mcp-custom-fields-section')).getByDisplayValue('timeout')).toBeInTheDocument();
  });

  it('preserves server metadata when generated JSON preview is edited', async () => {
    const user = userEvent.setup();
    render(<McpServersSection readOnly={false} />);

    await screen.findByText('github');
    await user.click(screen.getByRole('button', { name: 'Edit' }));
    const preview = screen.getByLabelText('Generated JSON preview');

    fireEvent.change(preview, { target: { value: JSON.stringify({
      connection: {
        type: 'LOCAL_COMMAND',
        command: 'uvx',
      },
    }) } });

    expect(screen.getByLabelText('Server name')).toHaveValue('github');
    expect(screen.getByLabelText('Description')).toHaveValue('Repository context');
    expect(screen.getByLabelText('Command')).toHaveValue('uvx');
  });

  it('sends the saved server id when testing a stored bearer secret', async () => {
    const user = userEvent.setup();
    vi.mocked(apiRequest).mockImplementation(async (path: string, options?: ApiRequestOptions) => {
      if (path === '/settings/mcp-servers' && !options) {
        return [{
          id: 'server-gitverse',
          canonical_name: 'gitverse',
          enabled: true,
          transport: 'STREAMABLE_HTTP',
          config: {
            connection: {
              type: 'STREAMABLE_HTTP',
              url: 'https://mcp.gitverse.ru',
              auth: {
                type: 'BEARER',
                token: { kind: 'SECRET', secret_id: '00000000-0000-0000-0000-000000000001' },
              },
            },
          },
          required_env: [],
          resource_version: 2,
        }];
      }
      if (path === '/settings/mcp-servers/test-connection' && options?.method === 'POST') {
        return { status: 'OK', mode: 'LEGACY', protocol_version: '2024-11-05', error_code: 'NONE', message: null };
      }
      throw new Error(`Unexpected API path: ${path}`);
    });
    render(<McpServersSection readOnly={false} />);

    await screen.findByText('gitverse');
    await user.click(screen.getByRole('button', { name: 'Edit' }));
    await user.click(screen.getByTestId('mcp-test-connection'));

    expect(await screen.findByText('Connection successful (mode LEGACY, protocol 2024-11-05)')).toBeInTheDocument();
    const testCall = vi.mocked(apiRequest).mock.calls.find(
      ([path, options]) => path === '/settings/mcp-servers/test-connection' && options?.method === 'POST',
    );
    expect(JSON.parse(String(testCall?.[1]?.body))).toMatchObject({
      canonical_name: 'gitverse',
      server_id: 'server-gitverse',
      config: {
        connection: {
          auth: {
            token: { kind: 'SECRET', secret_id: '00000000-0000-0000-0000-000000000001' },
          },
        },
      },
    });
  });

  it('keeps the stored bearer secret when only the description changes', async () => {
    const user = userEvent.setup();
    vi.mocked(apiRequest).mockImplementation(async (path: string, options?: ApiRequestOptions) => {
      if (path === '/settings/mcp-servers' && !options) {
        return [{
          id: 'server-gitverse',
          canonical_name: 'gitverse',
          description: 'Old description',
          enabled: true,
          transport: 'STREAMABLE_HTTP',
          config: {
            connection: {
              type: 'STREAMABLE_HTTP',
              url: 'https://mcp.gitverse.ru',
              auth: {
                type: 'BEARER',
                token: { kind: 'SECRET', secret_id: '00000000-0000-0000-0000-000000000001' },
              },
            },
          },
          required_env: [],
          resource_version: 2,
        }];
      }
      if (path === '/settings/mcp-servers/server-gitverse' && options?.method === 'PUT') {
        const payload = JSON.parse(String(options.body));
        return {
          ...payload,
          id: 'server-gitverse',
          transport: 'STREAMABLE_HTTP',
          required_env: [],
          resource_version: 3,
        };
      }
      throw new Error(`Unexpected API path: ${path}`);
    });
    render(<McpServersSection readOnly={false} />);

    await screen.findByText('gitverse');
    await user.click(screen.getByRole('button', { name: 'Edit' }));
    await user.clear(screen.getByLabelText('Description'));
    await user.type(screen.getByLabelText('Description'), 'New description');
    await user.click(screen.getByRole('button', { name: 'Save' }));

    const updateCall = vi.mocked(apiRequest).mock.calls.find(
      ([path, options]) => path === '/settings/mcp-servers/server-gitverse' && options?.method === 'PUT',
    );
    expect(updateCall).toBeTruthy();
    expect(JSON.parse(String(updateCall?.[1]?.body))).toMatchObject({
      description: 'New description',
      config: {
        connection: {
          auth: {
            token: { kind: 'SECRET', secret_id: '00000000-0000-0000-0000-000000000001' },
          },
        },
      },
    });
  });

  it('submits constructor values as structured MCP config', async () => {
    const user = userEvent.setup();
    vi.mocked(apiRequest).mockImplementation(async (path: string, options?: ApiRequestOptions) => {
      if (path === '/settings/mcp-servers' && !options) {
        return [];
      }
      if (path === '/settings/mcp-servers' && options?.method === 'POST') {
        const body = typeof options.body === 'string' ? options.body : '{}';
        return {
          id: 'server-2',
          canonical_name: 'filesystem',
          description: null,
          enabled: true,
          transport: 'STDIO',
          config: JSON.parse(body).config,
          required_env: [],
          resource_version: 1,
        };
      }
      throw new Error(`Unexpected API path: ${path}`);
    });
    render(<McpServersSection readOnly={false} />);

    await user.click(await screen.findByRole('button', { name: 'New MCP server' }));
    await user.clear(screen.getByLabelText('Server name'));
    await user.type(screen.getByLabelText('Server name'), 'filesystem');
    await user.clear(screen.getByLabelText('Command'));
    await user.type(screen.getByLabelText('Command'), 'uvx');
    await user.click(screen.getByRole('button', { name: 'Add' }));

    const postCall = vi.mocked(apiRequest).mock.calls.find(
      ([path, options]) => path === '/settings/mcp-servers' && options?.method === 'POST',
    );
    expect(postCall).toBeTruthy();
    expect(JSON.parse(String(postCall?.[1]?.body))).toMatchObject({
      canonical_name: 'filesystem',
      enabled: true,
      config: {
        connection: {
          type: 'LOCAL_COMMAND',
          command: 'uvx',
        },
      },
    });
  });
});
