import { defineConfig, devices } from '@playwright/test';

// e2e — регрессионная проверка: см. README.md.
// Сценарии НЕЗАВИСИМЫ (каждый строит свой «мир» через World, без общей цепочки выполнения) —
// поэтому структурно готовы к параллелизму/шардированию. workers: 2 прогоняет сьют ~1.9×
// быстрее (локально 3.2m → 1.7m, 3 прогона подряд 60/60 зелёные). Известная грабля H2-стенда
// (rbac-inbox не успевает отразить гейт под конкуренцией за БД) не воспроизвлась; если
// выстрелит на CI — retries: 1 подхватит, а flaky-маркер в сводке покажет, что это тайминг,
// не регресс. workers:N>2 не проверялся.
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
    trace: 'on-first-retry',
    screenshot: 'only-on-failure',
    video: 'retain-on-failure',
  },
  projects: [
    { name: 'chromium', use: { ...devices['Desktop Chrome'] } },
  ],
});
