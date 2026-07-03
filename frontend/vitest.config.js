import { defineConfig } from 'vitest/config';
import react from '@vitejs/plugin-react';

// Компонентные тесты (jsdom + React Testing Library).
// Логические юнит-тесты остаются на node:test (*.test.mjs) — vitest их не трогает.
export default defineConfig({
  plugins: [react()],
  test: {
    environment: 'jsdom',
    globals: true,
    // Дефолтный per-test бюджет vitest — 5000 мс. На холодном CI-раннере первый
    // компонентный тест (cold transform + antd) не укладывается в него целиком,
    // и срабатывает "Test timed out in 5000ms" раньше, чем asyncUtilTimeout из
    // testing-library. Держим testTimeout заведомо выше asyncUtilTimeout (5000),
    // чтобы падение показывало осмысленную ошибку ожидания, а не общий таймаут.
    testTimeout: 20000,
    setupFiles: ['./src/test-setup.js'],
    include: ['src/**/*.test.jsx'],
    exclude: ['**/node_modules/**', '**/dist/**', '**/*.test.mjs'],
    css: false,
    // CI-раннеры сильно перегружены (collect ~60s). asyncUtilTimeout поднят до 20s
    // (см. test-setup.js) — per-test лимит должен быть заведомо больше одного такого ожидания.
    testTimeout: 30000,
    hookTimeout: 30000,
  },
});
