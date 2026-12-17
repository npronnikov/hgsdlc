import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { apiRequest, ApiRequestError, type ApiRequestOptions } from '@shared/index';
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

  async function editServer(user: ReturnType<typeof userEvent.setup>) {
    render(<McpServersSection readOnly={false} />);
    await user.click(await screen.findByRole('button', { name: 'Edit' }));
    return within(await screen.findByRole('dialog'));
  }

  function sentConfig(method: string) {
    const call = vi.mocked(apiRequest).mock.calls.find(([, options]) => options?.method === method);
    return JSON.parse(String(call?.[1]?.body)).config;
  }

  it('diagnoses unsaved values without creating a server and clears stale results on edits', async () => {
    const user = userEvent.setup();
    vi.mocked(apiRequest).mockImplementation(async (path: string) => {
      if (path === '/settings/mcp-servers') return [];
      if (path === '/settings/mcp-servers/diagnose') return {
        success: true,
      };
      throw new Error(`Unexpected API path: ${path}`);
    });
    render(<McpServersSection readOnly={false} />);
    await user.click(await screen.findByRole('button', { name: 'New MCP server' }));
    const dialog = await screen.findByRole('dialog');
    fireEvent.change(within(dialog).getByLabelText('Server name'), { target: { value: 'draft' } });
    fireEvent.change(within(dialog).getByLabelText('Command'), { target: { value: 'draft-command' } });
    await user.click(within(dialog).getByRole('button', { name: 'Check MCP' }));
    expect(await within(dialog).findByText('The agent reports that the server is connected.')).toBeInTheDocument();
    expect(apiRequest).toHaveBeenCalledWith('/settings/mcp-servers/diagnose', expect.objectContaining({
      method: 'POST', body: expect.stringContaining('draft-command'),
    }));
    expect(vi.mocked(apiRequest).mock.calls.filter(([, options]) => options?.method === 'POST')).toHaveLength(1);
    fireEvent.change(within(dialog).getByLabelText('Command'), { target: { value: 'updated-command' } });
    expect(within(dialog).queryByText('The agent reports that the server is connected.')).not.toBeInTheDocument();
  });

  it.each(['gigacode', 'qwen'])('requests %s approval only after the administrator chooses it', async agent => {
    const user = userEvent.setup();
    const dialog = await editServer(user);
    const pending = { success: false, agent, stage: 'APPROVAL', error: 'pending', approval_available: true };
    const check = () => user.click(dialog.getByRole('button', { name: 'Check MCP' }));
    const approve = { name: 'Approve for this check only' };
    vi.mocked(apiRequest).mockResolvedValueOnce(pending);
    await check();
    expect(await dialog.findByRole('button', approve)).toBeVisible();
    fireEvent.change(dialog.getByLabelText('Command'), { target: { value: 'edited' } });
    expect(dialog.queryByRole('button', approve)).not.toBeInTheDocument();
    vi.mocked(apiRequest).mockResolvedValueOnce(pending);
    await check();
    vi.mocked(apiRequest).mockResolvedValueOnce({ success: true });
    await user.click(await dialog.findByRole('button', approve));
    expect(apiRequest).toHaveBeenLastCalledWith('/settings/mcp-servers/diagnose', expect.objectContaining({
      body: expect.stringContaining('"approve_for_this_check":true'),
    }));
    expect(await dialog.findByText('The agent reports that the server is connected.')).toBeVisible();
  });

  it('does not offer approval or expose agent output to a project manager', async () => {
    const user = userEvent.setup();
    vi.mocked(apiRequest).mockResolvedValueOnce([{
      id: 'one', canonical_name: 'http', scope: 'PROJECT',
      config: { connection: { type: 'REMOTE_ENDPOINT', url: 'https://example.test/mcp' } },
    }]);
    render(<McpServersSection readOnly={false} projectId="p" />);
    await user.click(await screen.findByRole('button', { name: 'Edit' }));
    const dialog = within(screen.getByRole('dialog'));
    vi.mocked(apiRequest).mockResolvedValueOnce({
      success: false, agent: 'qwen', stage: 'APPROVAL', approval_available: true,
      error: 'agent details', output: 'private agent output',
    });
    await user.click(dialog.getByRole('button', { name: 'Check MCP' }));
    expect(await dialog.findByText('Agent approval required')).toBeVisible();
    expect(dialog.queryByRole('button', { name: 'Approve for this check only' })).not.toBeInTheDocument();
    expect(dialog.queryByText(/agent details|private agent output/)).not.toBeInTheDocument();
  });

  it('blocks checks and saves until a reserved custom field is corrected', async () => {
    const user = userEvent.setup();
    const dialog = await editServer(user);
    const field = within(dialog.getByTestId('mcp-custom-fields-section')).getByDisplayValue('cwd');
    const draft = () => JSON.parse((dialog.getByLabelText('Generated JSON preview') as HTMLTextAreaElement).value);
    fireEvent.change(field, { target: { value: 'command' } });
    await waitFor(() => expect(dialog.getByText(/“command” is reserved/)).toBeVisible());
    expect(draft().connection.command).toBe('npx');
    fireEvent.change(dialog.getByLabelText('Description'), { target: { value: 'updated' } });
    fireEvent.change(dialog.getByLabelText('Command'), { target: { value: 'edited' } });
    expect(dialog.getByRole('button', { name: 'Check MCP' })).toBeDisabled();
    expect(dialog.getByRole('button', { name: 'Save' })).toBeDisabled();
    fireEvent.change(field, { target: { value: 'workingDirectory' } });
    expect(dialog.getByRole('button', { name: 'Check MCP' })).toBeEnabled();
    expect(dialog.getByRole('button', { name: 'Save' })).toBeEnabled();
    expect(draft().connection).toMatchObject({ command: 'edited', workingDirectory: '${PROJECT_ROOT}' });
    expect(draft().connection).not.toHaveProperty('cwd');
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
    const request = vi.mocked(apiRequest).mock.calls.find(([path]) => path.endsWith('/diagnose'))?.[1];
    expect(JSON.parse(String(request?.body))).not.toHaveProperty('check_id');
    fireEvent.change(within(dialog).getByLabelText('Command'), { target: { value: 'updated-command' } });
    expect(request?.signal?.aborted).toBe(true);
    vi.mocked(apiRequest).mockResolvedValueOnce({ success: false, stage: 'AGENT_STATUS', error_code: 'AUTH_REQUIRED', error: 'MCP HTTP 401: authorization failed' });
    await user.click(within(dialog).getByRole('button', { name: 'Check MCP' }));
    await act(async () => { resolve({ success: true }); });
    expect(within(dialog).queryByText('The agent reports that the server is connected.')).not.toBeInTheDocument();
    expect(await within(dialog).findByText(/Check your credentials/)).toBeVisible();
    expect(within(dialog).queryByText(/MCP HTTP 401/)).not.toBeInTheDocument();
    fireEvent.change(within(dialog).getByLabelText('Command'), { target: { value: 'another-command' } });
    expect(vi.mocked(apiRequest).mock.calls.some(([, options]) => options?.method === 'DELETE')).toBe(false);
  });

  it('translates authorization and network failures without rendering raw API responses', async () => {
    const user = userEvent.setup();
    const dialog = await editServer(user);
    vi.mocked(apiRequest).mockRejectedValueOnce(new ApiRequestError('raw authorization error', 'FORBIDDEN', [], 403));
    await user.click(dialog.getByRole('button', { name: 'Check MCP' }));
    expect(await dialog.findByText(/permission to run this check/)).toBeVisible();
    vi.mocked(apiRequest).mockRejectedValueOnce(new Error('raw response'));
    await user.click(dialog.getByRole('button', { name: 'Check MCP' }));
    expect(await dialog.findByText(/Could not reach the diagnostics service/)).toBeVisible();
    expect(dialog.queryByText(/raw/)).not.toBeInTheDocument();
  });

  it('sends the existing server id when checking a saved configuration', async () => {
    const user = userEvent.setup();
    render(<McpServersSection readOnly={false} />);
    await user.click(await screen.findByRole('button', { name: 'Edit' }));
    const dialog = await screen.findByRole('dialog');
    vi.mocked(apiRequest).mockResolvedValueOnce({ success: true });
    await user.click(within(dialog).getByRole('button', { name: 'Check MCP' }));
    expect(apiRequest).toHaveBeenCalledWith('/settings/mcp-servers/diagnose', expect.objectContaining({
      body: expect.stringContaining('"server_id":"server-1"'),
    }));
    expect(await within(dialog).findByText('The agent reports that the server is connected.')).toBeInTheDocument();
  });

  it.each(['saved', 'json'])('preserves a %s PLAIN Bearer on check and save', async source => {
    const user = userEvent.setup();
    const auth = { type: 'BEARER', token: { kind: 'PLAIN', value: 'plain-text' } };
    const config = { connection: { type: 'REMOTE_ENDPOINT', url: 'https://old.test/mcp', auth } };
    if (source === 'saved') vi.mocked(apiRequest).mockResolvedValueOnce([{
      id: 'one', canonical_name: 'demo', transport: 'HTTP', config,
    }]);
    const dialog = await editServer(user);
    if (source === 'json') {
      fireEvent.change(dialog.getByLabelText('Generated JSON preview'), { target: { value: JSON.stringify(config) } });
    }
    fireEvent.change(dialog.getByDisplayValue('https://old.test/mcp'), { target: { value: 'https://old.test/other' } });
    vi.mocked(apiRequest).mockResolvedValueOnce({ success: true }).mockResolvedValueOnce({ id: 'one' });
    await user.click(dialog.getByRole('button', { name: 'Check MCP' }));
    await user.click(dialog.getByRole('button', { name: 'Save' }));
    for (const method of ['POST', 'PUT']) expect(sentConfig(method).connection.auth).toEqual(auth);
  });

  it('discards a pasted Bearer token when JSON disables authentication for preview, check and save', async () => {
    const user = userEvent.setup();
    const dialog = await editServer(user);
    const editor = dialog.getByLabelText('Generated JSON preview') as HTMLTextAreaElement;
    const connection = { type: 'REMOTE_ENDPOINT', url: 'https://example.test/mcp' };
    const auth = { type: 'BEARER', token: { kind: 'PLAIN', value: 'sample-token' } };
    fireEvent.change(editor, { target: { value: JSON.stringify({ connection: { ...connection, auth } }) } });
    fireEvent.change(editor, { target: { value: editor.value.replace('BEARER', 'NONE') } });
    expect(JSON.parse(editor.value).connection.auth).toEqual({ type: 'NONE' });
    vi.mocked(apiRequest).mockResolvedValueOnce({ path: 'config.toml' })
      .mockResolvedValueOnce({ success: true }).mockResolvedValueOnce({ id: 'server-1' });
    await user.click(dialog.getByRole('combobox', { name: 'Preview mode' }));
    await user.click(await screen.findByText('Codex'));
    await dialog.findByText('config.toml');
    await user.click(dialog.getByRole('button', { name: 'Check MCP' }));
    await user.click(dialog.getByRole('button', { name: 'Save' }));
    const requests = vi.mocked(apiRequest).mock.calls.filter(([, options]) => options?.body);
    expect(requests).toHaveLength(3);
    for (const [, options] of requests) {
      expect(JSON.parse(String(options?.body)).config).toEqual({ connection: { ...connection, auth: { type: 'NONE' } } });
    }
  });

  it.each(['JSON', 'constructor'])('never restores a disabled Bearer token after switching back via %s', async mode => {
    const user = userEvent.setup();
    const dialog = await editServer(user);
    const editor = dialog.getByLabelText('Generated JSON preview') as HTMLTextAreaElement;
    const auth = { type: 'BEARER', token: { kind: 'SECRET', value: 'sample-token', secret_id: 'stored-id' } };
    fireEvent.change(editor, { target: { value: JSON.stringify({
      connection: { type: 'REMOTE_ENDPOINT', url: 'https://example.test/mcp', auth },
    }) } });
    if (mode === 'JSON') {
      fireEvent.change(editor, { target: { value: editor.value.replace('BEARER', 'NONE') } });
    } else {
      await user.click(dialog.getByRole('button', { name: /Add header/ }));
      await user.click(dialog.getByLabelText('Authentication'));
      await user.click(await screen.findByText('No auth', { selector: '.ant-select-item-option-content' }));
      expect(within(dialog.getByTestId('mcp-headers-section')).getAllByRole('textbox')).toHaveLength(2);
    }
    await user.click(dialog.getByLabelText('Authentication'));
    await user.click(await screen.findByText('Bearer token', { selector: '.ant-select-item-option-content' }));
    expect(dialog.getByLabelText('Bearer token', { selector: 'input' })).toHaveValue('');
    expect(editor.value).not.toMatch(/stored-id|sample-token/);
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
      if (path.endsWith('/diagnose')) return { success: true };
      if (path === '/settings/mcp-servers/http-server') return { id: 'http-server', canonical_name: 'saved-http' };
      throw new Error(`Unexpected API path: ${path}`);
    });
    const dialog = await editServer(user);
    const token = dialog.getByLabelText('Bearer token', { selector: 'input' });
    fireEvent.change(token, { target: { value: 'sample-replacement' } });
    expect((dialog.getByLabelText('Generated JSON preview') as HTMLTextAreaElement).value).toContain('sample-replacement');
    fireEvent.change(token, { target: { value: '' } });
    await user.click(dialog.getByRole('button', { name: 'Check MCP' }));
    await user.click(dialog.getByRole('button', { name: 'Save' }));
    for (const method of ['POST', 'PUT']) {
      expect(sentConfig(method).connection.auth.token).toEqual({ kind: 'SECRET', secret_id: secretId });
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
      if (path.endsWith('/diagnose')) return { success: true };
      if (options.method === 'PUT') return { id: 'one', canonical_name: 'saved', config };
      throw new Error(path);
    });
    const dialog = await editServer(user);
    await user.click(dialog.getByRole('button', { name: 'Check MCP' }));
    expect(sentConfig('POST')).toEqual(config);
    const timeout = dialog.getByDisplayValue('30');
    fireEvent.change(timeout, { target: { value: 'oops' } });
    expect(dialog.getByRole('button', { name: 'Check MCP' })).toBeDisabled();
    expect(dialog.getByRole('button', { name: 'Save' })).toBeDisabled();
    fireEvent.change(timeout, { target: { value: '45' } });
    fireEvent.change(dialog.getByLabelText('Command'), { target: { value: 'another' } });
    await user.click(dialog.getByRole('button', { name: 'Save' }));
    expect(sentConfig('PUT')).toEqual({ ...config, connection: { ...config.connection, command: 'another', startup_timeout_sec: 45 } });
  });

  it('leaves untouched JSON fields intact when editing only the command', async () => {
    const user = userEvent.setup();
    const config = { connection: { type: 'LOCAL_COMMAND', command: 'demo', args: [], timeout: 0 }, environment: [] };
    vi.mocked(apiRequest).mockResolvedValueOnce([{ id: 'one', canonical_name: 'saved', config }]);
    const dialog = await editServer(user);
    fireEvent.change(dialog.getByLabelText('Command'), { target: { value: 'edited' } });
    vi.mocked(apiRequest).mockResolvedValueOnce({ success: true }).mockResolvedValueOnce({ id: 'one' });
    await user.click(dialog.getByRole('button', { name: 'Check MCP' }));
    await user.click(dialog.getByRole('button', { name: 'Save' }));
    for (const method of ['POST', 'PUT']) {
      expect(sentConfig(method)).toEqual({ ...config, connection: { ...config.connection, command: 'edited' } });
    }
  });

  it('keeps an unfinished endpoint edit until the JSON is repaired before accepting a new token', async () => {
    const user = userEvent.setup();
    const config = { connection: { type: 'REMOTE_ENDPOINT', url: 'https://old.test/mcp',
      auth: { type: 'BEARER', token: { kind: 'SECRET', secret_id: 'stored' } } } };
    vi.mocked(apiRequest).mockResolvedValueOnce([{ id: 'server', canonical_name: 'docs', transport: 'HTTP', config }]);
    const dialog = await editServer(user);
    const editor = dialog.getByLabelText('Generated JSON preview');
    const token = dialog.getByLabelText('Bearer token', { selector: 'input' });
    const repaired = JSON.stringify(config).replace('old.test', 'new.test');
    fireEvent.change(editor, { target: { value: repaired.slice(0, -1) } });
    expect(editor).toBeEnabled();
    expect(token).toBeDisabled();
    expect(dialog.getByRole('button', { name: 'Save' })).toBeDisabled();
    const check = dialog.getByRole('button', { name: 'Check MCP' });
    expect(check).toBeDisabled();
    expect(editor).toHaveValue(repaired.slice(0, -1));
    fireEvent.change(editor, { target: { value: repaired } });
    expect(token).toBeEnabled();
    fireEvent.change(token, { target: { value: 'replacement' } });
    vi.mocked(apiRequest).mockResolvedValueOnce({ success: true });
    await user.click(check);
    const request = vi.mocked(apiRequest).mock.calls.find(([path]) => path.endsWith('/diagnose'));
    expect(JSON.parse(String(request?.[1]?.body)).config.connection).toMatchObject({
      url: 'https://new.test/mcp', auth: { token: { value: 'replacement' } },
    });
  });

  it('revalidates typed fields on every transport switch before checking or saving', async () => {
    const user = userEvent.setup();
    const dialog = await editServer(user);
    const connection = { type: 'LOCAL_COMMAND', command: 'demo', startup_timeout_sec: 30 };
    fireEvent.change(dialog.getByLabelText('Generated JSON preview'), {
      target: { value: JSON.stringify({ connection }) },
    });
    fireEvent.change(dialog.getByDisplayValue('30'), { target: { value: 'oops' } });
    for (const transport of ['HTTP', 'STDIO']) {
      await user.click(dialog.getByLabelText('Connection type'));
      await user.click(await screen.findByText(transport, { selector: '.ant-select-item-option-content' }));
      expect(dialog.getByDisplayValue('oops')).toBeVisible();
      expect(dialog.getByRole('button', { name: 'Check MCP' })).toBeDisabled();
      expect(dialog.getByRole('button', { name: 'Save' })).toBeDisabled();
    }
    fireEvent.change(dialog.getByDisplayValue('oops'), { target: { value: '45' } });
    vi.mocked(apiRequest).mockResolvedValueOnce({ success: true }).mockResolvedValueOnce({ id: 'server-1' });
    await user.click(dialog.getByRole('button', { name: 'Check MCP' }));
    await user.click(dialog.getByRole('button', { name: 'Save' }));
    for (const method of ['POST', 'PUT']) {
      expect(sentConfig(method).connection).toEqual({ ...connection, startup_timeout_sec: 45 });
    }
  });

  it('keeps form input when switching back and checks only the active transport', async () => {
    const user = userEvent.setup();
    const dialog = await editServer(user);
    const select = async (label: string) => {
      await user.click(dialog.getByLabelText('Connection type'));
      await user.click(await screen.findByText(label, { selector: '.ant-select-item-option-content' }));
    };
    fireEvent.change(dialog.getByLabelText('Command'), { target: { value: 'edited' } });
    await select('HTTP');
    fireEvent.change(dialog.getByLabelText('Endpoint URL'), { target: { value: 'https://host.test' } });
    vi.mocked(apiRequest).mockResolvedValueOnce({ success: true });
    await user.click(dialog.getByRole('button', { name: 'Check MCP' }));
    expect(sentConfig('POST')).toEqual({ connection: {
      type: 'REMOTE_ENDPOINT', url: 'https://host.test', auth: { type: 'NONE' },
    } });
    await select('STDIO');
    expect(dialog.getByLabelText('Command')).toHaveValue('edited');
    vi.mocked(apiRequest).mockClear().mockResolvedValueOnce({ success: true }).mockResolvedValueOnce({ id: 'server-1' });
    await user.click(dialog.getByRole('button', { name: 'Check MCP' }));
    await user.click(dialog.getByRole('button', { name: 'Save' }));
    for (const method of ['POST', 'PUT']) {
      expect(sentConfig(method).connection).toEqual({
        type: 'LOCAL_COMMAND', command: 'edited', args: ['-y', '@modelcontextprotocol/server-github'], cwd: '${PROJECT_ROOT}',
      });
    }
  });

  it('ignores a blank argument row in both the diagnostic and the saved STDIO command', async () => {
    const user = userEvent.setup();
    const dialog = await editServer(user);
    await user.click(dialog.getByRole('button', { name: /Add argument$/ }));
    vi.mocked(apiRequest).mockResolvedValueOnce({ success: true }).mockResolvedValueOnce({ id: 'server-1' });
    await user.click(dialog.getByRole('button', { name: 'Check MCP' }));
    await user.click(dialog.getByRole('button', { name: 'Save' }));
    for (const method of ['POST', 'PUT']) {
      expect(sentConfig(method).connection.args).toEqual(['-y', '@modelcontextprotocol/server-github']);
    }
  });

  it.each([false, true])('preserves legacy HTTP cwd during metadata edits (conflicting URLs: %s)', async conflict => {
    const user = userEvent.setup();
    const connection = { type: 'REMOTE_ENDPOINT', url: 'https://old.test/mcp', cwd: '${PROJECT_ROOT}',
      ...(conflict ? { httpUrl: 'https://other.test/mcp' } : {}) };
    vi.mocked(apiRequest).mockResolvedValueOnce([{
      id: 'one', canonical_name: 'demo', transport: 'HTTP', config: { connection },
    }]);
    const dialog = await editServer(user);
    const check = dialog.getByRole('button', { name: 'Check MCP' });
    const save = dialog.getByRole('button', { name: 'Save' });
    fireEvent.change(dialog.getByLabelText('Description'), { target: { value: 'edited' } });
    expect(save).toBeEnabled();
    if (conflict) {
      expect(check).toBeDisabled();
      await waitFor(() => expect(dialog.getByText(/remove.*httpUrl/i)).toBeVisible());
    } else {
      expect(check).toBeEnabled();
    }
    vi.mocked(apiRequest).mockResolvedValueOnce({ id: 'one' });
    await user.click(save);
    expect(sentConfig('PUT')).toEqual({ connection });
  });

  it('requires a single HTTP address before checking or saving a changed endpoint', async () => {
    const user = userEvent.setup();
    const dialog = await editServer(user);
    const editor = dialog.getByLabelText('Generated JSON preview');
    const check = dialog.getByRole('button', { name: 'Check MCP' });
    const save = dialog.getByRole('button', { name: 'Save' });
    const connection = { type: 'REMOTE_ENDPOINT', url: 'https://new.test/mcp' };
    for (const httpUrl of ['https://other.test', '']) {
      fireEvent.change(editor, { target: { value: JSON.stringify({ connection: { ...connection, httpUrl } }) } });
      expect(check).toBeDisabled();
      expect(save).toBeDisabled();
    }
    fireEvent.change(editor, { target: { value: JSON.stringify({ connection }) } });
    expect(check).toBeEnabled();
    expect(save).toBeEnabled();
  });

  it('never promotes hidden credentials from a mixed JSON draft when the transport switches', async () => {
    const user = userEvent.setup();
    const dialog = await editServer(user);
    const editor = dialog.getByLabelText('Generated JSON preview') as HTMLTextAreaElement;
    const secret = [{ name: 'TOKEN', value: { kind: 'SECRET', value: 'sample-token' } }];
    fireEvent.change(editor, { target: { value: JSON.stringify({
      connection: { type: 'LOCAL_COMMAND', command: 'demo', args: [], timeout: 15 },
      environment: secret, headers: secret,
    }) } });
    for (const transport of ['HTTP', 'STDIO']) {
      await user.click(dialog.getByLabelText('Connection type'));
      await user.click(await screen.findByText(transport, { selector: '.ant-select-item-option-content' }));
      expect(editor.value).not.toContain('sample-token');
      expect(JSON.parse(editor.value).connection.timeout).toBe(15);
      expect(dialog.getByRole('button', { name: 'Check MCP' })).toBeEnabled();
    }
  });

  it('blocks mixed transports until incompatible fields are removed from JSON', async () => {
    const user = userEvent.setup();
    const dialog = await editServer(user);
    const editor = dialog.getByLabelText('Generated JSON preview');
    const check = dialog.getByRole('button', { name: 'Check MCP' });
    const save = dialog.getByRole('button', { name: 'Save' });
    const local = { type: 'LOCAL_COMMAND', command: 'demo' };
    const remote = { type: 'REMOTE_ENDPOINT', url: 'https://example.test/mcp' };
    const token = { kind: 'SECRET', value: 'sample' };
    const secret = [{ name: 'TOKEN', value: token }];
    for (const [field, config] of [
      ['environment', { connection: remote, environment: secret }],
      ['headers', { connection: local, headers: secret }],
      ['connection.auth', { connection: { ...local, auth: { type: 'BEARER', token } } }],
      ['connection.command', { connection: { ...remote, command: 'demo' } }],
    ] as const) {
      const text = JSON.stringify(config);
      fireEvent.change(editor, { target: { value: text } });
      expect(editor).toHaveValue(text);
      expect(dialog.getByText(new RegExp('Remove.*' + field))).toBeInTheDocument();
      expect(check).toBeDisabled();
      expect(save).toBeDisabled();
    }
    fireEvent.change(editor, { target: { value: JSON.stringify({ connection: remote, environment: [] }) } });
    expect(check).toBeEnabled();
    expect(save).toBeEnabled();
  });

  it.each([
    { connection: { type: 'LOCAL_COMMAND', command: 'demo' }, field: 'environment', name: '  Api_Key  ', kind: 'SECRET' },
    { connection: { type: 'REMOTE_ENDPOINT', url: 'https://example.test/mcp' }, field: 'headers', name: 'X-Test', kind: 'PLAIN' },
  ])('normalizes $field for agent preview, check and save without changing the value', async ({ connection, field, name, kind }) => {
    const user = userEvent.setup();
    const dialog = await editServer(user);
    const value = '  sample value  ';
    const text = JSON.stringify({ connection, [field]: [{ name, value: { kind: ' ' + kind.toLowerCase() + ' ', value } }] });
    const editor = dialog.getByLabelText('Generated JSON preview');
    fireEvent.change(editor, { target: { value: text } });
    expect(editor).toHaveValue(text);
    expect(dialog.getByDisplayValue(name.trim())).toHaveValue(name.trim());
    vi.mocked(apiRequest).mockResolvedValueOnce({ path: 'config.toml', content: '', format: 'toml' })
      .mockResolvedValueOnce({ success: true }).mockResolvedValueOnce({ id: 'server-1' });
    await user.click(dialog.getByRole('combobox', { name: 'Preview mode' }));
    await user.click(await screen.findByText('Codex'));
    await dialog.findByText('config.toml');
    await user.click(dialog.getByRole('button', { name: 'Check MCP' }));
    await user.click(dialog.getByRole('button', { name: 'Save' }));
    const requests = vi.mocked(apiRequest).mock.calls.filter(([, options]) => options?.body);
    expect(requests).toHaveLength(3);
    for (const [, options] of requests) {
      expect(JSON.parse(String(options?.body)).config).toEqual({ connection, [field]: [{ name: name.trim(), value: { kind, value } }] });
    }
  });

  it('uses the edited JSON draft for checks and saves and blocks a missing endpoint', async () => {
    const user = userEvent.setup();
    const dialog = await editServer(user);
    const editor = dialog.getByLabelText('Generated JSON preview');
    const config = { connection: { type: 'REMOTE_ENDPOINT', url: '', setting: true } };
    fireEvent.change(editor, { target: { value: JSON.stringify(config) } });
    await user.click(dialog.getByRole('button', { name: 'Check MCP' }));
    expect(vi.mocked(apiRequest).mock.calls.some(([path]) => path.endsWith('/diagnose'))).toBe(false);
    config.connection.url = 'https://example.test/mcp';
    fireEvent.change(editor, { target: { value: JSON.stringify(config) } });
    vi.mocked(apiRequest).mockResolvedValueOnce({ success: true });
    await user.click(dialog.getByRole('button', { name: 'Check MCP' }));
    vi.mocked(apiRequest).mockResolvedValueOnce({ id: 'server-1', canonical_name: 'github', config });
    await user.click(dialog.getByRole('button', { name: 'Save' }));
    for (const method of ['POST', 'PUT']) {
      expect(sentConfig(method)).toEqual(config);
    }
  });

  it.each([false, true])('hides diagnostics for inherited servers even with STDIO permission %s', async administrator => {
    const user = userEvent.setup();
    vi.mocked(apiRequest).mockResolvedValueOnce([{
      id: 'global', scope: 'GLOBAL', canonical_name: 'inherited', transport: 'HTTP',
      config: { connection: { type: 'REMOTE_ENDPOINT', url: 'https://example.test/mcp' } },
    }]);
    render(<McpServersSection projectId="p" readOnly={false} canDiagnoseStdio={administrator} />);
    await user.click(await screen.findByRole('button', { name: 'View' }));
    const dialog = within(screen.getByRole('dialog'));
    expect(dialog.getByLabelText('Generated JSON preview')).toBeDisabled();
    expect(dialog.queryByRole('button', { name: 'Check MCP' })).not.toBeInTheDocument();
    expect(dialog.getByRole('button', { name: 'Save' })).toBeDisabled();
  });

  it('requires administrator access to check a project STDIO server', async () => {
    const user = userEvent.setup();
    vi.mocked(apiRequest).mockResolvedValueOnce([{
      id: 'local', scope: 'PROJECT', canonical_name: 'local', transport: 'STDIO',
      config: { connection: { type: 'LOCAL_COMMAND', command: 'demo' } },
    }]);
    const { rerender } = render(<McpServersSection projectId="p" readOnly={false} />);
    await user.click(await screen.findByRole('button', { name: 'Edit' }));
    const dialog = within(screen.getByRole('dialog'));
    expect(dialog.getByRole('button', { name: 'Check MCP' })).toBeDisabled();
    await waitFor(() => expect(dialog.getByText('Only administrators can run STDIO diagnostics.')).toBeVisible());
    rerender(<McpServersSection projectId="p" readOnly={false} canDiagnoseStdio />);
    expect(dialog.getByRole('button', { name: 'Check MCP' })).toBeEnabled();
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
    const secretValueInput = within(environmentSection).getByPlaceholderText('********');

    expect(secretValueInput).toHaveAttribute('type', 'password');
    expect(secretValueInput).toHaveValue('');
    expect(within(environmentSection).queryByLabelText(/eye/i)).not.toBeInTheDocument();
    expect(JSON.parse((screen.getByLabelText('Generated JSON preview') as HTMLTextAreaElement).value).environment[0].value).toEqual({
      kind: 'SECRET',
      secret_id: '00000000-0000-0000-0000-000000000001',
    });
  });

  it('requires a new plain value after switching a saved secret to Plain', async () => {
    const user = userEvent.setup();
    const dialog = await editServer(user);
    const env = within(dialog.getByTestId('mcp-environment-section'));
    await user.click(env.getByRole('combobox'));
    await user.click(await screen.findByText('Plain', { selector: '.ant-select-item-option-content' }));
    const value = env.getAllByRole('textbox')[1]!;
    expect(value).toHaveValue('');
    const check = dialog.getByRole('button', { name: 'Check MCP' });
    const save = dialog.getByRole('button', { name: 'Save' });
    await user.click(check);
    await user.click(save);
    expect(apiRequest).toHaveBeenCalledTimes(1);
    fireEvent.change(value, { target: { value: 'replacement' } });
    vi.mocked(apiRequest).mockResolvedValueOnce({ success: true }).mockResolvedValueOnce({ id: 'server-1' });
    await user.click(check);
    await user.click(save);
    for (const method of ['POST', 'PUT']) {
      expect(sentConfig(method).environment[0].value).toEqual({ kind: 'PLAIN', value: 'replacement' });
    }
  });

  it('blocks checks and saves when a header name contains only spaces', async () => {
    const user = userEvent.setup();
    const dialog = await editServer(user);
    fireEvent.change(dialog.getByLabelText('Generated JSON preview'), { target: { value: JSON.stringify({
      connection: { type: 'REMOTE_ENDPOINT', url: 'https://example.test/mcp' },
      headers: [{ name: 'X-Mode', value: { kind: 'PLAIN', value: 'readonly' } }],
    }) } });
    const name = dialog.getByDisplayValue('X-Mode');
    fireEvent.change(name, { target: { value: '   ' } });
    await user.click(dialog.getByRole('button', { name: 'Check MCP' }));
    await user.click(dialog.getByRole('button', { name: 'Save' }));
    expect(apiRequest).toHaveBeenCalledTimes(1);
    fireEvent.change(name, { target: { value: 'X-New' } });
    vi.mocked(apiRequest).mockResolvedValueOnce({ success: true });
    await user.click(dialog.getByRole('button', { name: 'Check MCP' }));
    expect(apiRequest).toHaveBeenLastCalledWith('/settings/mcp-servers/diagnose',
      expect.objectContaining({ body: expect.stringContaining('X-New') }));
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
