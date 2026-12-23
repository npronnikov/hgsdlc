import { expect, test } from '@playwright/test';

test('checks the saved coding agent in the Execution settings dialog', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('hg-i18n-lang', 'en'));
  const runtimeSettings = page.waitForResponse(response =>
    response.url().endsWith('/api/settings/runtime') && response.status() === 200);
  await page.goto('/#/settings');
  await expect(page.getByRole('heading', { name: 'Execution', exact: true })).toBeVisible();
  const { data: { agent_launch_command: launchCommand } } = await (await runtimeSettings).json();
  expect(launchCommand).toBeTruthy();

  const accepted = page.waitForResponse(response =>
    response.url().endsWith('/api/settings/coding-agent/check')
    && response.request().method() === 'POST'
    && response.status() === 202);
  await page.getByRole('button', { name: 'Check agent availability' }).click();
  await accepted;
  const dialog = page.getByRole('dialog', { name: 'Agent availability check' });
  await expect(dialog.getByTestId('coding-agent-check-command')).toHaveText(launchCommand.trim());
  await expect(dialog.getByTestId('coding-agent-check-status')).toContainText('Agent started successfully. Found 1 model.');
  await expect(dialog).toContainText('Worker · @Solo');
  const viewport = await page.evaluate(() => ({ width: innerWidth, height: innerHeight }));
  await expect.poll(async () => {
    const box = await dialog.boundingBox();
    if (!box) return null;
    return {
      width: Math.round(box.width),
      height: Math.round(box.height),
      centerX: Math.round(box.x + box.width / 2),
      centerY: Math.round(box.y + box.height / 2),
    };
  }).toEqual({ width: 460, height: 340, centerX: Math.round(viewport.width / 2), centerY: Math.round(viewport.height / 2) });
  await dialog.getByRole('button', { name: 'Close' }).click();
  await expect(dialog).toBeHidden();
});
