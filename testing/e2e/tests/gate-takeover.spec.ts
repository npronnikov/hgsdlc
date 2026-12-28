import { randomUUID } from 'node:crypto';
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

test('Simple Mode keeps unsaved Monaco edits after returning to Gate and external completion', async ({ page, request }) => {
  test.setTimeout(100_000);
  const world = new World(request);
  await world.withProject();
  await world.publishFlow('ai-gate-smoke');
  await world.launchRun({ debugMode: false });
  await world.waitForGate('human_approval', 60_000);
  const gate = (await world.getRun()).current_gate!;
  const response = await request.post('/api/gates/' + gate.gate_id + '/takeover/start', {
    headers: { ...world.authHeaders(), 'Idempotency-Key': randomUUID() },
    data: { expected_gate_version: gate.resource_version, comment: 'Check the editor', takeover_mode: 'local' },
  });
  expect(response.ok(), 'local takeover accepted').toBe(true);
  await world.waitForStatus('human_takeover');
  await page.goto('/#/run-console?runId=' + world.runId + '&view=simple');
  const simple = page.getByTestId('simple-run');
  const editor = page.getByTestId(TESTIDS.run.codeEditor);
  const open = simple.getByRole('button', { name: 'Show changes' });
  await open.click();
  await editor.getByText(/^Changes \(\d+\)/).click();
  await editor.getByRole('button', { name: /notes\.md/ }).click();
  await editor.getByText('Source', { exact: true }).click();
  const save = editor.getByRole('button', { name: 'Save', exact: true });
  await expect(save).toBeVisible();
  const lines = editor.locator('.view-lines');
  await lines.click();
  await page.keyboard.insertText('UNSAVED_LOCAL_DRAFT');
  await expect(lines).toContainText('UNSAVED_LOCAL_DRAFT');
  await expect(save).toBeEnabled();
  await simple.getByRole('button', { name: 'Open review materials', exact: true }).click();
  await expect(editor).toBeHidden();
  await open.click();
  await expect(lines).toContainText('UNSAVED_LOCAL_DRAFT');
  await expect(save).toBeEnabled();
  await world.continueTakeover();
  await world.waitForStatus('completed');
  await expect(new RunConsolePage(page).statusBadge()).toHaveText('Completed', { timeout: 15_000 });
  await open.click();
  await expect(lines).toContainText('UNSAVED_LOCAL_DRAFT');
  await expect(save).toHaveCount(0);
  await expect(editor.getByRole('note')).toContainText('Unsaved draft');
});
