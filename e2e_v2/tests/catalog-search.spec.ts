import { test, expect } from '@playwright/test';
import { World } from '../fixtures/api-world';
import { SubagentsCatalogPage } from '../pages/SubagentsCatalogPage';

test('catalog-search @fast: серверный поиск фильтрует карточки каталога', async ({ page, request }) => {
  const world = new World(request);
  const stamp = Date.now().toString(36);
  const alpha = `e2e-v2-srch-a-${stamp}`;
  const beta = `e2e-v2-srch-b-${stamp}`;
  const catalog = new SubagentsCatalogPage(page);

  await test.step('Дано: в каталоге есть два сабагента — alpha и beta', async () => {
    await world.withSubagent(alpha, { agent: 'claude' });
    await world.withSubagent(beta, { agent: 'claude' });
    await catalog.open('claude');
    await expect(catalog.card(alpha)).toBeVisible({ timeout: 15000 });
    await expect(catalog.card(beta)).toBeVisible({ timeout: 15000 });
  });

  await test.step('Когда: ищем по subagent_id сабагента alpha', async () => {
    await catalog.search(alpha);
  });

  await test.step('Тогда: alpha остаётся виден, beta исчезает, API возвращает только alpha', async () => {
    await expect(catalog.card(alpha)).toBeVisible({ timeout: 15000 });
    await expect(catalog.card(beta)).toHaveCount(0);
    const hits = await world.querySubagents({ codingAgent: 'claude', search: alpha });
    expect(hits.some((r) => r.subagent_id === alpha)).toBe(true);
    expect(hits.some((r) => r.subagent_id === beta)).toBe(false);
  });

  await test.step('И: после сброса поиска обе карточки снова видны', async () => {
    await catalog.search('');
    await expect(catalog.card(alpha)).toBeVisible({ timeout: 15000 });
    await expect(catalog.card(beta)).toBeVisible({ timeout: 15000 });
  });
});
