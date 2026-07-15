import { test, expect } from '@playwright/test';
import { World } from '../fixtures/api-world';
import { RunConsolePage } from '../pages/RunConsolePage';
import { GateConsole } from '../pages/GateConsole';
import { TESTIDS } from '../../frontend/src/testids';

test('gate-takeover @fast: переход человека гейта human_approval переводит ран в human_takeover', async ({ page, request }) => {
  const world = new World(request);

  await test.step('Дано: ран smoke-flow дошёл до гейта одобрения', async () => {
    await world.launchSmokeRun();
    await world.advanceToApprovalGate({ summary: 'takeover e2e', risk: 'low' });
  });

  await test.step('Когда: оператор забирает ран на ручное ведение', async () => {
    await new RunConsolePage(page).openAtGate(world.runId!);
    await new GateConsole(page).takeOver();
  });

  await test.step('Тогда: ран переходит в статус human_takeover и рейл предлагает завершить перехват', async () => {
    await expect
      .poll(async () => (await world.getRun())?.status, { timeout: 30000, intervals: [1000] })
      .toBe('human_takeover');
    await expect(page.getByTestId(TESTIDS.gate.takeoverEnd)).toBeVisible({ timeout: 15000 });
  });
});
