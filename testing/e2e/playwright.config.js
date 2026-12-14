import { defineConfig, devices } from '@playwright/test';

// e2e — регрессионная проверка: см. README.md.
// Сценарии НЕЗАВИСИМЫ (каждый строит свой «мир» через World, без общей цепочки выполнения) —
// поэтому структурно готовы к параллелизму/шардированию. workers: 2 сохраняет
// разумное время прогона на H2-стенде; workers:N>2 не проверялся. Flaky-маркер
// после CI retry требует разбора исходного падения, даже если повтор прошёл.
export default defineConfig({
  testDir: './tests',
  fullyParallel: false,
  workers: 2,
  forbidOnly: !!process.env.CI,
  retries: process.env.CI ? 1 : 0,
  reporter: [['list'], ['html', { open: 'never' }]],
  globalSetup: './global-setup',
  use: {
    baseURL: process.env.E2E_BASE_URL || 'http://127.0.0.1:4173',
    storageState: process.env.E2E_STORAGE_STATE || './storageState.json',
    trace: 'off',
    screenshot: 'off',
    video: 'off',
  },
  projects: [
    { name: 'chromium', use: { ...devices['Desktop Chrome'] } },
  ],
});
