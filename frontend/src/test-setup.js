import '@testing-library/jest-dom/vitest';
import { configure } from '@testing-library/react';
import { afterEach } from 'vitest';
import { cleanup } from '@testing-library/react';

// findBy/waitFor дефолтно ждут 1000ms — под нагрузкой CI этого мало. Поднимаем глобально.
configure({ asyncUtilTimeout: 5000 });

afterEach(() => {
  cleanup();
});

// jsdom не реализует matchMedia / ResizeObserver, а antd их использует —
// добавляем минимальные заглушки, чтобы компоненты рендерились в тестах.
if (!window.matchMedia) {
  window.matchMedia = (query) => ({
    matches: false,
    media: query,
    onchange: null,
    addListener: () => {},
    removeListener: () => {},
    addEventListener: () => {},
    removeEventListener: () => {},
    dispatchEvent: () => false,
  });
}

if (!window.ResizeObserver) {
  window.ResizeObserver = class {
    observe() {}

    unobserve() {}

    disconnect() {}
  };
}

// jsdom localStorage может быть недоступен/сломан на некоторых версиях Node —
// ставим in-memory реализацию только если реальная не проходит roundtrip.
function localStorageWorks() {
  try {
    const k = '__ls_probe__';
    window.localStorage.setItem(k, '1');
    const ok = window.localStorage.getItem(k) === '1';
    window.localStorage.removeItem(k);
    return ok;
  } catch {
    return false;
  }
}

if (!localStorageWorks()) {
  const store = new Map();
  const fake = {
    getItem: (key) => (store.has(String(key)) ? store.get(String(key)) : null),
    setItem: (key, value) => { store.set(String(key), String(value)); },
    removeItem: (key) => { store.delete(String(key)); },
    clear: () => { store.clear(); },
    key: (i) => Array.from(store.keys())[i] ?? null,
    get length() { return store.size; },
  };
  Object.defineProperty(window, 'localStorage', { value: fake, configurable: true });
}
