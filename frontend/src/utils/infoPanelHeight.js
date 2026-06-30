// Общие константы и storage-хелперы для нижней info-панели с drag-resize.
// Раньше дублировались 1:1 в RunConsole.jsx и FlowDebugger.jsx (H3).
// Хелперы параметризованы storage-ключом, чтобы у каждой страницы была своя
// сохранённая высота (runConsole.* / flowDebugger.*).

export const INFO_PANEL_DEFAULT_HEIGHT_RATIO = 0.34;
export const INFO_PANEL_MIN_HEIGHT_PX = 220;
export const GRAPH_PANEL_MIN_HEIGHT_PX = 260;
export const PANEL_RESIZER_HEIGHT_PX = 10;

export function readStoredInfoPanelHeight(storageKey) {
  if (typeof window === 'undefined' || !window.localStorage) {
    return null;
  }
  try {
    const raw = window.localStorage.getItem(storageKey);
    const parsed = Number.parseFloat(raw || '');
    if (!Number.isFinite(parsed) || parsed <= 0) {
      return null;
    }
    return parsed;
  } catch (_) {
    return null;
  }
}

export function storeInfoPanelHeight(storageKey, height) {
  if (typeof window === 'undefined' || !window.localStorage || !Number.isFinite(height) || height <= 0) {
    return;
  }
  try {
    window.localStorage.setItem(storageKey, String(Math.round(height)));
  } catch (_) {
    // ignore localStorage errors
  }
}
