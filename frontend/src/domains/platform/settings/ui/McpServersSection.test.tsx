import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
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

  it('diagnoses unsaved values without creating a server and clears stale results on edits', async () => {
    const user = userEvent.setup();
    vi.mocked(apiRequest).mockImplementation(async (path: string) => {
      if (path === '/settings/mcp-servers') return [];
      if (path === '/settings/mcp-servers/diagnose') return {
        success: true, tool_count: 1,
      };
      throw new Error(`Unexpected API path: ${path}`);
    });
    render(<McpServersSection readOnly={false} />);
    await user.click(await screen.findByRole('button', { name: 'New MCP server' }));
    const dialog = await screen.findByRole('dialog');
    fireEvent.change(within(dialog).getByLabelText('Server name'), { target: { value: 'draft' } });
    fireEvent.change(within(dialog).getByLabelText('Command'), { target: { value: 'draft-command' } });
    await user.click(within(dialog).getByRole('button', { name: 'Check MCP' }));
    expect(await within(dialog).findByText('Tools returned: 1')).toBeInTheDocument();
    expect(apiRequest).toHaveBeenCalledWith('/settings/mcp-servers/diagnose', expect.objectContaining({
      method: 'POST', body: expect.stringContaining('draft-command'),
    }));
    expect(vi.mocked(apiRequest).mock.calls.filter(([, options]) => options?.method === 'POST')).toHaveLength(1);
    fireEvent.change(within(dialog).getByLabelText('Command'), { target: { value: 'updated-command' } });
    expect(within(dialog).queryByText('Tools returned: 1')).not.toBeInTheDocument();
  });

  it('requests approval for this check only after the administrator chooses it', async () => {
    const user = userEvent.setup();
    render(<McpServersSection readOnly={false} />);
    await user.click(await screen.findByRole('button', { name: 'Edit' }));
    const dialog = within(screen.getByRole('dialog'));
    const pending = { success: false, agent: 'gigacode', stage: 'APPROVAL', error: 'pending', approval_available: true };
    const check = () => user.click(dialog.getByRole('button', { name: 'Check MCP' }));
    const approve = { name: 'Approve for this check only' };
    vi.mocked(apiRequest).mockResolvedValueOnce(pending);
    await check();
    expect(await dialog.findByRole('button', approve)).toBeVisible();
    fireEvent.change(dialog.getByLabelText('Command'), { target: { value: 'edited' } });
    expect(dialog.queryByRole('button', approve)).not.toBeInTheDocument();
    vi.mocked(apiRequest).mockResolvedValueOnce(pending);
    await check();
    vi.mocked(apiRequest).mockResolvedValueOnce({ success: true, tool_count: 1 });
    await user.click(await dialog.findByRole('button', approve));
    expect(apiRequest).toHaveBeenLastCalledWith('/settings/mcp-servers/diagnose', expect.objectContaining({
      body: expect.stringContaining('"approve_for_this_check":true'),
    }));
    expect(await dialog.findByText('Tools returned: 1')).toBeVisible();
  });

  it('ignores a diagnostic response after form changes and shows structured failures on retry', async () => {
    const user = userEvent.setup();
    let resolve: (value: unknown) => void = () => undefined;
    const pending = new Promise((done) => { resolve = done; });
    vi.mocked(apiRequest).mockImplementation(async (path: string) => {
      if (path === '/settings/mcp-servers') return [];
      if (path.endsWith('/diagnose')) return pending;
      throw new Error(`Unexpected API path: ${path}`);
    });
    render(<McpServersSection readOnly={false} />);
    await user.click(await screen.findByRole('button', { name: 'New MCP server' }));
    const dialog = await screen.findByRole('dialog');
    fireEvent.change(within(dialog).getByLabelText('Server name'), { target: { value: 'draft' } });
    fireEvent.change(within(dialog).getByLabelText('Command'), { target: { value: 'node' } });
    await user.click(within(dialog).getByRole('button', { name: 'Check MCP' }));
    fireEvent.change(within(dialog).getByLabelText('Command'), { target: { value: 'updated-command' } });
    await act(async () => { resolve({ success: true, tool_count: 17 }); });
    expect(within(dialog).queryByText('Tools returned: 17')).not.toBeInTheDocument();
    vi.mocked(apiRequest).mockResolvedValueOnce({ success: false, stage: 'INITIALIZE', error: 'MCP HTTP 401: authorization failed' });
    await user.click(within(dialog).getByRole('button', { name: 'Check MCP' }));
    expect(await within(dialog).findByText('MCP HTTP 401: authorization failed')).toBeInTheDocument();
  });

  it('checks the server from its edit dialog using its saved id', async () => {
    const user = userEvent.setup();
    render(<McpServersSection readOnly={false} />);
    await user.click(await screen.findByRole('button', { name: 'Edit' }));
    const dialog = await screen.findByRole('dialog');
    vi.mocked(apiRequest).mockResolvedValueOnce({ success: true, tool_count: 0 });
    await user.click(within(dialog).getByRole('button', { name: 'Check MCP' }));
    expect(apiRequest).toHaveBeenCalledWith('/settings/mcp-servers/diagnose', expect.objectContaining({
      body: expect.stringContaining('"server_id":"server-1"'),
    }));
    expect(await within(dialog).findByText('Tools returned: 0')).toBeInTheDocument();
  });

  it('keeps the saved bearer when a replacement is typed then cleared before checking and saving', async () => {
    const user = userEvent.setup();
    const secretId = '00000000-0000-0000-0000-000000000123';
    vi.mocked(apiRequest).mockImplementation(async (path: string) => {
      if (path === '/settings/mcp-servers') return [{
        id: 'http-server', canonical_name: 'saved-http', transport: 'HTTP', resource_version: 1,
        config: { connection: { type: 'REMOTE_ENDPOINT', url: 'https://mcp.example.com/mcp',
          auth: { type: 'BEARER', token: { kind: 'SECRET', secret_id: secretId } } } },
      }];
      if (path.endsWith('/diagnose')) return { success: true, tool_count: 0 };
      if (path === '/settings/mcp-servers/http-server') return { id: 'http-server', canonical_name: 'saved-http' };
      throw new Error(`Unexpected API path: ${path}`);
    });
    render(<McpServersSection readOnly={false} />);
    await user.click(await screen.findByRole('button', { name: 'Edit' }));
    const dialog = within(screen.getByRole('dialog'));
    const token = dialog.getByLabelText('Bearer token', { selector: 'input' });
    fireEvent.change(token, { target: { value: 'sample-replacement' } });
    expect((dialog.getByLabelText('Generated JSON preview') as HTMLTextAreaElement).value).toContain('sample-replacement');
    fireEvent.change(token, { target: { value: '' } });
    await user.click(dialog.getByRole('button', { name: 'Check MCP' }));
    await user.click(dialog.getByRole('button', { name: 'Save' }));
    for (const method of ['POST', 'PUT']) {
      const call = vi.mocked(apiRequest).mock.calls.find(([, options]) => options?.method === method);
      const payload = JSON.parse(String(call?.[1]?.body));
      expect(payload.config.connection.auth.token).toEqual({ kind: 'SECRET', secret_id: secretId });
    }
  });

  it('diagnoses and saves the exact saved config, including empty argv and typed fields, after a form edit', async () => {
    const user = userEvent.setup();
    const config = {
      server_name: 'saved',
      connection: { type: 'LOCAL_COMMAND', command: 'demo', args: ['--prefix', '', '--list'], startup_timeout_sec: 30, options: { enabled: true } },
    };
    vi.mocked(apiRequest).mockImplementation(async (path: string, options?: ApiRequestOptions) => {
      if (!options) return [{ id: 'one', canonical_name: 'saved', config, resource_version: 3 }];
      if (path.endsWith('/diagnose')) return { success: true, tool_count: 0 };
      if (options.method === 'PUT') return { id: 'one', canonical_name: 'saved', config };
      throw new Error(path);
    });
    render(<McpServersSection readOnly={false} />);
    await user.click(await screen.findByRole('button', { name: 'Edit' }));
    const dialog = within(screen.getByRole('dialog'));
    const payload = (method: string) => {
      const call = vi.mocked(apiRequest).mock.calls.find(([, options]) => options?.method === method);
      return JSON.parse(String(call?.[1]?.body)).config;
    };
    await user.click(dialog.getByRole('button', { name: 'Check MCP' }));
    expect(payload('POST')).toEqual(config);
    const timeout = dialog.getByDisplayValue('30');
    fireEvent.change(timeout, { target: { value: 'oops' } });
    expect(dialog.getByRole('button', { name: 'Check MCP' })).toBeDisabled();
    expect(dialog.getByRole('button', { name: 'Save' })).toBeDisabled();
    fireEvent.change(timeout, { target: { value: '45' } });
    fireEvent.change(dialog.getByLabelText('Command'), { target: { value: 'another' } });
    await user.click(dialog.getByRole('button', { name: 'Save' }));
    expect(payload('PUT')).toEqual({ ...config, connection: { ...config.connection, command: 'another', startup_timeout_sec: 45 } });
  });

  it('uses the edited JSON draft for checks and saves and blocks a missing endpoint', async () => {
    const user = userEvent.setup();
    render(<McpServersSection readOnly={false} />);
    await user.click(await screen.findByRole('button', { name: 'Edit' }));
    const dialog = within(screen.getByRole('dialog'));
    const editor = dialog.getByLabelText('Generated JSON preview');
    const config = { connection: { type: 'REMOTE_ENDPOINT', url: '', setting: true } };
    fireEvent.change(editor, { target: { value: JSON.stringify(config) } });
    await user.click(dialog.getByRole('button', { name: 'Check MCP' }));
    expect(vi.mocked(apiRequest).mock.calls.some(([path]) => path.endsWith('/diagnose'))).toBe(false);
    config.connection.url = 'https://example.test/mcp';
    fireEvent.change(editor, { target: { value: JSON.stringify(config) } });
    vi.mocked(apiRequest).mockResolvedValueOnce({ success: true, tool_count: 0 });
    await user.click(dialog.getByRole('button', { name: 'Check MCP' }));
    vi.mocked(apiRequest).mockResolvedValueOnce({ id: 'server-1', canonical_name: 'github', config });
    await user.click(dialog.getByRole('button', { name: 'Save' }));
    for (const method of ['POST', 'PUT']) {
      const call = vi.mocked(apiRequest).mock.calls.find(([, options]) => options?.method === method);
      expect(JSON.parse(String(call?.[1]?.body)).config).toEqual(config);
    }
  });

  it('requires administrator access while viewing an inherited STDIO server', async () => {
    const user = userEvent.setup();
    vi.mocked(apiRequest).mockResolvedValueOnce([{
      id: 'global', scope: 'GLOBAL', canonical_name: 'inherited', transport: 'STDIO',
      config: { connection: { type: 'LOCAL_COMMAND', command: 'demo' } },
    }]);
    const { rerender } = render(<McpServersSection projectId="p" readOnly={false} />);
    await user.click(await screen.findByRole('button', { name: 'View' }));
    const dialog = within(screen.getByRole('dialog'));
    expect(dialog.getByRole('button', { name: 'Check MCP' })).toBeDisabled();
    await waitFor(() => expect(dialog.getByText('Only administrators can run STDIO diagnostics.')).toBeVisible());
    rerender(<McpServersSection projectId="p" readOnly={false} canDiagnoseStdio />);
    expect(dialog.getByRole('button', { name: 'Check MCP' })).toBeEnabled();
    rerender(<McpServersSection projectId="p" readOnly={false} />);
    expect(dialog.getByRole('button', { name: 'Check MCP' })).toBeDisabled();
  });

  it('allows a project manager to check a new HTTP draft after switching from STDIO', async () => {
    const user = userEvent.setup();
    vi.mocked(apiRequest).mockResolvedValueOnce([]);
    render(<McpServersSection projectId="p" readOnly={false} />);
    await user.click(await screen.findByRole('button', { name: 'New MCP server' }));
    const dialog = within(screen.getByRole('dialog'));
    expect(dialog.getByRole('button', { name: 'Check MCP' })).toBeDisabled();
    await user.click(dialog.getByLabelText('Connection type'));
    await user.click(await screen.findByText('HTTP', { selector: '.ant-select-item-option-content' }));
    expect(dialog.getByRole('button', { name: 'Check MCP' })).toBeEnabled();
    const draft = JSON.parse((dialog.getByLabelText('Generated JSON preview') as HTMLTextAreaElement).value);
    expect(dialog.getByLabelText('Endpoint URL')).toHaveValue('');
    expect(draft.connection.url).toBe('');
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
    await user.type(screen.getByLabelText('Server name'), 'filesystem');
    await user.clear(screen.getByLabelText('Command'));
    await user.type(screen.getByLabelText('Command'), 'uvx');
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
