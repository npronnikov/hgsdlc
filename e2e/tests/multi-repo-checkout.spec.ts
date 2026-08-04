import { expect, test } from '@playwright/test';
import { World } from '../fixtures/api-world';

test('multi-repo-checkout: ран мульти-репо проекта клонирует все репозитории с разными алиасами и base-head-sha', async ({ request }) => {
  const world = new World(request);

  await test.step('Дано: проект с двумя репозиториями (main + secondary) и импортированный smoke-flow', async () => {
    await world.importFlow('smoke');
    await world.withProject({
      repositories: [
        { alias: 'main', repo_url: world.makeRepo(), default_branch: 'main' },
        { alias: 'secondary', repo_url: world.makeRepo(), default_branch: 'main' },
      ],
    });
  });

  await test.step('Когда: запускаем smoke-flow с явным выбором обоих репозиториев', async () => {
    await world.launchRun({ repositoryAliases: ['main', 'secondary'], flowRepositoryAlias: 'main' });
    await world.waitForFirstGate();
  });

  await test.step('Тогда: ран содержит оба репозитория с разными алиасами и base_head_sha', async () => {
    await expect
      .poll(async () => (await world.runRepositories()).filter((r) => r.base_head_sha).length, { timeout: 30000 })
      .toBe(2);
    const repos = await world.runRepositories();
    expect(repos.map((r) => r.alias).sort()).toEqual(['main', 'secondary']);
    expect(new Set(repos.map((r) => r.repo_url)).size).toBe(2);
  });
});
