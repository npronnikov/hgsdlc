import { isMap, parseDocument, YAMLMap } from 'yaml';

export type ParameterPlacement = 'body' | 'header' | 'query';
export interface JenkinsParameterRow {
  name: string;
  value: string;
  in: ParameterPlacement;
  origin: 'legacy' | 'request';
  originalName?: string;
  originalValue?: string;
  originalNode?: unknown;
}

function document(source: string) {
  // Match SnakeYAML's YAML 1.1 scalar semantics for legacy parameters (on/off, numbers).
  const doc = parseDocument(source, { version: '1.1' });
  if (source.length > 16000 || doc.errors.length || !isMap(doc.contents)) throw new Error('invalid_yaml');
  return doc;
}

function legacyText(value: unknown): string {
  if (value === null) return 'null';
  if (Array.isArray(value)) return `[${value.map(legacyText).join(', ')}]`;
  if (typeof value === 'object') return `{${Object.entries(value as Record<string, unknown>)
    .map(([key, item]) => `${key}=${legacyText(item)}`).join(', ')}}`;
  return String(value);
}

export function readJenkinsParameters(source: string): JenkinsParameterRow[] {
  const doc = document(source);
  const config = doc.toJS({ maxAliasCount: 50 }) as Record<string, unknown>;
  const rows: JenkinsParameterRow[] = [];
  const job = config.job as { parameters?: unknown } | undefined;
  if (job?.parameters !== undefined) {
    if (!isMap(doc.getIn(['job', 'parameters'], true))) throw new Error('invalid_parameters');
    Object.entries(job.parameters as Record<string, unknown>).forEach(([name, value]) => {
      const text = legacyText(value);
      rows.push({ name, value: text, in: 'body', origin: 'legacy', originalName: name, originalValue: text,
        originalNode: doc.getIn(['job', 'parameters', name], true) });
    });
  }
  if (config.request !== undefined) {
    const request = config.request as { parameters?: unknown } | null;
    if (!request || typeof request !== 'object' || Array.isArray(request)
      || Object.keys(request).some(key => key !== 'parameters') || !Array.isArray(request.parameters)) {
      throw new Error('invalid_parameters');
    }
    for (const item of request.parameters) {
      if (!item || typeof item !== 'object' || Object.keys(item).length !== 3
        || typeof item.name !== 'string' || typeof item.value !== 'string'
        || !['body', 'header', 'query'].includes(item.in)) throw new Error('invalid_parameters');
      rows.push({ name: item.name, value: item.value, in: item.in, origin: 'request' });
    }
  }
  return rows;
}

/** FreeMarker string-literal escaping, including interpolation starts; JSON quoting is not FTL quoting. */
export function literalParameterValue(value: string): string {
  const escapes: Record<string, string> = { '\\': '\\\\', '"': '\\"', '{': '\\{',
    '\n': '\\n', '\r': '\\r', '\t': '\\t', '\b': '\\b', '\f': '\\f' };
  const encoded = Array.from(value).map(char => escapes[char]
    ?? (char.charCodeAt(0) < 32 ? `\\x${char.charCodeAt(0).toString(16).padStart(4, '0')}` : char)).join('');
  return '${"' + encoded + '"}';
}

export function updateJenkinsParameter(row: JenkinsParameterRow, field: 'name' | 'value' | 'in', value: string): JenkinsParameterRow {
  const next = { ...row, [field]: value } as JenkinsParameterRow;
  if (row.origin === 'legacy' && field === 'value' && /\$\{|<[/#@]|\[[#@]/.test(value)) next.origin = 'request';
  if (row.origin === 'legacy' && field === 'in' && value !== 'body') {
    next.origin = 'request';
    next.value = literalParameterValue(row.value);
  }
  return next;
}

export function writeJenkinsParameters(source: string, rows: JenkinsParameterRow[]): string {
  const doc = document(source);
  const legacy = new YAMLMap<string, unknown>();
  for (const row of rows.filter(item => item.origin === 'legacy')) {
    // Keep the YAML node, type and formatting when only another row or its name changes.
    const original = row.originalName !== undefined && row.value === row.originalValue
      ? row.originalNode ?? doc.getIn(['job', 'parameters', row.originalName], true) : undefined;
    legacy.set(row.name, original ?? row.value);
  }
  if (legacy.items.length) doc.setIn(['job', 'parameters'], legacy);
  else doc.deleteIn(['job', 'parameters']);
  const parameters = rows.filter(row => row.origin === 'request').map(({ name, value, in: location }) => ({ name, value, in: location }));
  // YAML 1.1 setIn creates !!omap for a missing intermediate map; use an ordinary mapping.
  if (parameters.length) doc.set('request', doc.createNode({ parameters }));
  else doc.delete('request');
  return doc.toString();
}

export function parameterRowsError(rows: JenkinsParameterRow[]): string | null {
  const bodyQuery = new Set<string>();
  const headers = new Set<string>();
  for (const row of rows) {
    if (!row.name.trim() || /\s|\p{Cc}/u.test(row.name) || row.name.length > 128) return 'name';
    const names = row.in === 'header' ? headers : bodyQuery;
    const key = row.in === 'header' ? row.name.toLowerCase() : row.name;
    if (names.has(key)) return 'duplicate';
    names.add(key);
  }
  return null;
}
