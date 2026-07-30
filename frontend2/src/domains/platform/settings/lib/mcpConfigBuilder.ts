import type {
  McpAuthType,
  McpConnectionType,
  McpCustomFieldFormEntry,
  McpNamedValueFormEntry,
  McpServer,
  McpServerFormValues,
  McpValueKind,
} from '../model';

export const MCP_SECRET_MASK = '********';

export const DEFAULT_MCP_FORM_VALUES: McpServerFormValues = {
  canonical_name: '',
  description: '',
  connection_type: 'LOCAL_COMMAND',
  command: 'npx',
  arguments: [{ value: '-y' }, { value: '@modelcontextprotocol/server-github' }],
  cwd: '${PROJECT_ROOT}',
  url: 'https://mcp.example.com',
  auth_type: 'NONE',
  auth_token: '',
  environment: [],
  headers: [],
  custom_fields: [],
};

export interface McpValueConfig {
  kind: McpValueKind;
  value?: string;
  secret_id?: string;
}

export interface McpNamedValueConfig {
  name: string;
  value: McpValueConfig;
}

export interface McpConnectionConfig {
  type: McpConnectionType;
  command?: string;
  args?: string[];
  cwd?: string;
  url?: string;
  auth?: {
    type: McpAuthType;
    token?: McpValueConfig;
  };
  [key: string]: unknown;
}

export interface McpConfig {
  connection: McpConnectionConfig;
  environment?: McpNamedValueConfig[];
  headers?: McpNamedValueConfig[];
}

export function buildMcpConfigFromForm(values: Partial<McpServerFormValues> = {}): McpConfig {
  const connectionType = values.connection_type || 'LOCAL_COMMAND';
  const config: McpConfig = { connection: { type: connectionType } };
  if (connectionType === 'REMOTE_ENDPOINT') {
    config.connection.url = values.url || '';
    config.connection.auth = buildMcpAuth(values);
    const headers = buildMcpNamedValues(values.headers || []);
    if (headers.length > 0) config.headers = headers;
    appendCustomConnectionFields(config.connection, values.custom_fields || []);
    return config;
  }

  config.connection.command = values.command || '';
  const args = Array.isArray(values.arguments)
    ? values.arguments.map((item) => item?.value).filter(isNonEmptyString)
    : [];
  if (args.length > 0) config.connection.args = args;
  if (values.cwd) config.connection.cwd = values.cwd;
  appendCustomConnectionFields(config.connection, values.custom_fields || []);
  const environment = buildMcpNamedValues(values.environment || []);
  if (environment.length > 0) config.environment = environment;
  return config;
}

export function mcpConfigToFormValues(server: Pick<McpServer, 'canonical_name' | 'description' | 'enabled' | 'transport' | 'config'> | { config?: unknown } | null = null): McpServerFormValues {
  const config = asRecord(server?.config);
  const connection = asRecord(config?.connection);
  const connectionType = normalizeConnectionType(
    textValue(connection?.type) || ((server as McpServer | null)?.transport === 'HTTP' ? 'REMOTE_ENDPOINT' : 'LOCAL_COMMAND'),
  );
  const auth = asRecord(connection.auth);
  const token = asRecord(auth.token);
  return {
    ...DEFAULT_MCP_FORM_VALUES,
    canonical_name: textValue((server as McpServer | null)?.canonical_name) || '',
    description: textValue((server as McpServer | null)?.description) || '',
    connection_type: connectionType,
    command: textValue(connection.command) || DEFAULT_MCP_FORM_VALUES.command,
    arguments: arrayValue(connection.args).map((value) => ({ value: textValue(value) })).filter((item) => item.value),
    cwd: textValue(connection.cwd) || DEFAULT_MCP_FORM_VALUES.cwd,
    url: textValue(connection.url) || DEFAULT_MCP_FORM_VALUES.url,
    auth_type: normalizeAuthType(textValue(auth.type) || 'NONE'),
    auth_token: textValue(token.secret_id) ? MCP_SECRET_MASK : textValue(token.value) || '',
    auth_secret_id: textValue(token.secret_id) || undefined,
    environment: arrayValue(config?.environment).map(namedValueToForm).filter((entry) => entry.name),
    headers: arrayValue(config?.headers).map(namedValueToForm).filter((entry) => entry.name),
    custom_fields: connectionCustomFieldsToForm(connection),
  };
}

export function formatMcpConfigJson(value: unknown): string {
  const config = buildMcpConfigFromForm(mcpConfigToFormValues({ config: value }));
  return JSON.stringify(config, null, 2);
}

function buildMcpAuth(values: Partial<McpServerFormValues>): NonNullable<McpConnectionConfig['auth']> {
  if ((values.auth_type || 'NONE') !== 'BEARER') {
    return { type: 'NONE' };
  }
  return {
    type: 'BEARER',
    token: buildMcpValue({ kind: 'SECRET', value: values.auth_token, secret_id: values.auth_secret_id }),
  };
}

function buildMcpNamedValues(entries: McpNamedValueFormEntry[]): McpNamedValueConfig[] {
  return entries
    .filter((entry) => isNonEmptyString(entry?.name))
    .map((entry) => ({
      name: entry.name!,
      value: buildMcpValue(entry),
    }));
}

function buildMcpValue(entry: McpNamedValueFormEntry): McpValueConfig {
  if ((entry.kind || 'PLAIN') === 'SECRET') {
    const value: McpValueConfig = { kind: 'SECRET' };
    if (isNonEmptyString(entry.value) && entry.value !== MCP_SECRET_MASK) value.value = entry.value;
    if (isNonEmptyString(entry.secret_id)) value.secret_id = entry.secret_id;
    return value;
  }
  return { kind: 'PLAIN', value: entry.value || '' };
}

function appendCustomConnectionFields(connection: McpConnectionConfig, fields: McpCustomFieldFormEntry[]): void {
  fields.filter((field) => isNonEmptyString(field?.name)).forEach((field) => {
    connection[field.name!] = field.value || '';
  });
}

function namedValueToForm(entryValue: unknown): McpNamedValueFormEntry {
  const entry = asRecord(entryValue);
  const value = asRecord(entry.value);
  const kind = normalizeValueKind(textValue(value.kind) || 'PLAIN');
  const secretId = textValue(value.secret_id);
  return {
    name: textValue(entry.name) || '',
    kind,
    value: kind === 'SECRET' ? (secretId ? MCP_SECRET_MASK : textValue(value.value) || '') : textValue(value.value) || '',
    secret_id: secretId || undefined,
  };
}

function connectionCustomFieldsToForm(connection: Record<string, unknown>): McpCustomFieldFormEntry[] {
  const standard = new Set(['type', 'command', 'args', 'cwd', 'url', 'auth']);
  return Object.entries(connection)
    .filter(([key]) => !standard.has(key))
    .map(([name, value]) => ({ name, value: value == null ? '' : String(value) }));
}

function normalizeConnectionType(value: string): McpConnectionType {
  return value.trim().toUpperCase() === 'REMOTE_ENDPOINT' ? 'REMOTE_ENDPOINT' : 'LOCAL_COMMAND';
}

function normalizeAuthType(value: string): McpAuthType {
  return value.trim().toUpperCase() === 'BEARER' ? 'BEARER' : 'NONE';
}

function normalizeValueKind(value: string): McpValueKind {
  return value.trim().toUpperCase() === 'SECRET' ? 'SECRET' : 'PLAIN';
}

function asRecord(value: unknown): Record<string, unknown> {
  return value && typeof value === 'object' && !Array.isArray(value) ? value as Record<string, unknown> : {};
}

function arrayValue(value: unknown): unknown[] {
  return Array.isArray(value) ? value : [];
}

function textValue(value: unknown): string {
  return typeof value === 'string' ? value : '';
}

function isNonEmptyString(value: unknown): value is string {
  return typeof value === 'string' && value.trim().length > 0;
}
