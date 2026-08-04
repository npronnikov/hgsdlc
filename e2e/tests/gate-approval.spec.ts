import { test, expect } from '@playwright/test';
import { World } from '../fixtures/api-world';
import { RunConsolePage } from '../pages/RunConsolePage';
import { GateConsole } from '../pages/GateConsole';

test('gate-approval: одобрение гейта human_approval завершает ран', async ({ page, request }) => {
  const world = new World(request);

  await test.step('Дано: ран smoke-flow дошёл до гейта одобрения', async () => {
    await world.launchSmokeRun();
    await world.advanceToApprovalGate({ summary: 'gate-approval e2e', risk: 'low' });
  });

  await test.step('Когда: оператор одобряет изменения в ране', async () => {
    await new RunConsolePage(page).openAtGate(world.runId!);
    await new GateConsole(page).approve('LGTM — e2e_v2');
  });

  await test.step('Тогда: ран переходит в статус completed', async () => {
    await expect
      .poll(async () => (await world.getRun())?.status, { timeout: 30000, intervals: [1000] })
      .toBe('completed');
    await expect(new RunConsolePage(page).statusBadge()).toHaveText('Completed', { timeout: 15000 });
  });
});
