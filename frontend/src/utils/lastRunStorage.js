// Хранение id последнего открытого прогона в localStorage.
// localStorage может быть недоступен (приватный режим браузера, sandbox-iframe,
// SSR/jsdom без --localstorage-file) — доступ обёрнут в guard + try/catch,
// как в notifiedGates.js / infoPanelHeight.js.

export const LAST_RUN_ID_STORAGE_KEY = 'lastRunId';

export function readLastRunId() {
  if (typeof window === 'undefined' || !window.localStorage) {
    return null;
  }
  try {
    return window.localStorage.getItem(LAST_RUN_ID_STORAGE_KEY);
  } catch (_) {
    return null;
  }
}

export function writeLastRunId(runId) {
  if (typeof window === 'undefined' || !window.localStorage || !runId) {
    return;
  }
  try {
    window.localStorage.setItem(LAST_RUN_ID_STORAGE_KEY, runId);
  } catch (_) {
    // ignore localStorage errors
  }
}
