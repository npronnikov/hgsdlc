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
    // CI-раннеры сильно перегружены (collect ~60s); дефолтные 5s легко превышаются.
    testTimeout: 20000,
    hookTimeout: 20000,
  },
});
