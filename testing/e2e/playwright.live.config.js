import { defineConfig } from '@playwright/test';
import e2eConfig from './playwright.config.js';

// Explicit opt-in for public network sources. The regular CI suite stays self-contained.
export default defineConfig({
  ...e2eConfig,
  testDir: './live-tests',
  workers: 1,
});
