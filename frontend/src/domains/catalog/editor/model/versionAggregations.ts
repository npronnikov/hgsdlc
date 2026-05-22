/**
 * Агрегации над списком версий (editor-specific).
 * Порт дословный из SkillEditor.jsx (getLatestVersion, getMaxPublishedMajor,
 * getMaxPublishedMinorForMajor, getDraftForMajor) — здесь не дублируем parseMajorMinor,
 * а берём готовый из lib/versionMath.
 *
 * Чистые функции, БЕЗ React/api.
 */

import { parseMajorMinor } from '../../lib/versionMath';
import type { CatalogVersionEntry } from './types';

/**
 * Latest version из списка (опционально со статусом).
 * Порт getLatestVersion: фильтр по status, выбор максимума по major→minor.
 */
export function getLatestVersion(
  versions: ReadonlyArray<CatalogVersionEntry>,
  status?: string,
): string {
  const candidates = versions.filter((item) => !status || item.status === status);
  let bestValue = '';
  let bestMajor = -1;
  let bestMinor = -1;
  let hasBest = false;
  candidates.forEach((item) => {
    const parsed = parseMajorMinor(item.value);
    if (!parsed.valid) return;
    if (!hasBest || parsed.major > bestMajor || (parsed.major === bestMajor && parsed.minor > bestMinor)) {
      hasBest = true;
      bestValue = item.value;
      bestMajor = parsed.major;
      bestMinor = parsed.minor;
    }
  });
  return hasBest ? bestValue : '';
}

/** Максимальный major среди опубликованных версий (или null). Порт getMaxPublishedMajor. */
export function getMaxPublishedMajor(
  versions: ReadonlyArray<CatalogVersionEntry>,
): number | null {
  let maxMajor: number | null = null;
  versions.forEach((item) => {
    if (item.status !== 'published') return;
    const parsed = parseMajorMinor(item.value);
    if (!parsed.valid) return;
    if (maxMajor === null || parsed.major > maxMajor) maxMajor = parsed.major;
  });
  return maxMajor;
}

/** Максимальный minor для конкретного major среди опубликованных (или null). Порт getMaxPublishedMinorForMajor. */
export function getMaxPublishedMinorForMajor(
  versions: ReadonlyArray<CatalogVersionEntry>,
  major: number,
): number | null {
  let maxMinor: number | null = null;
  versions.forEach((item) => {
    if (item.status !== 'published') return;
    const parsed = parseMajorMinor(item.value);
    if (!parsed.valid || parsed.major !== major) return;
    if (maxMinor === null || parsed.minor > maxMinor) maxMinor = parsed.minor;
  });
  return maxMinor;
}

/** Найти draft-версию для конкретного major. Порт getDraftForMajor. */
export function getDraftForMajor(
  versions: ReadonlyArray<CatalogVersionEntry>,
  major: number,
): CatalogVersionEntry | undefined {
  return versions.find((item) => {
    if (item.status !== 'draft') return false;
    const parsed = parseMajorMinor(item.value);
    return parsed.valid && parsed.major === major;
  });
}
