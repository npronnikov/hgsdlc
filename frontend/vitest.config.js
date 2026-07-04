import { defineConfig } from 'vitest/config';
import react from '@vitejs/plugin-react';

// Компонентные тесты (jsdom + React Testing Library).
// Логические юнит-тесты остаются на node:test (*.test.mjs) — vitest их не трогает.
export default defineConfig({
  plugins: [react()],
  test: {
    environment: 'jsdom',
    globals: true,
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
