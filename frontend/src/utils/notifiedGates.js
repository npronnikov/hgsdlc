// Учёт уже показанных уведомлений о гейтах в sessionStorage
// (вынесено из pages/RunConsole.jsx, H2). Ограничивает историю MAX_NOTIFIED_GATES.

export const NOTIFIED_GATES_STORAGE_KEY = 'runConsole.notifiedGates';
export const MAX_NOTIFIED_GATES = 20;

export function readNotifiedGatesFromSession() {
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
    return parsed.filter((value) => typeof value === 'string' && value.length > 0);
  } catch (_) {
    return [];
  }
}

export function writeNotifiedGatesToSession(keys) {
  if (typeof window === 'undefined' || !window.sessionStorage) {
    return;
  }
  try {
    window.sessionStorage.setItem(NOTIFIED_GATES_STORAGE_KEY, JSON.stringify(keys));
  } catch (_) {
    // ignore session storage errors
  }
}

export function hasGateBeenNotified(key) {
  return readNotifiedGatesFromSession().includes(key);
}

export function markGateNotified(key) {
  const current = readNotifiedGatesFromSession().filter((item) => item !== key);
  current.push(key);
  const trimmed = current.slice(-MAX_NOTIFIED_GATES);
  writeNotifiedGatesToSession(trimmed);
}
