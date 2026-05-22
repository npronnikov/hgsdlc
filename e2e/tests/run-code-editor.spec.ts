import { expect, test } from '@playwright/test';
import { World } from '../fixtures/api-world';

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
