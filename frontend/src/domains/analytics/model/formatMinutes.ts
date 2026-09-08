/** Formats decimal minutes as minutes.seconds, with two digits for seconds. */
export function formatMinutes(value: number | null | undefined): string {
  if (value == null || !Number.isFinite(value)) return '—';
  const seconds = Math.round(value * 60);
  return `${Math.floor(seconds / 60)}.${String(seconds % 60).padStart(2, '0')}`;
}
