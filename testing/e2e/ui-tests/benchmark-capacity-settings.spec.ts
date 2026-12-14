import { expect, test } from '@playwright/test';
import { PERMISSION_KEYS } from '../../../frontend/src/shared/auth/types';

test('loads and saves the shared benchmark session limit including zero', async ({ page }) => {
  let settings = { workspace_root: '/tmp/workspace', coding_agent: 'qwen', ai_timeout_seconds: 900,
    acp_max_live_processes: 4, assistant_max_sessions: 2, benchmark_max_sessions: 1 };
  const updates: unknown[] = [];
  await page.addInitScript(() => {
    localStorage.setItem('authToken', 'settings-ui-test');
    localStorage.setItem('hg-i18n-lang', 'ru');
  });
  await page.route(/^http:\/\/127\.0\.0\.1:15173\/api\//, async route => {
    const endpoint = new URL(route.request().url()).pathname.replace('/api', '');
    let data: unknown = [];
    if (endpoint === '/auth/me') data = { username: 'operator', roles: ['ADMIN'],
      permissions: Object.fromEntries(PERMISSION_KEYS.map(key => [key, true])) };
    else if (endpoint === '/settings/runtime') {
      if (route.request().method() === 'PUT') {
        const update = route.request().postDataJSON();
        updates.push(update);
        settings = { ...settings, ...update };
      }
      data = settings;
    } else if (endpoint === '/runtime/acp/processes') data = { live_processes: 0, max_live_processes: 4 };
    else if (endpoint === '/settings/coding-agent/models') data = { models: [] };
    await route.fulfill({ json: { status: 'ok', data } });
  });
  await page.goto('/#/settings');
  const limit = page.locator('#benchmark_max_sessions');
  await expect(limit).toHaveValue('1');
  await expect(page.getByText('Лимит сессий бенчмарков', { exact: true })).toBeVisible();
  await page.getByText('Лимит сессий бенчмарков', { exact: true }).locator('..').locator('..').scrollIntoViewIfNeeded();
  await page.screenshot({ path: test.info().outputPath('benchmark-capacity-settings.png'), animations: 'disabled' });
  await limit.fill('0');
  await page.getByRole('button', { name: 'Сохранить', exact: true }).click();
  await expect.poll(() => updates.length).toBe(1);
  expect(updates[0]).toMatchObject({ acp_max_live_processes: 4, assistant_max_sessions: 2, benchmark_max_sessions: 0 });
  await page.reload();
  await expect(page.locator('#benchmark_max_sessions')).toHaveValue('0');
});
