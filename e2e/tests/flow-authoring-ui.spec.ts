import { randomUUID } from 'node:crypto';
import { expect, test } from '@playwright/test';
import { World } from '../fixtures/api-world';
import { chooseAntSelectOption } from '../lib/antd';

test('configurator creates and publishes a Flow in graph UI, then starts its next draft version', async ({ page, request }) => {
  test.setTimeout(90_000);
  const world = new World(request);
  const tag = randomUUID().slice(0, 8);
  const teamName = `Flow authors ${tag}`;
  const flowId = `journey-ui-${tag}`;
  const username = `flow_config_${tag}`;
  const password = `e2e-${randomUUID()}`;

  await world.withNewTeam(teamName);
  await world.withUser({ username, password, globalRole: 'FLOW_CONFIGURATOR' });
  await page.context().setStorageState(await world.userStorageStatePath(username));
  await test.step('Create the flow graph and save its first draft', async () => {
    await page.goto('/#/flows/create');
    await chooseAntSelectOption(page, page.locator('.flow-meta-panel .ant-select').first(), 'claude');
    await page.getByRole('textbox', { name: 'Flow ID' }).fill(flowId);
    await page.locator('input[title="Short display name of the flow."]').fill('UI authored journey');
    await page.locator('input[title="Owner team code for this flow."]').fill(teamName);
    await page.getByText('Node library', { exact: true }).click();
    await page.getByRole('button', { name: /Add Shell Command/ }).click();
    await page.getByRole('button', { name: /Add Stop Flow/ }).click();
    await page.getByText('Flow settings', { exact: true }).click();
    await chooseAntSelectOption(page,
      page.locator('.flow-meta-panel .ant-select[title="Node where flow execution starts."]'), 'command-1');
    await chooseAntSelectOption(page,
      page.locator('.flow-meta-panel .ant-select[title="Terminal node used for implicit failure transitions after unrecoverable run errors."]'), 'approval-2');
    await page.getByText('Outline', { exact: true }).click();
    await page.getByRole('button', { name: 'Select node command-1', exact: true }).click();
    await chooseAntSelectOption(page,
      page.locator('.transition-block:has-text("on_success") .ant-select').first(), 'approval-2');
    await page.locator('.node-inspector-tabs').getByRole('tab', { name: 'Instruction' }).click();
    await page.locator('textarea[title="Commands executed by the command node."]')
      .fill(`mkdir -p qa\nprintf 'ui-flow-${tag}\\n' > qa/journey-note.txt`);
    await expect(page.locator('.flow-editor-center-title')).toContainText(flowId);
    const [saved, reloaded] = await Promise.all([
      page.waitForResponse(response => new URL(response.url()).pathname === `/api/flows/${flowId}/save`
        && response.request().method() === 'POST', { timeout: 20_000 }),
      page.waitForResponse(response => new URL(response.url()).pathname === `/api/flows/${flowId}`
        && response.request().method() === 'GET'),
      page.locator('.page-header-controls').getByRole('button', { name: 'Save' }).click(),
    ]);
    expect(saved.ok()).toBe(true);
    expect(reloaded.ok()).toBe(true);
    await expect(page).toHaveURL((url) => url.hash === `#/flows/${flowId}`);
    await expect.poll(async () => {
      const result = await request.get(`/api/flows/${flowId}`, { headers: world.authHeaders() });
      if (!result.ok()) return null;
      return ((await result.json()) as { data?: { status?: string } }).data?.status;
    }).toBe('draft');
  });

  await test.step('Publish the saved draft', async () => {
    await expect(page.getByTitle('Checked', { exact: true })).toBeVisible();
    await page.locator('.page-header-controls').getByRole('button', { name: /Actions/ }).click();
    const [published] = await Promise.all([
      page.waitForResponse(response => new URL(response.url()).pathname === `/api/flows/${flowId}/save`
        && response.request().method() === 'POST' && response.request().postDataJSON()?.publish === true),
      page.getByRole('menuitem', { name: /Publish$/ }).click(),
    ]);
    expect(published.ok(), await published.text()).toBe(true);
    await expect.poll(async () => {
      const result = await request.get(`/api/flows/${flowId}/versions`, { headers: world.authHeaders() });
      const versions = ((await result.json()) as { data: Array<{ status: string }> }).data;
      return versions.some((version) => version.status === 'published');
    }).toBe(true);
  });
  await test.step('Create and save the next draft version', async () => {
    await page.locator('.page-header-controls').getByRole('button', { name: /Create new version/ }).click();
    await expect(page.locator('.flow-editor-center-title')).toContainText('@draft');
    await page.locator('.page-header-controls').getByRole('button', { name: 'Save' }).click();
    await expect.poll(async () => {
      const result = await request.get(`/api/flows/${flowId}/versions`, { headers: world.authHeaders() });
      const versions = ((await result.json()) as { data: Array<{ status: string; version: string }> }).data;
      return versions.some((version) => version.status === 'draft' && version.version !== '0.1');
    }).toBe(true);
  });
});

test('flow editor keeps unsaved changes until the author confirms navigation', async ({ page }) => {
  const catalogHash = '#/flows?codingAgent=claude';
  await page.goto('/' + catalogHash);
  const create = page.getByRole('link', { name: 'New Flow' });
  await create.click();
  const id = page.getByRole('textbox', { name: 'Flow ID' });
  await id.fill('unsaved-flow');
  const unloadWarning = page.waitForEvent('dialog').then(async (dialog) => {
    await dialog.dismiss();
    return dialog.type();
  });
  await page.evaluate(() => window.location.reload());
  expect(await unloadWarning).toBe('beforeunload');
  const warning = page.getByRole('dialog', { name: 'Leave the flow editor?' });
  const catalog = page.locator('.hg-breadcrumbs').getByRole('link', { name: 'Flows', exact: true });
  await catalog.click();
  await expect(warning).toBeVisible();
  await expect(page).toHaveURL(/#\/flows\/create$/);
  await warning.getByRole('button', { name: 'Keep editing' }).click();
  await expect(id).toHaveValue('unsaved-flow');

  await page.goBack();
  await expect(warning).toBeVisible();
  await warning.getByRole('button', { name: 'Discard changes' }).click();
  await expect(page).toHaveURL((url) => url.hash === catalogHash);
  await expect(create).toBeVisible();
  await page.goForward();
  await expect(page).toHaveURL(/#\/flows\/create$/);
  await expect(id).toHaveValue('');
  await catalog.click();
  await expect(page).toHaveURL((url) => url.hash === catalogHash);
});
