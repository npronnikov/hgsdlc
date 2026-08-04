/**
 * Агрегации над списком версий flow (draft/publish/major/minor).
 *
 * Перенесено из frontend/src/utils/flowVersionUtils.js (getLatestVersion,
 * getMaxPublishedMajor, getMaxPublishedMinorForMajor, getDraftForMajor — это
 * AGGREGATIONS над списком; примитивы parseMajorMinor/compareVersions живут в
 * @domains/catalog/lib/versionMath и реэкспортируются оттуда).
 *
 * Контракт версий: { value: string; status: string; resourceVersion?: number }.
 */

import {
  parseMajorMinor,
  compareVersions,
  DEFAULT_VERSION,
} from '@domains/catalog/lib';

/** Элемент списка версий для агрегаций. */
export interface VersionEntry {
  value: string;
  status: string;
  resourceVersion?: number;
  scope?: string;
  flowId?: string;
  label?: string;
}

type VersionEntryInput = ReadonlyArray<VersionEntry> | null | undefined;

/**
 * Latest-версия (опц. по статусу). Возвращает value или ''.
 * Порт getLatestVersion.
 */
export function getLatestVersion(
  versions: VersionEntryInput,
  status?: string,
): string {
  const candidates = (versions ?? []).filter((item) => !status || item.status === status);
  type Best = { value: string; parsed: { major: number; minor: number } };
  let best: Best | null = null;
  for (const item of candidates) {
    const parsed = parseMajorMinor(item.value);
    if (!parsed.valid) {
      continue;
    }
    if (best === null || compareVersions(parsed, best.parsed) > 0) {
      best = { value: item.value, parsed };
    }
  }
  return best ? best.value : '';
}

/**
 * Максимальная major среди опубликованных. null, если published-версий нет.
 * Порт getMaxPublishedMajor.
 */
export function getMaxPublishedMajor(versions: VersionEntryInput): number | null {
  let maxMajor: number | null = null;
  (versions ?? []).forEach((item) => {
    if (item.status !== 'published') return;
    const parsed = parseMajorMinor(item.value);
    if (!parsed.valid) return;
    if (maxMajor === null || parsed.major > maxMajor) {
      maxMajor = parsed.major;
    }
  });
  return maxMajor;
}

/**
 * Максимальная minor для конкретной major среди опубликованных. null, если нет.
 * Порт getMaxPublishedMinorForMajor.
 */
export function getMaxPublishedMinorForMajor(
  versions: VersionEntryInput,
  major: number,
): number | null {
  let maxMinor: number | null = null;
  (versions ?? []).forEach((item) => {
    if (item.status !== 'published') return;
    const parsed = parseMajorMinor(item.value);
    if (!parsed.valid || parsed.major !== major) return;
    if (maxMinor === null || parsed.minor > maxMinor) {
      maxMinor = parsed.minor;
    }
  });
  return maxMinor;
}

/**
 * Первая draft-версия для конкретной major. undefined, если нет.
 * Порт getDraftForMajor.
 */
export function getDraftForMajor(
  versions: VersionEntryInput,
  major: number,
): VersionEntry | undefined {
  return (versions ?? []).find((item) => {
    if (item.status !== 'draft') return false;
    const parsed = parseMajorMinor(item.value);
    return parsed.valid && parsed.major === major;
  });
}

/** Re-export для удобства потребителей (DEFAULT_VERSION использовался в useFlowEditor.js). */
export { DEFAULT_VERSION };
