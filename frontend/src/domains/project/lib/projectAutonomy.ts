/**
 * Маршруты/форматтеры project autonomy. Порт дословный из
 * frontend/src/utils/projectAutonomy.js.
 */

function formatUtcDate(value: string | null | undefined): string {
  if (!value) return '—';
  const parsed = new Date(value);
  if (Number.isNaN(parsed.getTime())) {
    return '—';
  }
  return new Intl.DateTimeFormat('en-GB', {
    day: '2-digit',
    month: 'short',
    year: 'numeric',
    timeZone: 'UTC',
  })
    .format(parsed)
    .replace(',', '');
}

export function buildProjectAutonomyPath(projectId: string | null | undefined): string {
  return `/projects/${projectId || ''}/autonomy`;
}

export interface AutonomyPeriod {
  current_from?: string | null;
  current_to?: string | null;
  previous_from?: string | null;
  previous_to?: string | null;
}

export function buildProjectAutonomyCompareLabel(period: AutonomyPeriod | null | undefined): string {
  if (!period) {
    return '';
  }
  return `${formatUtcDate(period.current_from)} - ${formatUtcDate(period.current_to)} vs ${formatUtcDate(period.previous_from)} - ${formatUtcDate(period.previous_to)} (UTC)`;
}
