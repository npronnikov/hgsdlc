import { describe, it, expect } from 'vitest';

import {
  INFO_PANEL_MIN_HEIGHT_PX,
  readStoredInfoPanelHeight,
  storeInfoPanelHeight,
} from './infoPanelHeight';

interface MockStorage {
  getItem: (key: string) => string | null;
  setItem: (key: string, value: string) => void;
}

function withMockStorage(run: () => void): void {
  const store = new Map<string, string>();
  const localStorage: MockStorage = {
    getItem: (key) => (store.has(key) ? (store.get(key) ?? null) : null),
    setItem: (key, value) => {
      store.set(key, String(value));
    },
  };
  const originalWindow = globalThis.window;
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  (globalThis as any).window = { localStorage };
  try {
    run();
  } finally {
    (globalThis as { window?: typeof originalWindow }).window = originalWindow;
  }
}

describe('infoPanelHeight storage helpers', () => {
  it('round-trips a stored height under its key', () => {
    withMockStorage(() => {
      storeInfoPanelHeight('runConsole.infoPanelHeightPx', 321.7);
      expect(readStoredInfoPanelHeight('runConsole.infoPanelHeightPx')).toBe(322);
    });
  });

  it('keeps per-page keys isolated', () => {
    withMockStorage(() => {
      storeInfoPanelHeight('runConsole.infoPanelHeightPx', 300);
      storeInfoPanelHeight('flowDebugger.infoPanelHeightPx', 400);
      expect(readStoredInfoPanelHeight('runConsole.infoPanelHeightPx')).toBe(300);
      expect(readStoredInfoPanelHeight('flowDebugger.infoPanelHeightPx')).toBe(400);
    });
  });

  it('returns null for missing or invalid values', () => {
    withMockStorage(() => {
      expect(readStoredInfoPanelHeight('missing.key')).toBeNull();
      storeInfoPanelHeight('bad.key', -5);
      expect(readStoredInfoPanelHeight('bad.key')).toBeNull();
    });
  });

  it('exposes a sane minimum constant', () => {
    expect(INFO_PANEL_MIN_HEIGHT_PX > 0).toBe(true);
  });
});
