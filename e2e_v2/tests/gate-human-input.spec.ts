import { test, expect } from '@playwright/test';
import { World } from '../fixtures/api-world';
import { GateInputPage } from '../pages/GateInputPage';

test('gate-human-input @fast: заполнение опросника human_input продвигает ран к одобрению', async ({ page, request }) => {
  const world = new World(request);
  const gateInput = new GateInputPage(page);

  await test.step('Дано: ран smoke-flow остановился на гейте human_input', async () => {
    const gateId = await world.launchSmokeRun();
    await gateInput.open(world.runId!, gateId);
    await gateInput.waitForForm();
  });

  await test.step('Когда: оператор заполняет и сабмитит опросник', async () => {
    await gateInput.fillForm({
      summary: 'e2e_v2: smoke flow запущен, всё зелёное',
      risk: 'low',
      areas: ['backend'],
      reviewer: 'admin',
    });
    await gateInput.submit();
  });

  await test.step('Тогда: ран уходит с human_input на human_approval', async () => {
    await expect
      .poll(async () => (await world.getRun())?.current_gate?.gate_kind, { timeout: 30000, intervals: [1000] })
      .toBe('human_approval');
  });
});
