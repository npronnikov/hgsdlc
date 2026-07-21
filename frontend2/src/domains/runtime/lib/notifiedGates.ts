/**
 * Учёт уже показанных уведомлений о гейтах в sessionStorage.
 * Перенос из frontend/src/utils/notifiedGates.js. Ограничивает историю MAX_NOTIFIED_GATES.
 */

export const NOTIFIED_GATES_STORAGE_KEY = 'runConsole.notifiedGates';
export const MAX_NOTIFIED_GATES = 20;

export function readNotifiedGatesFromSession(): string[] {
  if (typeof window === 'undefined' || !window.sessionStorage) {
    return [];
  }
  try {
    const raw = window.sessionStorage.getItem(NOTIFIED_GATES_STORAGE_KEY);
    if (!raw) {
      return [];
    }
    const parsed = JSON.parse(raw);
    if (!Array.isArray(parsed)) {
      return [];
    }
    return parsed.filter((value): value is string => typeof value === 'string' && value.length > 0);
  } catch {
    return [];
  }
}

export function writeNotifiedGatesToSession(keys: string[]): void {
  if (typeof window === 'undefined' || !window.sessionStorage) {
    return;
  }
  try {
    window.sessionStorage.setItem(NOTIFIED_GATES_STORAGE_KEY, JSON.stringify(keys));
  } catch {
    // ignore session storage errors
  }
}

export function hasGateBeenNotified(key: string): boolean {
  return readNotifiedGatesFromSession().includes(key);
}

export function markGateNotified(key: string): void {
  const current = readNotifiedGatesFromSession().filter((item) => item !== key);
  current.push(key);
  const trimmed = current.slice(-MAX_NOTIFIED_GATES);
  writeNotifiedGatesToSession(trimmed);
}
