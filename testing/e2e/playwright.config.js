import { defineConfig, devices } from '@playwright/test';

// Диагностика MCP временно переключает общего агента с Claude на Codex.
// Зависимые от этой настройки сценарии выполняются по очереди.
const runtimeAgentTests = [
  '**/mcp-diagnostics.spec.ts',
  '**/product-owner-profile-journey.spec.ts',
  '**/runtime-agent-check.spec.ts',
];

// workers: 2 — для 2-ядерного
// e2e-раннера; 4-ядерный профиль поднимает их через E2E_WORKERS в runner.envs
// (113 сценариев: 4 воркера на 4c — 4.4 мин против 10.7 мин на 2c). Flaky-маркер
// после CI retry требует разбора исходного падения, даже если повтор прошёл.
export default defineConfig({
  testDir: './tests',
  fullyParallel: false,
  workers: Number(process.env.E2E_WORKERS) || 2,
  forbidOnly: !!process.env.CI,
  retries: process.env.CI ? 1 : 0,
  reporter: [['list'], ['html', { open: 'never' }]],
  globalSetup: './global-setup',
  use: {
    ...devices['Desktop Chrome'],
    baseURL: process.env.E2E_BASE_URL || 'http://127.0.0.1:4173',
    storageState: process.env.E2E_STORAGE_STATE || './storageState.json',
    trace: 'off',
    screenshot: 'off',
    video: 'off',
  },
  projects: [
    { name: 'chromium', testIgnore: runtimeAgentTests },
    { name: 'chromium-runtime-agent', testMatch: runtimeAgentTests, workers: 1 },
  ],
});
