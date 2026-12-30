import { expect, test } from '@playwright/test';
import { World } from '../fixtures/api-world';
import { chooseAntSelectOption } from '../lib/antd';
import { RunConsolePage } from '../pages/RunConsolePage';

test('expanding launch parameters preserves the draft, model and simple view preference', async ({ request, page }) => {
  const world = new World(request);
  await world.withProject();
  await world.publishFlow('smoke');
  const name = 'Simple launch';
  const profile = await request.put(`/api/projects/${world.projectId}/launch-profiles`, {
    headers: world.authHeaders(),
    data: {
      name, flow_canonical_name: world.flowCanonicalName, flow_repository_alias: 'main',
      publish_mode: 'local', gate_mode: 'require_all_gates', external_gate_bindings: {},
    },
  });
  expect(profile.ok()).toBe(true);
  const url = `/#/run-launch?projectId=${world.projectId}`;
  await page.goto(url);
  const params = page.getByTestId('launch-parameters');
  const task = page.locator('#run-launch-feature-request');
  await expect(params).toHaveAttribute('aria-expanded', 'false');
  await task.fill('Check compact launch');
  await chooseAntSelectOption(page, page.locator('.run-launch-profile-search'), name);
  await expect(page.getByTestId('launch-run')).toBeEnabled();
  await expect(page.getByTestId('launch-run')).toHaveCSS('border-radius', '6px');
  await expect(page.locator('.run-launch-request-composer')).toHaveCSS('border-radius', '6px 6px 0px 0px');
  await expect(page.locator('.launch-picks')).toHaveCSS('border-radius', '0px 0px 6px 6px');
  const model = page.locator('.run-launch-model-section .ant-select-selection-item');
  await expect(model).toHaveText('e2e-default');
  await page.locator('.launch-attachments input[type="file"]').setInputFiles({
    name: 'notes.txt', mimeType: 'text/plain', buffer: Buffer.from('test'),
  });
  await expect(page.getByText('notes.txt', { exact: true })).toBeVisible();
  await params.click();
  await expect(params).toHaveCount(0);
  await expect(model).toContainText('e2e-default');
  const expandedModel = await model.innerText();
  await page.locator('#work_branch').fill('feature/simple-launch');
  await expect(task).toHaveValue('Check compact launch');
  await expect(model).toHaveText(expandedModel);
  await expect(page.getByText('notes.txt', { exact: true })).toBeVisible();
  const response = page.waitForResponse(res => new URL(res.url()).pathname === '/api/runs' && res.request().method() === 'POST');
  await page.getByTestId('launch-run').click();
  const created = await response;
  expect(created.request().postDataJSON()).toMatchObject({
    project_id: world.projectId, work_branch: 'feature/simple-launch', publish_mode: 'local',
    run_model: 'e2e-default', user_files: [{ name: 'notes.txt', content_base64: 'dGVzdA==' }],
    launch_source: 'run_console', feature_request: 'Check compact launch',
  });
  expect(created.ok()).toBe(true);
  await expect(page.getByTestId('simple-run')).toBeVisible();
  await new RunConsolePage(page).toggleMode();
  await expect(page).toHaveURL(/view=classic/);
  await expect(page.getByTestId('simple-run')).toBeHidden();
  await page.goto(url);
  await page.reload();
  await expect(page.locator('#flow_id')).toBeVisible();
  await expect(params).toHaveCount(0);
  await new RunConsolePage(page).toggleMode();
  await expect(params).toHaveAttribute('aria-expanded', 'false');
});

test('keyboard, theme and language keep the draft on a narrow screen', async ({ request, page }) => {
  const world = new World(request);
  await world.withProject();
  await page.addInitScript(() => {
    localStorage.setItem('hg-i18n-lang', 'en');
    localStorage.setItem('hg-theme-mode', 'light');
  });
  await page.goto(`/#/run-launch?projectId=${world.projectId}`);
  const menu = page.getByTestId('profile-menu');
  const target = page.getByTestId('toggle-run-view');
  const task = page.locator('#run-launch-feature-request');
  await task.fill('Keep this draft');
  await menu.press('Enter');
  await expect(target).toHaveText('Classic Mode');
  await page.keyboard.press('Escape');
  await expect(target).toBeHidden();
  await expect(menu).toBeFocused();
  await page.getByRole('button', { name: 'Expand sidebar' }).click();
  await menu.click();
  await page.getByText('Dark theme', { exact: true }).click();
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark');
  await page.getByRole('button', { name: 'Collapse sidebar' }).click();
  await page.setViewportSize({ width: 390, height: 844 });
  await expect(menu).toBeInViewport();
  await menu.click();
  await page.getByText('Language', { exact: true }).hover();
  await page.getByText('Русский', { exact: true }).click();
  await expect(page.getByTestId('launch-parameters')).toHaveText('Все параметры');
  await expect(page.getByTestId('launch-run')).toBeInViewport();
  const model = page.locator('.run-launch-model-section');
  await expect(model).toBeInViewport();
  const modelBox = await model.boundingBox();
  const sendBox = await page.getByTestId('launch-run').boundingBox();
  expect(Math.abs(modelBox!.y - sendBox!.y)).toBeLessThan(3);
  expect(modelBox!.x + modelBox!.width).toBeLessThanOrEqual(sendBox!.x);
  await expect(task).toHaveValue('Keep this draft');
  await menu.click();
  await expect(target).toHaveText('Классический режим');
  await target.click();
  await expect(page.locator('#flow_id')).toBeVisible();
  await expect(task).toHaveValue('Keep this draft');
  await menu.click();
  await expect(target).toHaveText('Простой режим');
  await target.click();
  await expect(task).toHaveValue('Keep this draft');
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark');
  const content = page.locator('.hg-content');
  expect(await content.evaluate(el => el.scrollWidth <= el.clientWidth)).toBe(true);
});
