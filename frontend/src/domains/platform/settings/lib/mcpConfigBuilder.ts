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
const CONNECTION_FIELDS = new Set(['type', 'command', 'args', 'url', 'httpUrl', 'auth']);

export class McpCustomFieldError extends Error {
  constructor(readonly fieldName: string, readonly reason: 'reserved' | 'type') {
    super(fieldName);
  }
}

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
  stdio_cwd: undefined,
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

// Only a transport change replaces the entire connection. Other edits leave unrelated JSON intact.
export function buildMcpConfigFromForm(
  values: Partial<McpServerFormValues> = {},
  source?: unknown,
  changed?: Partial<McpServerFormValues>,
): McpConfig {
  const type = values.connection_type || 'LOCAL_COMMAND';
  const raw = asRecord(source);
  const previous = asRecord(raw.connection);
  const reset = !changed || type !== textValue(previous.type).trim().toUpperCase();
  const edit = (key: keyof McpServerFormValues) => reset || key in changed;
  const connection: McpConnectionConfig = reset ? { type } : { ...previous, type };
  const config: McpConfig = { ...raw, connection };
  if (reset) {
    delete config.environment;
    delete config.headers;
  }
  if (type === 'REMOTE_ENDPOINT') {
    if (edit('url')) {
      connection.url = values.url || '';
      if (typeof connection.httpUrl === 'string' && connection.httpUrl === previous.url) {
        connection.httpUrl = connection.url;
      }
    }
    if (edit('auth_type') || edit('auth_token')) connection.auth = buildMcpAuth(values);
  } else {
    if (edit('command')) connection.command = values.command || '';
    if (edit('arguments')) {
      const args = values.arguments?.filter(item => item?.explicitEmpty || item?.value)
        .map(item => item.value ?? '');
      if (args?.length) connection.args = args;
      else delete connection.args;
    }
  }
  const field = type === 'REMOTE_ENDPOINT' ? 'headers' : 'environment';
  if (edit(field)) {
    const entries = buildMcpNamedValues(values[field] || []);
    if (entries.length) config[field] = entries;
    else delete config[field];
  }
  // A failed switch leaves the draft on its previous transport. Recheck the visible fields on return.
  if (edit('custom_fields') || changed?.connection_type) {
    for (const key of Object.keys(connection)) {
      if (!CONNECTION_FIELDS.has(key)) delete connection[key];
    }
    appendCustomConnectionFields(connection, values.custom_fields || []);
    if (type === 'REMOTE_ENDPOINT' && previous.type === 'LOCAL_COMMAND') delete connection.cwd;
  }
  return config;
}

// Normalize a private copy on load or JSON input. Form edits already produce normalized values.
export function buildMcpDraft(config: unknown, text?: string) {
  const raw = asRecord(config);
  const connection = asRecord(raw.connection);
  const auth = asRecord(connection.auth);
  const authType = textValue(auth.type).trim().toUpperCase();
  if (authType !== 'BEARER' && 'token' in auth) {
    delete auth.token;
    // Keep partially typed auth types editable until NONE is complete.
    if (authType === 'NONE') text = undefined;
  }
  normalizeKind(auth.token);
  for (const field of ['environment', 'headers']) {
    for (const item of arrayValue(raw[field])) {
      const entry = asRecord(item);
      if (field === 'environment' && typeof entry.name === 'string') entry.name = entry.name.trim();
      normalizeKind(entry.value);
    }
  }
  return { text: text ?? JSON.stringify(config, null, 2), config, incompatibleField: incompatibleField(raw, connection) };
}

function normalizeKind(input: unknown) {
  const value = asRecord(input);
  const kind = textValue(value.kind).trim().toUpperCase();
  if (kind === 'PLAIN' || kind === 'SECRET') value.kind = kind;
}

function incompatibleField(config: Record<string, unknown>, connection: Record<string, unknown>) {
  const type = textValue(connection.type).trim().toUpperCase();
  if (type === 'LOCAL_COMMAND' && arrayValue(config.headers).length) return 'headers';
  if (type === 'REMOTE_ENDPOINT' && arrayValue(config.environment).length) return 'environment';
  const fields = type === 'LOCAL_COMMAND' ? ['url', 'httpUrl', 'auth']
    : type === 'REMOTE_ENDPOINT' ? ['command', 'args'] : [];
  const field = fields.find(key => Object.hasOwn(connection, key));
  return field && `connection.${field}`;
}

type McpFormSource = Partial<Pick<McpServer, 'canonical_name' | 'description' | 'enabled' | 'transport'>> & { config?: unknown };

export function mcpConfigToFormValues(server: McpFormSource | null = null): McpServerFormValues {
  const config = asRecord(server?.config);
  const connection = asRecord(config.connection);
  const connectionType = normalizeConnectionType(
    textValue(connection.type) || (server?.transport === 'HTTP' ? 'REMOTE_ENDPOINT' : 'LOCAL_COMMAND'),
  );
  const remote = connectionType === 'REMOTE_ENDPOINT';
  const auth = remote ? asRecord(connection.auth) : {};
  const authType = normalizeAuthType(textValue(auth.type));
  const token = authType === 'BEARER' ? asRecord(auth.token) : {};
  return {
    ...DEFAULT_MCP_FORM_VALUES,
    canonical_name: server?.canonical_name ?? '',
    description: server?.description ?? '',
    connection_type: connectionType,
    command: remote ? '' : textValue(connection.command),
    arguments: remote ? [] : arrayValue(connection.args).map(value => ({
      value: textValue(value), explicitEmpty: value === '',
    })),
    url: remote ? textValue(connection.url) : '',
    auth_type: authType,
    auth_token_kind: textValue(token.kind).toUpperCase() === 'PLAIN' ? 'PLAIN' : 'SECRET',
    auth_token: textValue(token.value),
    auth_secret_id: textValue(token.secret_id) || undefined,
    environment: remote ? [] : arrayValue(config.environment).map(namedValueToForm).filter((entry) => entry.name),
    headers: !remote ? [] : arrayValue(config.headers).map(namedValueToForm).filter((entry) => entry.name),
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
    token: buildMcpValue({ kind: values.auth_token_kind ?? 'SECRET', value: values.auth_token, secret_id: values.auth_secret_id }),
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
  for (const field of fields) {
    const name = field?.name;
    if (!isNonEmptyString(name)) continue;
    if (CONNECTION_FIELDS.has(name)) throw new McpCustomFieldError(name, 'reserved');
    const text = field.value ?? '';
    if (!field.jsonType) {
      connection[name] = text;
      continue;
    }
    try {
      const parsed: unknown = JSON.parse(text);
      if (jsonValueType(parsed) === field.jsonType && (typeof parsed !== 'number' || Number.isFinite(parsed))) {
        connection[name] = parsed;
        continue;
      }
    } catch { /* Incomplete input while editing a JSON value. */ }
    throw new McpCustomFieldError(name, 'type');
  }
}

function namedValueToForm(entryValue: unknown): McpNamedValueFormEntry {
  const entry = asRecord(entryValue);
  const value = asRecord(entry.value);
  const kind = normalizeValueKind(textValue(value.kind) || 'PLAIN');
  const secretId = textValue(value.secret_id);
  return {
    name: textValue(entry.name) || '',
    kind,
    value: textValue(value.value),
    secret_id: secretId || undefined,
  };
}

function connectionCustomFieldsToForm(connection: Record<string, unknown>): McpCustomFieldFormEntry[] {
  return Object.entries(connection)
    .filter(([key]) => !CONNECTION_FIELDS.has(key))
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
