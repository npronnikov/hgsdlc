/**
 * Версионная арифметика каталога. Чистые функции, БЕЗ React/api.
 *
 * Порт из frontend/src/utils/flowVersionUtils.js (каноничный источник parseMajorMinor;
 * дубликаты в pages/{FlowEditor,SkillEditor,SubagentEditor}.jsx — 3 копии — отсюда убираем).
 * Здесь — универсальные примитивы: parse + compare + next. Агрегации над списком версий
 * (getLatestVersion/getMaxPublishedMajor/…) принадлежат фиче editor/version-dropdown.
 */

/** Дефолтная версия (source: DEFAULT_VERSION = '0.1'). */
export const DEFAULT_VERSION = '0.1';

/** Результат разбора major.minor. */
export interface MajorMinor {
  major: number;
  minor: number;
  valid: boolean;
}

/**
 * Разобрать версию вида major.minor (опц. patch — отбрасывается).
 * Порт parseMajorMinor:
 *   - пустой/null → fallback на DEFAULT_VERSION ('0.1') → {0,1,valid:true};
 *   - не матчит /^\d+\.\d+(\.\d+)?$/ → {0,0,valid:false};
 *   - иначе {Number(major), Number(minor), valid:true}.
 */
export function parseMajorMinor(version: string | null | undefined): MajorMinor {
  const normalized = (version ?? '').trim() || DEFAULT_VERSION;
  const match = normalized.match(/^(\d+)\.(\d+)(?:\.\d+)?$/);
  if (!match) {
    return { major: 0, minor: 0, valid: false };
  }
  const majorGroup = match[1];
  const minorGroup = match[2];
  if (majorGroup === undefined || minorGroup === undefined) {
    return { major: 0, minor: 0, valid: false };
  }
  return { major: Number(majorGroup), minor: Number(minorGroup), valid: true };
}

/** Сравнить две версии (major, затем minor). >0 если a>b, 0 если равны, <0 если a<b. Порт compareVersions. */
export function compareVersions(
  a: { major: number; minor: number },
  b: { major: number; minor: number },
): number {
  if (a.major !== b.major) return a.major - b.major;
  return a.minor - b.minor;
}

/** Следующая major-версия: '{major+1}.0'. Невалидная → '1.0'. Порт nextMajorVersion. */
export function nextMajorVersion(version: string | null | undefined): string {
  const parsed = parseMajorMinor(version);
  const major = parsed.valid ? parsed.major : 0;
  return `${major + 1}.0`;
}

/** Следующая minor-версия: '{major}.{minor+1}'. Невалидная → DEFAULT_VERSION. Порт nextMinorVersion. */
export function nextMinorVersion(version: string | null | undefined): string {
  const parsed = parseMajorMinor(version);
  if (!parsed.valid) return DEFAULT_VERSION;
  return `${parsed.major}.${parsed.minor + 1}`;
}
