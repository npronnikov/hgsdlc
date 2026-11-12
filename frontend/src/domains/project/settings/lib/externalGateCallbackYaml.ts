import { isMap, parseDocument } from 'yaml';

/** Add the visible callback default without replacing custom parameter names or placements. */
export function withCallbackParameter(source: string): string {
  const document = parseDocument(source, { version: '1.1' });
  if (document.errors.length || !isMap(document.contents)) throw new Error('invalid_yaml');
  const config = document.toJS({ maxAliasCount: 50 }) as Record<string, unknown>;
  const request = config.request as { parameters?: unknown } | undefined;
  if (request !== undefined && (!request || typeof request !== 'object' || Array.isArray(request)
    || !Array.isArray(request.parameters))) throw new Error('invalid_parameters');
  const parameters = (request?.parameters ?? []) as Array<{ name?: string; value?: string }>;
  if (parameters.some(parameter => typeof parameter?.value === 'string'
    && /^\$\{\s*gate(?:\.callback_url|\["callback_url"\])\s*\}$/.test(parameter.value))) return source;
  const names = new Set(parameters.map(parameter => parameter?.name));
  for (const section of [config.job, config.project]) {
    if (section && typeof section === 'object') {
      const legacy = section as { parameters?: Record<string, unknown>; variables?: Record<string, unknown> };
      Object.keys(legacy.parameters ?? legacy.variables ?? {}).forEach(name => names.add(name));
    }
  }
  let name = 'HGSDLC_CALLBACK_URL';
  for (let suffix = 2; names.has(name); suffix++) name = `HGSDLC_CALLBACK_URL_${suffix}`;
  const parameter = { name, value: '${gate.callback_url}', in: 'body' };
  if (request) document.addIn(['request', 'parameters'], parameter);
  else document.set('request', document.createNode({ parameters: [parameter] }));
  return document.toString();
}
