/**
 * Тестовый резолвер i18n поверх ru.json: компоненты мастера рендерятся в тестах
 * через t() с русскими значениями макета (витест-стенд инициализирует i18n в EN).
 * Поддержка {{интерполяции}} и CLDR-плюрализации ru (_one/_few/_many/_other).
 */

import ru from '@shared/i18n/locales/ru.json';

type Dict = Record<string, unknown>;

function lookup(dict: Dict, key: string): unknown {
  let node: unknown = dict;
  for (const part of key.split('.')) {
    if (node == null || typeof node !== 'object') return undefined;
    node = (node as Dict)[part];
  }
  return node;
}

function ruPluralSuffix(count: number): string {
  const d10 = Math.abs(count) % 10;
  const d100 = Math.abs(count) % 100;
  if (d10 === 1 && d100 !== 11) return 'one';
  if (d10 >= 2 && d10 <= 4 && (d100 < 12 || d100 > 14)) return 'few';
  return 'many';
}

export function resolveRu(key: string, opts?: unknown): string {
  if (typeof opts === 'string') return opts;
  const o = (opts ?? {}) as Record<string, unknown>;
  let value = lookup(ru as Dict, key);
  if (value == null && typeof o.count === 'number') {
    value = lookup(ru as Dict, `${key}_${ruPluralSuffix(o.count)}`);
  }
  if (typeof value !== 'string') return key;
  return value.replace(/\{\{(\w+)\}\}/g, (_m, name: string) => String(o[name] ?? ''));
}
