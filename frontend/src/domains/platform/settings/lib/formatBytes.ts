/**
 * formatBytes — human-readable размер (1 знак после запятой, байты — целым);
 * units — локализованные [Б, КБ, МБ, ГБ, ТБ], по умолчанию EN-нейтральные.
 */

const DEFAULT_UNITS = ['B', 'KB', 'MB', 'GB', 'TB'] as const;

export function formatBytes(
  bytes: number | null | undefined,
  units: readonly string[] = DEFAULT_UNITS,
): string {
  const size = Number(bytes || 0);
  if (!Number.isFinite(size) || size <= 0) return `0 ${units[0]}`;
  let value = size;
  let unit = 0;
  while (value >= 1024 && unit < units.length - 1) {
    value /= 1024;
    unit += 1;
  }
  return `${unit === 0 ? Math.round(value) : value.toFixed(1)} ${units[unit]}`;
}
