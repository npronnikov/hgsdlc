import { describe, it, expect } from 'vitest';

import { defaultMcpConfigTemplate, formatMcpConfigJson } from './settingsDefaults';

describe('defaultMcpConfigTemplate', () => {
  it('HTTP-шаблон содержит ровно ключи бэкенда (url/bearer_token_env_var/static_headers/env_headers)', () => {
    const parsed = JSON.parse(defaultMcpConfigTemplate('HTTP'));
    expect(Object.keys(parsed).sort()).toEqual(
      ['bearer_token_env_var', 'env_headers', 'static_headers', 'url'],
    );
  });

  it('HTTP-шаблон НЕ содержит устаревшие ключи (headers/env_vars) — бэкенд их отвергает', () => {
    const parsed = JSON.parse(defaultMcpConfigTemplate('HTTP'));
    expect(parsed).not.toHaveProperty('headers');
    expect(parsed).not.toHaveProperty('env_vars');
  });

  it('STDIO-шаблон содержит command (обязательный) + args/cwd/env_vars', () => {
    const parsed = JSON.parse(defaultMcpConfigTemplate('STDIO'));
    expect(parsed).toHaveProperty('command');
    expect(Array.isArray(parsed.args)).toBe(true);
    expect(typeof parsed.cwd).toBe('string');
    expect(Array.isArray(parsed.env_vars)).toBe(true);
  });

  it('по умолчанию (без аргумента) — STDIO-шаблон', () => {
    expect(defaultMcpConfigTemplate()).toBe(defaultMcpConfigTemplate('STDIO'));
  });
});

describe('formatMcpConfigJson', () => {
  it('объект pretty-print с trailing newline', () => {
    const out = formatMcpConfigJson({ command: 'npx' });
    expect(out.endsWith('\n')).toBe(true);
    expect(JSON.parse(out)).toEqual({ command: 'npx' });
  });

  it('строка передаётся как есть', () => {
    expect(formatMcpConfigJson('{"a":1}')).toBe('{"a":1}');
  });

  it('null/undefined → шаблон по транспорту', () => {
    expect(formatMcpConfigJson(null)).toBe(defaultMcpConfigTemplate('STDIO'));
    expect(formatMcpConfigJson(undefined, 'HTTP')).toBe(defaultMcpConfigTemplate('HTTP'));
  });
});
