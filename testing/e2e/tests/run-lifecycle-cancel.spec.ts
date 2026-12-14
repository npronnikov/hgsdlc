import { expect, test } from '@playwright/test';
import { World } from '../fixtures/api-world';

test('run-lifecycle-cancel: cancel рана на гейте переводит его в cancelled и фиксируется в аудите', async ({ request }) => {
  const world = new World(request);

  await test.step('Дано: ран smoke-flow дошёл до первого гейта', async () => {
    await world.launchSmokeRun();
  });

  await test.step('Когда: оператор отменяет ран', async () => {
    await world.cancelRun();
  });

  await test.step('Тогда: ран переходит в cancelled и аудит фиксирует отмену', async () => {
    await world.waitForStatus('cancelled', 15000);
    await expect
      .poll(async () => (await world.listAudit()).some((e) => e.event_type === 'run_cancelled'), { timeout: 15000 })
      .toBe(true);
  });
});
