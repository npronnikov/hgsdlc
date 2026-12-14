import { expect, test } from '@playwright/test';
import { World } from '../fixtures/api-world';
import { RunConsolePage } from '../pages/RunConsolePage';
import { GateConsole } from '../pages/GateConsole';
import { TESTIDS } from '../../../frontend/src/shared/testids/testids';

test('gate-takeover: start переводит ран в human_takeover, continue завершает перехват и ран', async ({ page, request }) => {
  const world = new World(request);

  await test.step('Дано: ран smoke-flow дошёл до гейта одобрения', async () => {
    await world.launchSmokeRun();
    await world.advanceToApprovalGate({ summary: 'takeover e2e', risk: 'low' });
  });

  await test.step('Когда: оператор забирает ран на ручное ведение (start)', async () => {
    await new RunConsolePage(page).openAtGate(world.runId!);
    await new GateConsole(page).takeOver();
  });

  await test.step('Тогда: ран переходит в human_takeover и открывается браузерный редактор', async () => {
    await expect
      .poll(async () => (await world.getRun())?.status, { timeout: 30000, intervals: [1000] })
      .toBe('human_takeover');
    await expect(page.getByTestId(TESTIDS.run.codeEditor)).toBeVisible({ timeout: 15000 });
  });

  await test.step('И: возврат на вкладку Gate открывает завершение перехвата', async () => {
    await page.getByTestId(TESTIDS.run.centerTab('gate')).click();
    // После multireview действия approval-гейта (в т.ч. «End takeover») живут в выпадающем
    // меню Actions — как и старт перехвата в GateConsole.takeOver(), сначала открываем меню.
    await page.getByTestId(TESTIDS.gate.summaryCard).getByRole('button', { name: /^(Actions|Действия)$/ }).click();
    await expect(page.getByTestId(TESTIDS.gate.takeoverEnd)).toBeVisible({ timeout: 15000 });
  });

  await test.step('Когда: оператор завершает перехват (continue, без новых коммитов)', async () => {
    await world.continueTakeover('e2e takeover end');
  });

  await test.step('Тогда: ран доходит до terminal и аудит фиксирует завершение перехвата', async () => {
    await world.waitForStatus('completed', 30000);
    await expect(new RunConsolePage(page).statusBadge()).toHaveText('Completed', { timeout: 15000 });
    await expect
      .poll(async () => (await world.listAudit()).some((e) => e.event_type === 'human_takeover_completed'), { timeout: 15000 })
      .toBe(true);
  });
});
