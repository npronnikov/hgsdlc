import '@testing-library/jest-dom/vitest';
import { afterEach } from 'vitest';
import { cleanup, configure } from '@testing-library/react';
import { initI18n } from '@shared/i18n/index';

// findBy/waitFor дефолтно ждут 1000ms — на слабых/перегруженных CI-раннерах (collect ~60s,
// весь прогон >140s) этого не хватает даже при 5s. Поднимаем до 20s глобально. Локально это
// не замедляет: ожидание завершается сразу, как только условие выполнено.
configure({ asyncUtilTimeout: 20000 });

// Инициализируем i18n один раз для всех тестов — иначе useTranslation в компонентах,
// использующих t() (VersionModal, AppShell и т.д.), вешает тест на suspense-фолбэке.
// Совпадает с тем, что делает app/main.tsx в рантайме; initI18n() идемпотентен.
initI18n();

afterEach(() => {
  cleanup();
});

// jsdom logs "Not implemented" when libraries pass pseudoElt; app dependencies
// only need the computed style object, so ignore the pseudo argument in tests.
const realGetComputedStyle = window.getComputedStyle.bind(window);
window.getComputedStyle = (element: Element): CSSStyleDeclaration =>
  realGetComputedStyle(element);

// FileEditorPane measures text with a 2d canvas context. jsdom ships the method
// as a not-implemented stub, so provide the tiny subset used by the component.
if (window.HTMLCanvasElement) {
  Object.defineProperty(window.HTMLCanvasElement.prototype, 'getContext', {
    configurable: true,
    writable: true,
    value(type: string) {
      if (type !== '2d') {
        return null;
      }
      return {
        font: '',
        measureText: (text: string) => ({ width: String(text ?? '').length * 7 }),
      };
    },
  });
}

// jsdom не реализует matchMedia / ResizeObserver, а antd их использует —
// добавляем минимальные заглушки, чтобы компоненты рендерились в тестах.
if (!window.matchMedia) {
  window.matchMedia = (query: string): MediaQueryList => ({
    matches: false,
    media: query,
    onchange: null,
    addListener: () => {},
    removeListener: () => {},
    addEventListener: () => {},
    removeEventListener: () => {},
    dispatchEvent: () => false,
  } as MediaQueryList);
}

if (!window.ResizeObserver) {
  window.ResizeObserver = class {
    observe(): void {}
    unobserve(): void {}
    disconnect(): void {}
  };
}

// jsdom localStorage может быть недоступен/сломан на некоторых версиях Node —
// ставим in-memory реализацию только если реальная не проходит roundtrip.
function localStorageWorks(): boolean {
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
  const store = new Map<string, string>();
  const fake: Storage = {
    getItem: (key: string) => (store.has(String(key)) ? store.get(String(key)) ?? null : null),
    setItem: (key: string, value: string) => { store.set(String(key), String(value)); },
    removeItem: (key: string) => { store.delete(String(key)); },
    clear: () => { store.clear(); },
    key: (i: number) => Array.from(store.keys())[i] ?? null,
    get length(): number { return store.size; },
  };
  Object.defineProperty(window, 'localStorage', { value: fake, configurable: true });
}
