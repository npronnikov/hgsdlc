/**
 * Локальные форматтеры для домена autonomy (порт дословный из pages/Autonomy.jsx).
 * numberFormat intentionally ru-RU (как в v1).
 */

const numberFormat = new Intl.NumberFormat('ru-RU');

export function formatInteger(value: number | null | undefined): string {
  return numberFormat.format(Number(value || 0));
}

export function formatDecimal(value: number | null | undefined): string {
  const numeric = Number(value || 0);
  return Number.isInteger(numeric) ? `${numeric}` : `${numeric.toFixed(2).replace(/\.?0+$/, '')}`;
}

export function formatMinutes(value: number | null | undefined): string {
  const minutes = Number(value || 0);
  if (minutes < 60) {
    return `${formatDecimal(minutes)} min`;
  }
  const hours = Math.floor(minutes / 60);
  const restMinutes = Math.round((minutes % 60) * 100) / 100;
  return restMinutes > 0 ? `${hours} h ${formatDecimal(restMinutes)} min` : `${hours} h`;
}

export function signedValue(value: number | null | undefined, suffix = ''): string {
  const numeric = Number(value || 0);
  if (numeric === 0) {
    return `0${suffix}`;
  }
  return `${numeric > 0 ? '+' : ''}${formatDecimal(numeric)}${suffix}`;
}

export type AutonomyTone = 'positive' | 'negative' | 'neutral';

export function deltaTone(value: number | null | undefined, invert = false): AutonomyTone {
  const numeric = Number(value || 0);
  if (numeric === 0) {
    return 'neutral';
  }
  const positive = invert ? numeric < 0 : numeric > 0;
  return positive ? 'positive' : 'negative';
}

export function rankRowClassName(index: number, total: number): string {
  if (index < 2) {
    return 'autonomy-table-row autonomy-table-row-top';
  }
  if (index >= total - 1) {
    return 'autonomy-table-row autonomy-table-row-bottom';
  }
  return 'autonomy-table-row';
}
