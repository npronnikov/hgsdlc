import { test, expect } from '@playwright/test';
import { World } from '../fixtures/api-world';
import { SubagentsCatalogPage } from '../pages/SubagentsCatalogPage';

test('catalog-lifecycle @fast: каталог отражает статусы публикации published и draft', async ({ page, request }) => {
  const world = new World(request);
  const stamp = Date.now().toString(36);
  const pubId = `e2e-pub-${stamp}`;
  const draftId = `e2e-dft-${stamp}`;
  const catalog = new SubagentsCatalogPage(page);

  await test.step('Дано: созданы сабагент с publish=true и сабагент с publish=false', async () => {
    await world.withSubagent(pubId, { publish: true, agent: 'claude' });
    await world.withSubagent(draftId, { publish: false, agent: 'claude' });
  });

  await test.step('Тогда: pipeline перевёл их в статусы published и draft', async () => {
    const published = (await world.querySubagents({ codingAgent: 'claude', search: pubId })).find((r) => r.subagent_id === pubId);
    const draft = (await world.querySubagents({ codingAgent: 'claude', search: draftId })).find((r) => r.subagent_id === draftId);
    expect(published?.status).toBe('published');
    expect(draft?.status).toBe('draft');
  });

  await test.step('И: каталог показывает те же статусы в UI', async () => {
    await catalog.open('claude');
    await catalog.search(pubId);
    await expect(catalog.card(pubId)).toBeVisible({ timeout: 15000 });
    await expect(catalog.statusOf(pubId)).toHaveText('Published');
    await catalog.search(draftId);
    await expect(catalog.card(draftId)).toBeVisible({ timeout: 15000 });
    await expect(catalog.statusOf(draftId)).toHaveText('Draft');
  });
});
