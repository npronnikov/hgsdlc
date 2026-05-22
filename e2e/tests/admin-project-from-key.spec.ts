import { test, expect } from '@playwright/test';
import { World } from '../fixtures/api-world';
import { ProjectsPage } from '../pages/ProjectsPage';

test('admin/project-from-key: проект из URL репозитория создаётся и пригоден для запуска', async ({ page, request }) => {
  const world = new World(request);
  const name = `proj-ui-${Date.now().toString(36)}`;
  const repoUrl = world.makeRepo();
  const projects = new ProjectsPage(page);

  await test.step('Дано: в каталоге есть smoke-flow для проверки пригодности', async () => {
    await world.importFlow('smoke');
    // development требует scm_provider_id; форма авто-выбирает единственного провайдера.
    await world.ensureScmProvider();
  });

  await test.step('Когда: оператор создаёт проект из URL репозитория', async () => {
    await projects.open();
    await projects.clickNew();
    const dialog = projects.dialog();
    await dialog.getByLabel('Name').fill(name);
    await dialog.getByLabel('Repository URL').fill(repoUrl);
    await projects.chooseTeam('Default Team');
    await dialog.getByLabel('Default branch').fill('main');
    await dialog.getByRole('button', { name: 'Create' }).click();
  });

  await test.step('Тогда: проект появляется в каталоге и в API', async () => {
    await expect.poll(async () => (await world.listProjects()).some((p) => p.name === name), { timeout: 15000 }).toBe(true);
    await expect(projects.cardByName(name)).toBeVisible({ timeout: 15000 });
  });

  await test.step('И: запуск smoke-flow на проекте доходит до первого гейта', async () => {
    const created = (await world.listProjects()).find((p) => p.name === name);
    world.projectId = created!.id;
    await world.launchRun();
    await world.waitForFirstGate();
  });
});
