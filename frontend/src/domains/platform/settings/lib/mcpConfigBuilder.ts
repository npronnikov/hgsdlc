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
  command: '',
  arguments: [],
  url: '',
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
    ? values.arguments.map((item) => item?.value ?? '')
    : [];
  if (args.length > 0) config.connection.args = args;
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
    command: textValue(connection.command),
    arguments: arrayValue(connection.args).map((value) => ({ value: textValue(value) })),
    url: textValue(connection.url),
    auth_type: normalizeAuthType(textValue(auth.type) || 'NONE'),
    auth_token: textValue(token.value) || (textValue(token.secret_id) ? MCP_SECRET_MASK : ''),
    auth_secret_id: textValue(token.secret_id) || undefined,
    environment: arrayValue(config?.environment).map(namedValueToForm).filter((entry) => entry.name),
    headers: arrayValue(config?.headers).map(namedValueToForm).filter((entry) => entry.name),
    custom_fields: connectionCustomFieldsToForm(connection),
  };
}

// The JSON draft can contain values the text inputs cannot represent (e.g. nested
// custom fields). Apply only the changes made through the constructor.
export function updateMcpConfigFromForm(draft: unknown, values: Partial<McpServerFormValues>): Record<string, unknown> {
  const previous = buildMcpConfigFromForm(mcpConfigToFormValues({ config: draft }));
  const next = buildMcpConfigFromForm(values);
  const raw = asRecord(draft);
  const { connection: previousConnection, ...previousFields } = previous;
  const { connection: nextConnection, ...nextFields } = next;
  const rawConnection = { type: previousConnection.type, ...asRecord(raw.connection) };
  return {
    ...updateChangedFields(raw, previousFields, nextFields),
    connection: updateChangedFields(rawConnection, previousConnection, nextConnection),
  };
}

function updateChangedFields(raw: Record<string, unknown>, previous: Record<string, unknown>, next: Record<string, unknown>) {
  const updated = { ...raw };
  for (const key of new Set([...Object.keys(previous), ...Object.keys(next)])) {
    if (JSON.stringify(previous[key]) === JSON.stringify(next[key])) continue;
    if (next[key] !== undefined) updated[key] = next[key];
    else delete updated[key];
  }
  return updated;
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
    const text = field.value ?? '';
    if (!field.jsonType) {
      connection[field.name!] = text;
      return;
    }
    try {
      const parsed: unknown = JSON.parse(text);
      if (jsonValueType(parsed) === field.jsonType && (typeof parsed !== 'number' || Number.isFinite(parsed))) {
        connection[field.name!] = parsed;
        return;
      }
    } catch { /* Incomplete input while editing a JSON value. */ }
    throw new TypeError(field.name);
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
    value: textValue(value.value) || (kind === 'SECRET' && secretId ? MCP_SECRET_MASK : ''),
    secret_id: secretId || undefined,
  };
}

function connectionCustomFieldsToForm(connection: Record<string, unknown>): McpCustomFieldFormEntry[] {
  const standard = new Set(['type', 'command', 'args', 'url', 'auth']);
  return Object.entries(connection)
    .filter(([key]) => !standard.has(key))
    .map(([name, value]) => typeof value === 'string'
      ? { name, value }
      : { name, value: JSON.stringify(value), jsonType: jsonValueType(value) });
}

function jsonValueType(value: unknown): string {
  if (value === null) return 'null';
  return Array.isArray(value) ? 'array' : typeof value;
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
