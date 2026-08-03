import { expect, test } from '@playwright/test';
import { World } from '../fixtures/api-world';

test('gate-rework: rework на human_approval (3 строки + целый файл) перезапускает ai-ноду, повторный approve завершает ран', async ({ request }) => {
  const world = new World(request);
  const instruction = [
    'Адресуй оба замечания.',
    '',
    '1.',
    'Path: src/review/Alpha.txt',
    'Scope: selection',
    'Instruction: Уточни строки 2-4 — добавь детали.',
    'Range: L2:C1 - L4:C40',
    'Selected fragment:',
    '```',
    'line two',
    'line three',
    'line four',
    '```',
    '',
    '2.',
    'Path: src/review/Beta.md',
    'Scope: file',
    'Instruction: Переработай файл целиком — добавь вводную секцию.',
  ].join('\n');

  await test.step('Дано: заглушка claude-агента создала 2 файла, ран на гейте human_approval', async () => {
    await world.withProject();
    await world.importFlow('gate-rework');
    await world.launchRun();
    await world.waitForGate('human_approval');
  });

  await test.step('Когда: ревьюер запрашивает rework — 3 строки Alpha.txt + целый файл Beta.md', async () => {
    await world.requestRework({ instruction, comment: 'rework: 3 строки + целый файл' });
  });

  await test.step('Тогда: решение зафиксировано в аудите рана (gate_rework_requested + инструкция)', async () => {
    await expect
      .poll(
        async () => {
          const events = await world.listAudit();
          const rework = events.find((e) => e.event_type === 'gate_rework_requested');
          return rework ? JSON.stringify(rework.payload ?? {}) : '';
        },
        { timeout: 15000 },
      )
      .toContain('Beta.md');
  });

  await test.step('И: ран возвращается в ai-ноду и снова доходит до гейта', async () => {
    await world.waitForGate('human_approval', 60000);
  });

  await test.step('Тогда: повторный approve завершает ран', async () => {
    await world.approve('LGTM после rework');
    await world.waitForStatus('completed', 30000);
  });
});
