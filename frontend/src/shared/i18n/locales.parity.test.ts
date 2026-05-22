import { describe, expect, it } from 'vitest';

import en from './locales/en.json';
import ru from './locales/ru.json';

// Суффиксы CLDR-плюрализации зависят от языка: ru использует _one/_few/_many/_other,
// en — только _one/_other. Сравниваем базовые ключи без суффиксов.
const PLURAL_SUFFIX = /_(one|few|many|other)$/;

function baseKeyPaths(obj: Record<string, unknown>, prefix = ''): string[] {
  return Object.entries(obj).flatMap(([key, value]) => {
    const path = (prefix ? `${prefix}.${key}` : key).replace(PLURAL_SUFFIX, '');
    return value && typeof value === 'object' && !Array.isArray(value)
      ? baseKeyPaths(value as Record<string, unknown>, path)
      : [path];
  });
}

describe('locale key parity (en.json vs ru.json)', () => {
  it('both locales expose the same base key set', () => {
    expect(new Set(baseKeyPaths(ru as Record<string, unknown>)))
      .toEqual(new Set(baseKeyPaths(en as Record<string, unknown>)));
  });
});
