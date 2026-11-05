import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { ApiRequestError, apiRequest, type ApiRequestOptions } from '@shared/index';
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

  // Фикстуры readable-validation-errors 9.4: персистентная обратная связь
  // модалки MCP (structured + legacy), черновик цел, секреты не отображаются.

  // fireEvent.change вместо user.type: по одному событию на поле вместо
  // десятков ре-рендеров формы с JSON-превью (тесты иначе таймятся в полном прогоне).
  async function openHttpFormWithBearer(user: ReturnType<typeof userEvent.setup>): Promise<void> {
    await user.click(await screen.findByRole('button', { name: 'New MCP server' }));
    fireEvent.change(screen.getByLabelText('Server name'), { target: { value: 'github' } });
    await user.click(screen.getByLabelText('Connection type'));
    await user.click(await screen.findByText('HTTP'));
    fireEvent.change(screen.getByLabelText('Endpoint URL'), {
      target: { value: 'https://mcp.example.test/mcp' },
    });
    await user.click(screen.getByLabelText('Authentication'));
    await user.click(await screen.findByText('Bearer token'));
    fireEvent.change(screen.getByLabelText('Bearer token', { selector: 'input' }), {
      target: { value: 'mcp-super-secret' },
    });
  }

  it('marks fields and keeps the draft when save fails with structured violations', async () => {
    const user = userEvent.setup();
    vi.mocked(apiRequest).mockImplementation(async (path: string, options?: ApiRequestOptions) => {
      if (path === '/settings/mcp-servers' && !options) {
        return [];
      }
      throw new ApiRequestError('validation_error: Check the submitted values', 'validation_error', [], 400, [
        { code: 'duplicate', location: 'body', path: '/canonical_name', message: 'dup' },
        { code: 'invalid_format', location: 'body', path: '/config/connection/url', message: 'fmt' },
      ]);
    });
    render(<McpServersSection readOnly={false} />);
    await openHttpFormWithBearer(user);
    await user.click(screen.getByRole('button', { name: 'Add' }));

    // сводка показывает и известное поле, и summary-only путь конфига
    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('already exists');
    expect(alert).toHaveTextContent('has an invalid format');
    // нарушение по canonical_name размечено на поле (плюс строка в сводке),
    // черновик цел
    await waitFor(() =>
      expect(screen.getAllByText(/already exists/).length).toBeGreaterThanOrEqual(2),
    );
    expect(screen.getByLabelText('Server name')).toHaveValue('github');
    expect(screen.getByLabelText('Endpoint URL')).toHaveValue('https://mcp.example.test/mcp');
    // модалка открыта, секрет не отображается в обратной связи
    // (JSON-превью — черновик пользователя, не диагностика)
    expect(screen.getByRole('button', { name: 'Add' })).toBeInTheDocument();
    expect(alert).not.toHaveTextContent('mcp-super-secret');
    for (const explain of document.querySelectorAll('.ant-form-item-explain')) {
      expect(explain.textContent).not.toContain('mcp-super-secret');
    }
  });

  it('shows an unknown legacy message verbatim in the persistent summary', async () => {
    const user = userEvent.setup();
    vi.mocked(apiRequest).mockImplementation(async (path: string, options?: ApiRequestOptions) => {
      if (path === '/settings/mcp-servers' && !options) {
        return [];
      }
      throw new ApiRequestError(
        'conflict: MCP server name is reserved by the platform',
        'conflict',
        ['MCP server name is reserved by the platform'],
        409,
      );
    });
    render(<McpServersSection readOnly={false} />);
    await openHttpFormWithBearer(user);
    await user.click(screen.getByRole('button', { name: 'Add' }));

    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('MCP server name is reserved by the platform');
    expect(screen.getByLabelText('Server name')).toHaveValue('github');
    expect(alert).not.toHaveTextContent('mcp-super-secret');
    for (const explain of document.querySelectorAll('.ant-form-item-explain')) {
      expect(explain.textContent).not.toContain('mcp-super-secret');
    }
  });
});
