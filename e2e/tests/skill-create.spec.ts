import { randomUUID } from 'node:crypto';
import { expect, test } from '@playwright/test';
import { World } from '../fixtures/api-world';
import { chooseAntSelectOption } from '../lib/antd';

test('skill-create: configurator authors and publishes a team Skill through the real UI', async ({ browser, request }) => {
  test.setTimeout(90_000);
  const world = new World(request);
  const tag = randomUUID().slice(0, 8);
  const teamName = `Skill authors ${tag}`;
  const skillId = `journey-skill-${tag}`;
  const username = `skill_config_${tag}`;
  const password = `e2e-${randomUUID()}`;
  const markdown = `---\nname: ${skillId}\ndescription: Review generated files\n---\nCheck qa/journey-note.txt and report the result.\n`;

  await world.withNewTeam(teamName);
  await world.withUser({ username, password, globalRole: 'FLOW_CONFIGURATOR' });
  const context = await browser.newContext({ storageState: await world.userStorageStatePath(username) });
  try {
    const page = await context.newPage();
    await test.step('Configurator fills metadata and SKILL.md, then saves a draft', async () => {
      await page.goto('/#/skills/create');
      await chooseAntSelectOption(page, page.locator('.skill-fields-panel .ant-select').first(), 'claude');
      await page.locator('input[title="Short display name of the skill in the catalog."]').fill(`Review skill ${tag}`);
      await page.locator('input[title="Stable skill identifier used in canonical_name and references."]').fill(skillId);
      await page.locator('textarea[title="Short skill purpose description for search and cards."]')
        .fill('Review a generated file.');
      await page.locator('input[title="Owner team code for this skill."]').fill(teamName);
      await chooseAntSelectOption(page, page.locator('.skill-fields-panel .ant-select').last(), 'Review');
      await page.locator('.editor-panel .monaco-editor').click();
      await page.keyboard.press('ControlOrMeta+A');
      await page.keyboard.insertText(markdown);
      await expect(page.locator('.editor-panel .markdown-preview'))
        .toContainText('Check qa/journey-note.txt and report the result.');
      const saved = page.waitForResponse((response) => new URL(response.url()).pathname === `/api/skills/${skillId}/save`
        && response.request().method() === 'POST', { timeout: 15_000 });
      await page.locator('.page-header-controls').getByRole('button', { name: 'Save' }).click();
      expect((await saved).ok()).toBe(true);
      await expect.poll(async () => (await world.querySkills({ search: skillId }))[0]?.status).toBe('draft');
    });

    await test.step('Configurator publishes the team Skill and the stored file matches the editor', async () => {
      await page.goto(`/#/skills/${skillId}`);
      await page.locator('.page-header-controls').getByRole('button', { name: /Actions/ }).click();
      await page.getByRole('menuitem', { name: /Publish$/ }).click();
      await expect.poll(async () => (await world.querySkills({ search: skillId }))[0]?.status).toBe('published');
      const versions = await request.get(`/api/skills/${skillId}/versions`, { headers: world.authHeaders() });
      expect(versions.ok(), await versions.text()).toBe(true);
      const versionRows = ((await versions.json()) as { data: Array<{ version: string; status: string }> }).data;
      const publishedVersion = versionRows.find((row) => row.status === 'published')?.version;
      expect(publishedVersion).toBeTruthy();
      const file = await request.post(`/api/skills/${skillId}/versions/${publishedVersion}/files/content`, {
        headers: world.authHeaders(), data: { path: 'SKILL.md' },
      });
      expect(file.ok(), await file.text()).toBe(true);
      expect(await file.text()).toContain('Check qa/journey-note.txt and report the result.');
    });
  } finally {
    await context.close();
  }
});
