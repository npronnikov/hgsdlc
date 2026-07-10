import '@testing-library/jest-dom/vitest';
import { afterEach } from 'vitest';
import { cleanup, configure } from '@testing-library/react';

// findBy/waitFor дефолтно ждут 1000ms — на слабых/перегруженных CI-раннерах (collect ~60s,
// весь прогон >140s) этого не хватает даже при 5s. Поднимаем до 20s глобально. Локально это
// не замедляет: ожидание завершается сразу, как только условие выполнено.
configure({ asyncUtilTimeout: 20000 });

afterEach(() => {
  cleanup();
});

// jsdom logs "Not implemented" when libraries pass pseudoElt; app dependencies
// only need the computed style object, so ignore the pseudo argument in tests.
const realGetComputedStyle = window.getComputedStyle.bind(window);
window.getComputedStyle = (element) => realGetComputedStyle(element);

// FileEditorPane measures text with a 2d canvas context. jsdom ships the method
// as a not-implemented stub, so provide the tiny subset used by the component.
if (window.HTMLCanvasElement) {
  Object.defineProperty(window.HTMLCanvasElement.prototype, 'getContext', {
    configurable: true,
    writable: true,
    value(type) {
      if (type !== '2d') {
        return null;
      }
      return {
        font: '',
        measureText: (text) => ({ width: String(text ?? '').length * 7 }),
      };
    },
  });
}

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
