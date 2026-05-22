import type { TFunction } from 'i18next';

export function formatTimingCoverage(t: TFunction, key: string, count: number | undefined, total: number | undefined) {
  if (count == null || total == null || !Number.isInteger(count) || !Number.isInteger(total)
      || count < 0 || total < count) return t('analytics.coverageUnavailable');
  return t(key, { count, total });
}
