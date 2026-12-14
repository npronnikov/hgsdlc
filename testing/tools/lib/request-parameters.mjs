const sensitive = /authorization|cookie|token|password|secret|jenkins-crumb/i;

function displayValue(name, value) {
  if (sensitive.test(name)) return '[REDACTED]';
  if (typeof value === 'string' && /^[\[{]/.test(value.trim())) {
    try { value = JSON.parse(value); } catch { /* Plain text stays plain text. */ }
  }
  if (Array.isArray(value)) return value.map(item => displayValue('', item));
  if (value && typeof value === 'object') {
    return Object.fromEntries(Object.entries(value).map(([key, item]) => [key, displayValue(key, item)]));
  }
  return value;
}

/** Preserve duplicate fields and pretty-print JSON values such as REPOSITORIES. */
export function formatRequestParameters(body, headers, query) {
  return [['body', body], ['headers', headers], ['query', query]].map(([source, entries]) => {
    const values = [...entries].map(([name, value]) => {
      const formatted = JSON.stringify(displayValue(name, value), null, 2).replaceAll('\n', '\n    ');
      return `  ${JSON.stringify(name)} = ${formatted}`;
    });
    return `${source}:${values.length ? `\n${values.join('\n')}` : ' (empty)'}`;
  }).join('\n');
}
