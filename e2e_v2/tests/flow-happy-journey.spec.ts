import { test, expect } from '@playwright/test';
import { World } from '../fixtures/api-world';
import { GateInputPage } from '../pages/GateInputPage';
import { RunConsolePage } from '../pages/RunConsolePage';
import { GateConsole } from '../pages/GateConsole';

test('flow-happy-journey: сквозной путь — опросник(UI) → одобрение(UI) → completed', async ({ page, request }) => {
  const world = new World(request);
  const gateInput = new GateInputPage(page);

  await test.step('Дано: ран smoke-flow остановился на гейте human_input', async () => {
    const inputGateId = await world.launchSmokeRun();
    await gateInput.open(world.runId!, inputGateId);
    await gateInput.waitForForm();
  });

  await test.step('Когда: оператор заполняет опросник и одобряет изменения', async () => {
    await gateInput.fillForm({ summary: 'golden path: e2e_v2 full UI journey', risk: 'low' });
    await gateInput.submit();
    await world.waitForGate('human_approval');
    await new RunConsolePage(page).openAtGate(world.runId!);
    await new GateConsole(page).approve('LGTM e2e_v2');
  });

  await test.step('Тогда: ран завершается со статусом completed', async () => {
    await expect
      .poll(async () => (await world.getRun())?.status, { timeout: 30000, intervals: [1000] })
      .toBe('completed');
    await expect(new RunConsolePage(page).statusBadge()).toHaveText('Completed', { timeout: 15000 });
  });
});
