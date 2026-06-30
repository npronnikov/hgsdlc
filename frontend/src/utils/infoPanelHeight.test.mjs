import test from 'node:test';
import assert from 'node:assert/strict';
import {
  readStoredInfoPanelHeight,
  storeInfoPanelHeight,
  INFO_PANEL_MIN_HEIGHT_PX,
} from './infoPanelHeight.js';

function withMockStorage(run) {
  const store = new Map();
  const originalWindow = global.window;
  global.window = {
    localStorage: {
      getItem: (key) => (store.has(key) ? store.get(key) : null),
      setItem: (key, value) => store.set(key, String(value)),
    },
  };
  try {
    run(store);
  } finally {
    global.window = originalWindow;
  }
}

test('infoPanelHeight storage helpers', async (t) => {
  await t.test('round-trips a stored height under its key', () => {
    withMockStorage(() => {
      storeInfoPanelHeight('runConsole.infoPanelHeightPx', 321.7);
      assert.equal(readStoredInfoPanelHeight('runConsole.infoPanelHeightPx'), 322);
    });
  });

  await t.test('keeps per-page keys isolated', () => {
    withMockStorage(() => {
      storeInfoPanelHeight('runConsole.infoPanelHeightPx', 300);
      storeInfoPanelHeight('flowDebugger.infoPanelHeightPx', 400);
      assert.equal(readStoredInfoPanelHeight('runConsole.infoPanelHeightPx'), 300);
      assert.equal(readStoredInfoPanelHeight('flowDebugger.infoPanelHeightPx'), 400);
    });
  });

  await t.test('returns null for missing or invalid values', () => {
    withMockStorage(() => {
      assert.equal(readStoredInfoPanelHeight('missing.key'), null);
      storeInfoPanelHeight('bad.key', -5);
      assert.equal(readStoredInfoPanelHeight('bad.key'), null);
    });
  });

  await t.test('exposes a sane minimum constant', () => {
    assert.ok(INFO_PANEL_MIN_HEIGHT_PX > 0);
  });
});
