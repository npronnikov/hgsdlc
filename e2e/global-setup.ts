import { chromium } from '@playwright/test';
import { fileURLToPath } from 'node:url';
import { dirname, resolve } from 'node:path';

const __dirname = dirname(fileURLToPath(import.meta.url));
const BASE_URL = process.env.E2E_BASE_URL || 'http://localhost:4173';
const STORAGE_STATE_PATH = process.env.E2E_STORAGE_STATE
  ? resolve(process.env.E2E_STORAGE_STATE)
  : resolve(__dirname, 'storageState.json');
const USERNAME = process.env.E2E_USER || 'admin';
const PASSWORD = process.env.E2E_PASSWORD || 'admin';

export default async function globalSetup(): Promise<void> {
  const browser = await chromium.launch();
  const page = await browser.newPage();
  try {
    await page.goto(`${BASE_URL}/#/login`);
    await page.getByLabel('Username').fill(USERNAME);
    await page.getByLabel('Password').fill(PASSWORD);
    await page.getByRole('button', { name: 'Sign in' }).click();
    await page.waitForURL(/#\/overview$/, { timeout: 15000 });
    await page.context().storageState({ path: STORAGE_STATE_PATH });
  } catch (err) {
    throw new Error(
      `globalSetup: browser login failed (${err instanceof Error ? err.message : err}). ` +
        `Стенд подняты? frontend ${BASE_URL} (backend /api/auth/login должен работать).`,
    );
  } finally {
    await browser.close();
  }
}
