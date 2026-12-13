import { defineConfig } from '@playwright/test';

// Browser regressions with real UI/Monaco and deterministic API responses.
// No backend, authentication setup, or production data is used.
export default defineConfig({
  testDir: './ui-tests',
  workers: 1,
  retries: 0,
  use: {
    baseURL: 'http://127.0.0.1:15173',
    viewport: { width: 1440, height: 1000 },
    screenshot: 'only-on-failure',
    trace: 'retain-on-failure',
  },
  webServer: {
    command: 'npm --prefix ../../frontend run dev -- --port 15173 --strictPort',
    url: 'http://127.0.0.1:15173',
    reuseExistingServer: !process.env.CI,
  },
});
