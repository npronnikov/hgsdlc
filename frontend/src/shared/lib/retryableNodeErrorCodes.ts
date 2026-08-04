export function normalizeRetryableErrorCode(code: unknown): string {
  return String(code || '').trim().toLowerCase();
}

export function buildRetryableErrorCodeSet(codes: unknown): Set<string> {
  if (!Array.isArray(codes)) {
    return new Set();
  }
  return new Set(
    codes
      .map(normalizeRetryableErrorCode)
      .filter((code) => code.length > 0),
  );
}

export function formatRetryableErrorCodeLabel(code: string): string {
  return code
    .toLowerCase()
    .split('_')
    .filter(Boolean)
    .map((part) => `${part.charAt(0).toUpperCase()}${part.slice(1)}`)
    .join(' ');
}
