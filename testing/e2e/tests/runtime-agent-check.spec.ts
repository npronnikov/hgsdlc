import { expect, test } from '@playwright/test';

test('checks the saved coding agent in Runtime', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('hg-i18n-lang', 'en'));
  await page.goto('/#/settings');
  await expect(page.getByText('Runtime Settings', { exact: true }).first()).toBeVisible();

  const accepted = page.waitForResponse(response =>
    response.url().endsWith('/api/settings/coding-agent/check')
    && response.request().method() === 'POST'
    && response.status() === 202);
  await page.getByRole('button', { name: 'Check agent' }).click();
  await accepted;
  await expect(page.getByTestId('coding-agent-check-status')).toContainText('1 model');
});
