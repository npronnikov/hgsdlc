function formatUtcDate(value) {
  const parsed = new Date(value);
  if (Number.isNaN(parsed.getTime())) {
    return '—';
  }
  return new Intl.DateTimeFormat('en-GB', {
    day: '2-digit',
    month: 'short',
    year: 'numeric',
    timeZone: 'UTC',
  }).format(parsed).replace(',', '');
}

export function buildProjectAutonomyPath(projectId) {
  return `/projects/${projectId}/autonomy`;
}

export function buildProjectAutonomyCompareLabel(period) {
  if (!period) {
    return '';
  }
  return `${formatUtcDate(period.current_from)} - ${formatUtcDate(period.current_to)} vs ${formatUtcDate(period.previous_from)} - ${formatUtcDate(period.previous_to)} (UTC)`;
}
