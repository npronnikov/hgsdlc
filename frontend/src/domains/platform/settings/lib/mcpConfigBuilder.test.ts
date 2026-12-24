import { describe, expect, it } from 'vitest';

import {
  DEFAULT_MCP_FORM_VALUES,
  MCP_SECRET_MASK,
  buildMcpConfigFromForm,
  buildMcpDraft,
  mcpConfigToFormValues,
} from './mcpConfigBuilder';

it('normalizes the Bearer token kind without trimming the credential or changing raw JSON', () => {
  const token = { kind: ' secret ', value: '  fixture  ' };
  const config = { connection: { type: 'REMOTE_ENDPOINT', auth: { type: 'BEARER', token } } };
  const text = JSON.stringify(config);
  const draft = buildMcpDraft(config, text);
  expect(draft.text).toBe(text);
  expect(draft.config).toMatchObject({ connection: { auth: { token: { kind: 'SECRET', value: '  fixture  ' } } } });
});

describe('buildMcpConfigFromForm', () => {
  it.each(['type', 'command', 'args', 'url', 'httpUrl', 'auth'])('rejects a custom connection field named %s', name => {
    expect(() => buildMcpConfigFromForm({ command: 'demo', custom_fields: [{ name, value: 'override' }] }))
      .toThrow(name);
    expect(() => buildMcpConfigFromForm({
      connection_type: 'REMOTE_ENDPOINT', url: 'https://example.test/mcp',
      custom_fields: [{ name, value: '{}', jsonType: 'object' }],
    })).toThrow(name);
  });

  it('builds local command config with structured secret and plain environment values', () => {
    const config = buildMcpConfigFromForm({
      ...DEFAULT_MCP_FORM_VALUES,
      connection_type: 'LOCAL_COMMAND',
      command: 'npx',
      arguments: [{ value: '-y' }, { value: '@modelcontextprotocol/server-github' }],
      environment: [
        { name: 'GITHUB_TOKEN', kind: 'SECRET', value: 'ghp_secret' },
        { name: 'LOG_LEVEL', kind: 'PLAIN', value: 'info' },
      ],
      custom_fields: [{ name: 'cwd', value: '${PROJECT_ROOT}' }, { name: 'timeout', value: '30' }],
    });

    expect(config).toEqual({
      connection: {
        type: 'LOCAL_COMMAND',
        command: 'npx',
        args: ['-y', '@modelcontextprotocol/server-github'],
        cwd: '${PROJECT_ROOT}',
        timeout: '30',
      },
      environment: [
        { name: 'GITHUB_TOKEN', value: { kind: 'SECRET', value: 'ghp_secret' } },
        { name: 'LOG_LEVEL', value: { kind: 'PLAIN', value: 'info' } },
      ],
    });
  });

  it('skips blank STDIO input rows, preserving explicit empty strings from JSON', () => {
    const values = { command: 'demo', arguments: [{ value: '--port' }, { value: '9999' }, { value: '' }, {}] };
    expect(buildMcpConfigFromForm(values).connection.args).toEqual(['--port', '9999']);
    const config = { connection: { type: 'LOCAL_COMMAND', command: 'demo', args: ['--separator', ' ', '--port', ''] } };
    const form = mcpConfigToFormValues({ config });
    expect(buildMcpConfigFromForm(form)).toEqual(config);
    form.arguments[3] = { value: '5555' };
    expect(buildMcpConfigFromForm(form, config, { arguments: form.arguments }).connection.args)
      .toEqual(['--separator', ' ', '--port', '5555']);
  });

  it('round-trips an explicitly plain Bearer without migrating it to a secret', () => {
    const auth = { type: 'BEARER', token: { kind: 'PLAIN', value: 'plain-text' } };
    const config = { connection: { type: 'REMOTE_ENDPOINT', url: 'https://host.test', auth } };
    expect(buildMcpConfigFromForm(mcpConfigToFormValues({ config }))).toEqual(config);
  });

  it('keeps stored secrets by secret_id and never serializes the mask as value', () => {
    const config = buildMcpConfigFromForm({
      ...DEFAULT_MCP_FORM_VALUES,
      environment: [
        {
          name: 'GITHUB_TOKEN',
          kind: 'SECRET',
          value: MCP_SECRET_MASK,
          secret_id: '00000000-0000-0000-0000-000000000001',
        },
      ],
    });

    expect(config.environment?.[0]?.value).toEqual({
      kind: 'SECRET',
      secret_id: '00000000-0000-0000-0000-000000000001',
    });
  });

  it('keeps conflicting URLs on unrelated edits to a lower-case remote endpoint', () => {
    const draft = { connection: { type: ' remote_endpoint ', url: 'https://old.test', httpUrl: 'https://other.test' } };
    const values = mcpConfigToFormValues({ config: draft });
    const updated = buildMcpConfigFromForm({ ...values, auth_type: 'BEARER', auth_token: 'fixture' }, draft, { auth_type: 'BEARER' });
    expect(updated.connection).toMatchObject({ type: 'REMOTE_ENDPOINT', url: 'https://old.test', httpUrl: 'https://other.test' });
  });

  it('updates a matching legacy httpUrl but preserves a conflicting endpoint for validation', () => {
    const url = 'https://new.test/mcp';
    const old = 'https://old.test/mcp';
    const edit = (httpUrl: string) => buildMcpConfigFromForm(
      { connection_type: 'REMOTE_ENDPOINT', url },
      { connection: { type: 'REMOTE_ENDPOINT', url: old, httpUrl } },
      { url },
    ).connection;
    expect(edit(old)).toMatchObject({ url, httpUrl: url });
    expect(edit('https://other.test/mcp')).toMatchObject({ url, httpUrl: 'https://other.test/mcp' });
  });

  it('builds remote endpoint config with bearer token and headers', () => {
    const config = buildMcpConfigFromForm({
      ...DEFAULT_MCP_FORM_VALUES,
      connection_type: 'REMOTE_ENDPOINT',
      url: 'https://mcp.example.com/mcp',
      auth_type: 'BEARER',
      auth_token: 'token',
      headers: [{ name: 'X-Trace', kind: 'PLAIN', value: 'enabled' }],
    });

    expect(config).toEqual({
      connection: {
        type: 'REMOTE_ENDPOINT',
        url: 'https://mcp.example.com/mcp',
        auth: { type: 'BEARER', token: { kind: 'SECRET', value: 'token' } },
      },
      headers: [{ name: 'X-Trace', value: { kind: 'PLAIN', value: 'enabled' } }],
    });
  });
});

describe('mcpConfigToFormValues', () => {
  it('keeps references only for configured credentials after a secret reset', () => {
    const secretId = '00000000-0000-0000-0000-000000000001';
    const resetValue = { kind: 'SECRET' };
    const configuredValue = { kind: 'SECRET', secret_id: secretId };
    const local = mcpConfigToFormValues({
      config: {
        connection: { type: 'LOCAL_COMMAND', command: 'npx' },
        environment: [
          { name: 'RESET_TOKEN', value: resetValue },
          { name: 'CONFIGURED_TOKEN', value: configuredValue },
        ],
      },
    });
    expect(local.environment).toEqual([
      { name: 'RESET_TOKEN', kind: 'SECRET', value: '', secret_id: undefined },
      { name: 'CONFIGURED_TOKEN', kind: 'SECRET', value: '', secret_id: secretId },
    ]);

    const remote = mcpConfigToFormValues({
      config: {
        connection: {
          type: 'REMOTE_ENDPOINT',
          url: 'https://mcp.example.com',
          auth: { type: 'BEARER', token: resetValue },
        },
        headers: [
          { name: 'X-Reset', value: resetValue },
          { name: 'X-Configured', value: configuredValue },
        ],
      },
    });
    expect(remote.auth_token).toBe('');
    expect(remote.auth_secret_id).toBeUndefined();
    expect(remote.headers).toEqual([
      { name: 'X-Reset', kind: 'SECRET', value: '', secret_id: undefined },
      { name: 'X-Configured', kind: 'SECRET', value: '', secret_id: secretId },
    ]);
    remote.auth_token = 'new-token';
    remote.headers![0]!.value = 'new-header';
    expect(buildMcpConfigFromForm(remote)).toMatchObject({
      connection: { auth: { token: { kind: 'SECRET', value: 'new-token' } } },
      headers: [
        { name: 'X-Reset', value: { kind: 'SECRET', value: 'new-header' } },
        { name: 'X-Configured', value: configuredValue },
      ],
    });
  });

  it('keeps the stored secret reference separate from the editable value', () => {
    const values = mcpConfigToFormValues({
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
            value: { kind: 'SECRET', secret_id: '00000000-0000-0000-0000-000000000001' },
          },
        ],
      },
    });

    expect(values).toMatchObject({
      canonical_name: 'github',
      connection_type: 'LOCAL_COMMAND',
      command: 'npx',
      arguments: [{ value: '-y' }, { value: '@modelcontextprotocol/server-github' }],
      custom_fields: [{ name: 'cwd', value: '${PROJECT_ROOT}' }],
      environment: [
        {
          name: 'GITHUB_TOKEN',
          kind: 'SECRET',
          value: '',
          secret_id: '00000000-0000-0000-0000-000000000001',
        },
      ],
    });
  });
});

describe('editing a saved MCP configuration', () => {
  it.each(['headers', 'environment'] as const)('discards a cleared replacement for a stored secret in %s', field => {
    const saved = { kind: 'SECRET', secret_id: 'stored-id' };
    const connection = field === 'headers'
      ? { type: 'REMOTE_ENDPOINT', url: 'https://example.test/mcp' }
      : { type: 'LOCAL_COMMAND', command: 'demo' };
    const draft = { connection, [field]: [{ name: 'TEST', value: saved }] };
    const form = mcpConfigToFormValues({ config: draft });
    const withInput = (value: string) => ({ ...form, [field]: [{ ...form[field][0], value }] });
    const edited = buildMcpConfigFromForm(withInput('replacement'), draft, { [field]: [] });
    expect(edited[field]).toEqual([{ name: 'TEST', value: { ...saved, value: 'replacement' } }]);
    expect(buildMcpConfigFromForm(withInput(''), edited, { [field]: [] })[field]).toEqual(draft[field]);
  });

  it('drops empty lists and local-only fields on switching from STDIO to HTTP', () => {
    const draft = { connection: { type: 'LOCAL_COMMAND', command: 'demo', args: [], cwd: '${PROJECT_ROOT}' }, environment: [] };
    const values = mcpConfigToFormValues({ config: draft });
    expect(buildMcpConfigFromForm({ ...values, connection_type: 'REMOTE_ENDPOINT', url: 'https://example.test/mcp' }, draft))
      .toEqual({ connection: { type: 'REMOTE_ENDPOINT', url: 'https://example.test/mcp', auth: { type: 'NONE' } } });
  });

  it('drops empty headers and Bearer credentials on switching from HTTP to STDIO', () => {
    const auth = { type: 'BEARER', token: { kind: 'SECRET', secret_id: 'saved' } };
    const draft = { connection: { type: 'REMOTE_ENDPOINT', url: 'https://example.test/mcp', auth }, headers: [] };
    const values = mcpConfigToFormValues({ config: draft });
    expect(buildMcpConfigFromForm({ ...values, connection_type: 'LOCAL_COMMAND', command: 'demo' }, draft))
      .toEqual({ connection: { type: 'LOCAL_COMMAND', command: 'demo' } });
  });

  it('switches transports while preserving typed custom fields shared by both', () => {
    const draft = { connection: { type: 'LOCAL_COMMAND', command: 'demo', timeout: 30 } };
    const values = mcpConfigToFormValues({ config: draft });
    expect(buildMcpConfigFromForm({ ...values, connection_type: 'REMOTE_ENDPOINT', url: 'https://example.test/mcp' }, draft))
      .toEqual({ connection: { type: 'REMOTE_ENDPOINT', url: 'https://example.test/mcp', auth: { type: 'NONE' }, timeout: 30 } });
  });

  it('can build a valid command after a syntactically valid JSON edit removed the connection', () => {
    const draft = {};
    const values = mcpConfigToFormValues({ config: draft });
    expect(buildMcpConfigFromForm({ ...values, command: 'demo' }, draft))
      .toEqual({ connection: { type: 'LOCAL_COMMAND', command: 'demo' } });
  });
});
