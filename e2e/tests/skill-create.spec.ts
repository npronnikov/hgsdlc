import { test, expect } from '@playwright/test';
import { World } from '../fixtures/api-world';

test('skill-create: каталог отражает статусы сохранённого скилла draft и published', async ({ request }) => {
  const world = new World(request);
  const stamp = Date.now().toString(36);
  const draftId = `e2e-skill-dft-${stamp}`;
  const pubId = `e2e-skill-pub-${stamp}`;

  await test.step('Дано: сохранены скилл черновиком и скилл с публикацией (team scope → прямой pubslih)', async () => {
    await world.withSkill(draftId, { publish: false });
    await world.withSkill(pubId, { publish: true });
  });

  await test.step('Тогда: каталог возвращает им статусы draft и published', async () => {
    const draft = (await world.querySkills({ search: draftId })).find((r) => r.skill_id === draftId);
    const published = (await world.querySkills({ search: pubId })).find((r) => r.skill_id === pubId);
    expect(draft?.status).toBe('draft');
    expect(published?.status).toBe('published');
  });
});
