import { chromium } from '@playwright/test';

export default async function globalSetup(config) {
  const baseURL = process.env.E2E_BASE_URL || 'http://localhost:4173';
  const storageStatePath = process.env.E2E_STORAGE_STATE || 'storageState.json';
  const username = process.env.E2E_USER || 'admin';
  const password = process.env.E2E_PASSWORD || 'admin';

  const browser = await chromium.launch();
  const page = await browser.newPage();
  await page.goto(`${baseURL}/login`);
  await page.locator('#username').fill(username);
  await page.locator('#password').fill(password);
  await page.locator('button[type="submit"]').click();
  // После успешного логина приложение редиректит на /overview.
  await page.waitForURL('**/overview', { timeout: 15000 });
  await page.context().storageState({ path: storageStatePath });
  await browser.close();
}
