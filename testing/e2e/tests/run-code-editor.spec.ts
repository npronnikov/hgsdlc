import { expect, test } from '@playwright/test';
import { World } from '../fixtures/api-world';
import { RunConsolePage } from '../pages/RunConsolePage';
import { TESTIDS } from '../../../frontend/src/shared/testids/testids';

test('run-code-editor: на ране читаются изменения, файл читается и перезаписывается с новым content-hash', async ({ request }) => {
  const world = new World(request);
  const FILE = 'src/demo/Sample.java';

  await test.step('Дано: ран smoke-flow на гейте (workspace подготовлен и содержит изменения)', async () => {
    await world.launchSmokeRun();
  });

  await test.step('Тогда: список изменений непуст, workspace готов, созданный файл присутствует', async () => {
    await expect
      .poll(
        async () => {
          const ch = await world.runChanges();
          return ch.workspace_ready === true && (ch.changes?.some((c) => (c.path ?? '').endsWith('Sample.java')) ?? false);
        },
        { timeout: 20000 },
      )
      .toBe(true);
  });

  let originalHash = '';
  await test.step('И: файл читается, есть content-hash', async () => {
    const file = await world.runFile(FILE);
    expect(file.content).toBeTruthy();
    originalHash = file.hash ?? '';
    expect(originalHash).toBeTruthy();
  });

  let newHash = '';
  await test.step('Когда: файл перезаписывается (новой строкой + base_hash из предыдущего чтения)', async () => {
    const newContent = `// e2e edit ${Date.now().toString(36)}\npackage demo;\npublic class Sample {}\n`;
    newHash = await world.saveRunFile(FILE, newContent, originalHash);
    expect(newHash).toBeTruthy();
    expect(newHash).not.toBe(originalHash);
  });

  await test.step('Тогда: повторное чтение возвращает обновлённый контент и новый content-hash', async () => {
    const file = await world.runFile(FILE);
    expect(file.hash).toBe(newHash);
    expect(file.content).toContain('e2e edit');
  });
});

test('loads the DBML preview chunk only when opening a DBML file', async ({ request, page }) => {
  const world = new World(request);
  await world.launchSmokeRun();
  const dbmlRequests: string[] = [];
  page.on('request', (req) => {
    if (/\/assets\/DbmlPreview-[^/]+\.js$/.test(new URL(req.url()).pathname)) dbmlRequests.push(req.url());
  });
  await page.addInitScript(() => localStorage.setItem('hg-i18n-lang', 'en'));
  await new RunConsolePage(page).open(world.runId!);
  await expect(page.getByTestId(TESTIDS.run.status)).toBeVisible();
  await page.mouse.move(0, 0);
  await expect(page.locator('.ant-notification-notice')).toHaveCount(0, { timeout: 10000 });
  await page.getByTestId(TESTIDS.run.centerTab('code')).click();
  const editor = page.getByTestId(TESTIDS.run.codeEditor);
  await editor.getByText(/^Changes \(\d+\)/).click();
  await editor.getByRole('button', { name: /Sample\.java/ }).click();
  await expect(editor.getByText('Select a file to view its changes')).toBeHidden();
  expect(dbmlRequests).toHaveLength(0);

  await editor.getByRole('button', { name: /schema\.dbml/ }).click();
  await editor.getByText('Preview', { exact: true }).click();
  await expect(editor.locator('.human-gate-mermaid svg')).toBeVisible({ timeout: 30000 });
  await expect(editor.locator('.human-gate-mermaid')).toContainText('users');
  expect(dbmlRequests.length).toBeGreaterThan(0);
});
