import { describe, expect, it } from 'vitest';

import {
  DEFAULT_MCP_FORM_VALUES,
  MCP_SECRET_MASK,
  buildMcpConfigFromForm,
  mcpConfigToFormValues,
} from './mcpConfigBuilder';

describe('buildMcpConfigFromForm', () => {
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

  it('builds streamable http config with url and auth like remote endpoint', () => {
    const config = buildMcpConfigFromForm({
      ...DEFAULT_MCP_FORM_VALUES,
      connection_type: 'STREAMABLE_HTTP',
      url: 'https://mcp.example.com/mcp',
      auth_type: 'NONE',
      headers: [{ name: 'X-Trace', kind: 'PLAIN', value: 'enabled' }],
    });

    expect(config).toEqual({
      connection: {
        type: 'STREAMABLE_HTTP',
        url: 'https://mcp.example.com/mcp',
        auth: { type: 'NONE' },
      },
      headers: [{ name: 'X-Trace', value: { kind: 'PLAIN', value: 'enabled' } }],
    });
  });

  it('round-trips streamable http config back to form values', () => {
    const values = mcpConfigToFormValues({
      config: {
        connection: {
          type: 'STREAMABLE_HTTP',
          url: 'https://mcp.example.com/mcp',
          auth: { type: 'NONE' },
        },
      },
    });

    expect(values.connection_type).toBe('STREAMABLE_HTTP');
    expect(values.url).toBe('https://mcp.example.com/mcp');
  });
});

describe('mcpConfigToFormValues', () => {
  it('maps stored secret_id values to masked form values', () => {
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
          value: MCP_SECRET_MASK,
          secret_id: '00000000-0000-0000-0000-000000000001',
        },
      ],
    });
  });
});
