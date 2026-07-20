import { defineConfig, devices } from '@playwright/test';

// e2e_v2 — регрессионная проверка: см. README.md.
// Сценарии НЕЗАВИСИМЫ (каждый строит свой «мир» через World, без общей цепочки выполнения) —
// поэтому структурно готовы к параллелизму/шардированию. ПРОВЕРКА: при параллельном запуске
// тесты зелёные, но на in-process H2-стенде возникает временный сбой из-за таймингов
// (rbac-inbox не успевает отразить гейт под конкуренцией за БД). Поэтому для детерминированного
// регрессионного гейта держим последовательный режим; workers:N оправдан на изолированном/PG-бэкенде —
// возможность заложена архитектурно.
export default defineConfig({
  testDir: './tests',
  fullyParallel: false,
  workers: 1,
  forbidOnly: !!process.env.CI,
  retries: process.env.CI ? 1 : 0,
  reporter: [['list'], ['html', { open: 'never' }]],
  globalSetup: './global-setup',
  use: {
    baseURL: process.env.E2E_BASE_URL || 'http://localhost:4173',
    storageState: process.env.E2E_STORAGE_STATE || './storageState.json',
    trace: 'on-first-retry',
    screenshot: 'only-on-failure',
    video: 'retain-on-failure',
  },
  projects: [
    { name: 'chromium', use: { ...devices['Desktop Chrome'] } },
  ],
});
