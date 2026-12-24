import { chromium } from '@playwright/test';
import { fileURLToPath } from 'node:url';
import { dirname, resolve } from 'node:path';

const __dirname = dirname(fileURLToPath(import.meta.url));
const BASE_URL = process.env.E2E_BASE_URL || 'http://127.0.0.1:4173';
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
    const token = await page.evaluate(() => localStorage.getItem('authToken'));
    if (!token) throw new Error('authToken is missing after login');
    const settingsResponse = await page.request.get(`${BASE_URL}/api/settings/runtime`, {
      headers: { Authorization: `Bearer ${token}` },
    });
    if (!settingsResponse.ok()) {
      throw new Error(`runtime settings HTTP ${settingsResponse.status()}`);
    }
    const settingsJson = (await settingsResponse.json()) as {
      data?: { workspace_root?: string; coding_agent?: string };
      workspace_root?: string;
      coding_agent?: string;
    };
    const settings = settingsJson.data ?? settingsJson;
    const expectedRoot = process.env.E2E_EXPECTED_WORKSPACE_ROOT;
    if (settings.workspace_root === '/tmp/workspace'
      || (expectedRoot && settings.workspace_root !== expectedRoot)) {
      throw new Error(`unsafe e2e workspace_root: ${settings.workspace_root ?? '<missing>'}`);
    }
    const expectedAgent = process.env.HGSDLC_E2E_CODING_AGENT || 'claude';
    if (settings.coding_agent !== expectedAgent) {
      throw new Error(`expected e2e stub coding_agent=${expectedAgent}, got ${settings.coding_agent ?? '<missing>'}`);
    }
    const runEvents = process.env.HGSDLC_E2E_RUN_EVENTS;
    if (runEvents !== undefined) {
      if (runEvents !== 'true' && runEvents !== 'false') {
        throw new Error('HGSDLC_E2E_RUN_EVENTS must be true or false');
      }
      const response = await page.request.put(`${BASE_URL}/api/settings/runtime`, {
        headers: { Authorization: `Bearer ${token}` },
        data: { run_events_enabled: runEvents === 'true' },
      });
      if (!response.ok()) throw new Error(`run events settings HTTP ${response.status()}`);
      const result = await response.json();
      if ((result.data ?? result).run_events_enabled !== (runEvents === 'true')) {
        throw new Error('runtime settings did not apply HGSDLC_E2E_RUN_EVENTS');
      }
    }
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
