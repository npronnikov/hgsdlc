import { randomUUID } from 'node:crypto';
import { expect, test } from '@playwright/test';
import { World } from '../fixtures/api-world';
import { chooseAntSelectOption } from '../lib/antd';

test('configurator creates and publishes a Flow in graph UI, then starts its next draft version', async ({ browser, request }) => {
  test.setTimeout(90_000);
  const world = new World(request);
  const tag = randomUUID().slice(0, 8);
  const teamName = `Flow authors ${tag}`;
  const flowId = `journey-ui-${tag}`;
  const username = `flow_config_${tag}`;
  const password = `e2e-${randomUUID()}`;

  await world.withNewTeam(teamName);
  await world.withUser({ username, password, globalRole: 'FLOW_CONFIGURATOR' });
  const context = await browser.newContext({ storageState: await world.userStorageStatePath(username) });
  try {
    const page = await context.newPage();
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
    await page.locator('.react-flow__node[data-id="command-1"]').click();
    await chooseAntSelectOption(page,
      page.locator('.transition-block:has-text("on_success") .ant-select').first(), 'approval-2');
    await page.locator('.node-inspector-tabs').getByRole('tab', { name: 'Instruction' }).click();
    await page.locator('textarea[title="Commands executed by the command node."]')
      .fill(`mkdir -p qa\nprintf 'ui-flow-${tag}\\n' > qa/journey-note.txt`);
    await expect(page.locator('.flow-editor-center-title')).toContainText(flowId);
    const saved = page.waitForResponse((response) => new URL(response.url()).pathname === `/api/flows/${flowId}/save`
      && response.request().method() === 'POST', { timeout: 20_000 });
    await page.locator('.page-header-controls').getByRole('button', { name: 'Save' }).click();
    expect((await saved).ok()).toBe(true);
    await expect.poll(async () => {
      const result = await request.get(`/api/flows/${flowId}`, { headers: world.authHeaders() });
      if (!result.ok()) return null;
      return ((await result.json()) as { data?: { status?: string } }).data?.status;
    }).toBe('draft');

    await page.locator('.page-header-controls').getByRole('button', { name: /Actions/ }).click();
    await page.getByRole('menuitem', { name: /Publish/ }).click();
    await expect.poll(async () => {
      const result = await request.get(`/api/flows/${flowId}/versions`, { headers: world.authHeaders() });
      const versions = ((await result.json()) as { data: Array<{ status: string }> }).data;
      return versions.some((version) => version.status === 'published');
    }).toBe(true);
    await page.locator('.page-header-controls').getByRole('button', { name: /Create new version/ }).click();
    await expect(page.locator('.flow-editor-center-title')).toContainText('@draft');
    await page.locator('.page-header-controls').getByRole('button', { name: 'Save' }).click();
    await expect.poll(async () => {
      const result = await request.get(`/api/flows/${flowId}/versions`, { headers: world.authHeaders() });
      const versions = ((await result.json()) as { data: Array<{ status: string; version: string }> }).data;
      return versions.some((version) => version.status === 'draft' && version.version !== '0.1');
    }).toBe(true);
  } finally {
    await context.close();
  }
});
