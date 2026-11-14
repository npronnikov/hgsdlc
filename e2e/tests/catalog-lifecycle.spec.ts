import { randomUUID } from 'node:crypto';
import { expect, test } from '@playwright/test';
import { World } from '../fixtures/api-world';
import { chooseAntSelectOption } from '../lib/antd';
import { SubagentsCatalogPage } from '../pages/SubagentsCatalogPage';

test('catalog-lifecycle: configurator creates a Subagent draft in UI, publishes it and DEV reads it', async ({ browser, request }) => {
  test.setTimeout(90_000);
  const world = new World(request);
  const tag = randomUUID().slice(0, 8);
  const teamName = `Subagent authors ${tag}`;
  const subagentId = `journey-reviewer-${tag}`;
  const configurator = `subagent_config_${tag}`;
  const developer = `subagent_dev_${tag}`;
  const password = `e2e-${randomUUID()}`;
  const definition = `---\nname: ${subagentId}\ndescription: Review an E2E change\n---\nReview qa/journey-note.txt and report a verdict.\n`;

  await world.withNewTeam(teamName);
  await world.withUser({ username: configurator, password, globalRole: 'FLOW_CONFIGURATOR' });
  await world.withUser({ username: developer, password, teamRole: 'DEV', teamId: world.teamId });

  const context = await browser.newContext({ storageState: await world.userStorageStatePath(configurator) });
  try {
    const page = await context.newPage();
    await test.step('Configurator saves a team Subagent draft through the real editor', async () => {
      await page.goto('/#/subagents/create');
      await chooseAntSelectOption(page, page.locator('.skill-fields-panel .ant-select').first(), 'claude');
      await page.locator('input[title="Short display name of the subagent in the catalog."]').fill(`Review ${tag}`);
      await page.locator('input[title="Stable subagent identifier used in canonical_name and references."]').fill(subagentId);
      await page.locator('textarea[title="Short subagent purpose description for search and cards."]')
        .fill('Review a generated file and report a verdict.');
      await page.locator('input[title="Owner team code for this subagent."]').fill(teamName);
      await page.locator('.editor-panel textarea').fill(definition);
      const saved = page.waitForResponse((response) => new URL(response.url()).pathname === `/api/subagents/${subagentId}/save`
        && response.request().method() === 'POST');
      await page.locator('.page-header-controls').getByRole('button', { name: 'Save' }).click();
      expect((await saved).ok()).toBe(true);
      await expect.poll(async () => (await world.querySubagents({ search: subagentId }))[0]?.status).toBe('draft');
    });

    await test.step('Configurator publishes the draft and the catalog shows Published', async () => {
      await page.goto(`/#/subagents/${subagentId}`);
      await page.locator('.page-header-controls').getByRole('button', { name: /Actions/ }).click();
      await page.getByRole('menuitem', { name: /Publish$/ }).click();
      await expect.poll(async () => (await world.querySubagents({ search: subagentId }))[0]?.status).toBe('published');
      const catalog = new SubagentsCatalogPage(page);
      await catalog.open('claude');
      await catalog.search(subagentId);
      await expect(catalog.statusOf(subagentId)).toHaveText('Published');
    });
  } finally {
    await context.close();
  }

  await test.step('DEV can read the published Subagent but cannot create a catalog item', async () => {
    const devContext = await browser.newContext({ storageState: await world.userStorageStatePath(developer) });
    try {
      const page = await devContext.newPage();
      const catalog = new SubagentsCatalogPage(page);
      await catalog.open('claude');
      await catalog.search(subagentId);
      await expect(catalog.card(subagentId)).toBeVisible();
      await expect(page.getByRole('button', { name: 'New Subagent' })).toHaveCount(0);
    } finally {
      await devContext.close();
    }
  });
});
