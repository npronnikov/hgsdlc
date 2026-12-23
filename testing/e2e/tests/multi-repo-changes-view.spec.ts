import { expect, test } from '@playwright/test';
import { World } from '../fixtures/api-world';
import { TESTIDS } from '../../../frontend/src/shared/testids/testids';

const FILE_RELPATH = 'src/demo/Sample.java';

test('multi-repo-changes-view: в ране мульти-репо изменённый файл открывается из списка Changes и его контент грузится по workspace-пути', async ({ request, page }) => {
  const world = new World(request);
  // Keep-alive центральных табов (fix(runtime): keep gate rework state): после перехода
  // на Code панель гейта остаётся смонтированной (display:none), и её workbench тоже
  // рендерит segmented «Changes (N)» и плейсхолдер дифа — скоупим локаторы в редактор кода.
  const codeEditor = page.getByTestId(TESTIDS.run.codeEditor);

  await test.step('Дано: проект с двумя репозиториями (main + secondary) и smoke-flow на первом гейте', async () => {
    await world.importFlow('smoke');
    await world.withProject({
      repositories: [
        { alias: 'main', repo_url: world.makeRepo(), default_branch: 'main' },
        { alias: 'secondary', repo_url: world.makeRepo(), default_branch: 'main' },
      ],
    });
    await world.launchRun({ repositoryAliases: ['main', 'secondary'], flowRepositoryAlias: 'main' });
    await world.waitForFirstGate();
  });

  const workspacePath = await test.step('И: изменения содержат Sample.java с алиас-префиксным workspace-путём main/…', async () => {
    const ch = await world.runChanges();
    const row = (ch.changes ?? []).find((c) => (c.path ?? '').endsWith(FILE_RELPATH));
    expect(row, 'Sample.java должен присутствовать в изменениях рана').toBeTruthy();
    const wp = String(row?.workspace_path ?? '');
    expect(wp, 'workspace_path должен быть алиас-префиксным (main/…)').toMatch(/^main\//);
    expect(wp.endsWith(FILE_RELPATH)).toBe(true);
    return wp;
  });

  await test.step('Когда: в рановой консоли открываем вкладку Code, переключаемся на Changes и выбираем Sample.java', async () => {
    await page.goto(`/#/run-console?runId=${world.runId}&view=classic`);
    await page.getByTestId('run-status').waitFor({ state: 'visible', timeout: 30000 });
    // Уведомление о гейте перекрывает Code и Changes; наведение курсора приостанавливает его таймер.
    await page.mouse.move(0, 0);
    await expect(page.locator('.ant-notification-notice')).toHaveCount(0, { timeout: 10000 });
    await page.getByText('Code', { exact: true }).click();
    await codeEditor.getByText(/^Changes \(\d+\)/).click();
    await codeEditor.getByRole('button', { name: /Sample\.java/ }).waitFor({ state: 'visible', timeout: 15000 });
  });

  await test.step('Тогда: клик по файлу шлёт запрос по workspace-пути (alias/repoRelative) и получает 200 (контент грузится, плейсхолдер уходит)', async () => {
    const fileResp = await Promise.all([
      page.waitForResponse(
        (resp) => new RegExp(`/runs/${world.runId}/(diff|file)\\?path=`).test(resp.url()),
        { timeout: 15000 },
      ),
      codeEditor.getByRole('button', { name: /Sample\.java/ }).click(),
    ]).then(([resp]) => resp);
    expect(fileResp.status(), 'контент файла должен грузиться (200)').toBe(200);
    const reqPath = new URL(fileResp.url()).searchParams.get('path');
    expect(reqPath, 'запрос должен уходить по workspace-пути (alias/repoRelative), не repo-relative').toBe(workspacePath);
    await expect(codeEditor.getByText('Select a file to view its changes')).toBeHidden();
  });
});
