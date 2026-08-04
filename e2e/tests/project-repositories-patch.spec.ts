import { expect, test } from '@playwright/test';
import { World } from '../fixtures/api-world';

test('project-repositories-patch: PATCH проекта добавляет второй репозиторий, проект становится MULTIREPO', async ({ request }) => {
  const world = new World(request);
  const SECOND = 'secondary';

  await test.step('Дано: проект с одним репозиторием (MONOREPO)', async () => {
    await world.withProject();
    expect((await world.getProjectRules()).project_type).toBe('MONOREPO');
    expect(((await world.getProject()).repositories ?? []).length).toBe(1);
  });

  await test.step('Когда: PATCH добавляет второй репозиторий (существующий main + новый secondary)', async () => {
    const current = (await world.getProject()).repositories ?? [];
    const main = current.find((r) => r.alias === 'main') ?? current[0];
    await world.patchProjectRepositories([
      { alias: 'main', repo_url: main.repo_url, default_branch: main.default_branch ?? 'main' },
      { alias: SECOND, repo_url: world.makeRepo(), default_branch: 'main' },
    ]);
  });

  await test.step('Тогда: в проекте два репозитория и project_type = MULTIREPO', async () => {
    expect((await world.getProjectRules()).project_type).toBe('MULTIREPO');
    const repos = (await world.getProject()).repositories ?? [];
    expect(repos.map((r) => r.alias).sort()).toEqual(['main', SECOND]);
  });
});
