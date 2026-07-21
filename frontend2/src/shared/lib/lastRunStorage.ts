/**
 * Хранение id последнего открытого рана в localStorage.
 * Порт дословный из frontend/src/utils/lastRunStorage.js.
 *
 * Чистая localStorage-утилита (без сети/React), используется из нескольких доменов
 * (project, runtime), поэтому живёт в shared и подключается через @shared/index.
 */

export const LAST_RUN_ID_STORAGE_KEY = 'lastRunId';

export function readLastRunId(): string | null {
  if (typeof window === 'undefined' || !window.localStorage) {
    return null;
  }
  try {
    return window.localStorage.getItem(LAST_RUN_ID_STORAGE_KEY);
  } catch {
    return null;
  }
}

export function writeLastRunId(runId: string | null | undefined): void {
  if (typeof window === 'undefined' || !window.localStorage || !runId) {
    return;
  }
  try {
    window.localStorage.setItem(LAST_RUN_ID_STORAGE_KEY, runId);
  } catch {
    // ignore localStorage errors
  }
}
