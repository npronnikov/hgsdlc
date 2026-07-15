import { defineConfig, devices } from '@playwright/test';

// e2e_v2 — концепция «постоянного регресса»: см. README.md.
// Сценарии НЕЗАВИСИМЫ (каждый строит свой «мир» через World, без runtime-цепочки) —
// поэтому структурно готовы к параллелизму/шардированию. ВАЛИДАЦИЯ: при --workers=2 все 10
// зелёные, но на in-process H2-стенде всплывает тайминговый flake (rbac-inbox не успевает
// отразить гейт под конкуренцией за БД). Поэтому для детерминированного регресс-гейта
// держим serial; workers:N оправдан на изолированном/PG-бэкенде — свойство заложено архитектурно.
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
