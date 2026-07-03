import '@testing-library/jest-dom/vitest';
import { afterEach } from 'vitest';
import { cleanup, configure } from '@testing-library/react';

// Дефолтный лимит findBy*/waitFor — 1000 мс; на нагруженном CI-раннере рендер
// antd-модалки в него не укладывается и тесты флачат. Локальной скорости это
// не меняет — ожидание завершается сразу, как элемент появился.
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
