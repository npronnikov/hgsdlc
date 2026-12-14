import { defineConfig } from '@playwright/test';

// Local browser acceptance with deterministic API fixtures; no external data.
export default defineConfig({
  testDir: './ui-tests',
  testMatch: 'gate-role-review.spec.ts',
  workers: 1,
  retries: 0,
  outputDir: '/tmp/hgsdlc-role-review-playwright',
  use: {
    baseURL: 'http://127.0.0.1:15317',
    viewport: { width: 1600, height: 1100 },
    screenshot: 'only-on-failure',
    trace: 'retain-on-failure',
  },
  webServer: {
    command: 'npm --prefix ../../frontend run dev -- --host 127.0.0.1 --port 15317 --strictPort',
    url: 'http://127.0.0.1:15317',
    reuseExistingServer: false,
  },
});
