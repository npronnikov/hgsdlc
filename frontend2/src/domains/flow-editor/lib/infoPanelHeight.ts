/**
 * Shared constants and storage helpers for the bottom info panel with drag-resize.
 * Ported 1:1 from frontend/src/utils/infoPanelHeight.js. Previously duplicated
 * verbatim in RunConsole.jsx and FlowDebugger.jsx (H3).
 *
 * Helpers are parameterised by the storage key, so each page keeps its own
 * persisted height (runConsole.* / flowDebugger.*).
 */

export const INFO_PANEL_DEFAULT_HEIGHT_RATIO = 0.34;
export const INFO_PANEL_MIN_HEIGHT_PX = 220;
export const GRAPH_PANEL_MIN_HEIGHT_PX = 260;
export const PANEL_RESIZER_HEIGHT_PX = 10;

export function readStoredInfoPanelHeight(storageKey: string): number | null {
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
  } catch {
    return null;
  }
}

export function storeInfoPanelHeight(storageKey: string, height: number): void {
  if (typeof window === 'undefined' || !window.localStorage || !Number.isFinite(height) || height <= 0) {
    return;
  }
  try {
    window.localStorage.setItem(storageKey, String(Math.round(height)));
  } catch {
    // ignore localStorage errors
  }
}
