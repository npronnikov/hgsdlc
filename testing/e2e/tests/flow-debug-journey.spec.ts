import { expect, test } from '@playwright/test';
import { startDebugRun, nodeAttempts } from '../fixtures/debug-world';
import { GateInputPage } from '../pages/GateInputPage';
import { GateConsole } from '../pages/GateConsole';
import { FlowDebugPage } from '../pages/FlowDebugPage';

test.use({ actionTimeout: 15_000 });

test('debug draft completes through input and approval, then offers publication in Actions', async ({ page, request }) => {
  test.setTimeout(180_000);
  const world = await startDebugRun(page, request, 'smoke');
  try {
    const inputGate = await world.waitForGate('human_input', 60_000);
    await new GateInputPage(page).open(world.runId!, inputGate);
    await new GateInputPage(page).waitForForm();
    await new GateInputPage(page).fillForm({ summary: 'Debug E2E request', risk: 'low' });
    await new GateInputPage(page).submit();

    const approvalGate = await world.waitForGate('human_approval', 60_000);
    await page.goto(`/#/gate-approval?runId=${world.runId}&gateId=${approvalGate}`);
    await new GateConsole(page).approve('Debug E2E approved');
    await world.waitForStatus('completed', 60_000);

    await page.goto(`/#/flow-debug?flowId=${encodeURIComponent(world.flowCanonicalName!)}&runId=${world.runId}`);
    await expect(page.getByRole('row', { name: /Run Status Completed/ })).toBeVisible();
    await expect(page.getByRole('button', { name: /^(Publication|Публикация)$/ })).toHaveCount(0);
    await new FlowDebugPage(page).openActions();
    const publish = page.getByRole('menuitem', { name: /Publication|Публикация/ });
    await expect(publish).toBeVisible();
    await publish.hover();
    await page.getByRole('menuitem', { name: /^(Publish minor version|Опубликовать минорную версию)/ }).click();
    const flowId = world.flowCanonicalName!.split('@')[0]!;
    await expect.poll(async () => {
      const response = await request.get(`/api/flows/${flowId}/versions`, { headers: world.authHeaders() });
      const versions = ((await response.json()) as { data: Array<{ status: string }> }).data;
      return versions.some(version => version.status === 'published');
    }, { timeout: 30_000 }).toBe(true);
  } finally {
    if ((await world.getRun()).status === 'waiting_gate') await world.cancelRun();
  }
});

test('debug draft follows rework back to the AI node and completes after approval', async ({ page, request }) => {
  test.setTimeout(180_000);
  const world = await startDebugRun(page, request, 'gate-rework');
  try {
    const firstGate = await world.waitForGate('human_approval', 60_000);
    await page.goto(`/#/gate-approval?runId=${world.runId}&gateId=${firstGate}`);
    await new GateConsole(page).requestRework('Review the changes and return to the approval gate.');
    await expect.poll(() => nodeAttempts(request, world, 'ai-create-files'), { timeout: 60_000 })
      .toBeGreaterThanOrEqual(2);
    const rework = (await world.listAudit()).find(event => event.event_type === 'gate_rework_requested');
    expect(rework?.payload).toMatchObject({
      session_policy_requested: 'resume_previous_session',
      session_policy_effective: 'resume_previous_session',
    });
    await expect.poll(async () => {
      const run = await world.getRun();
      return run.status === 'waiting_gate' && run.current_gate?.gate_id !== firstGate
        && run.current_gate?.gate_kind === 'human_approval' ? run.current_gate.gate_id : null;
    }, { timeout: 60_000 }).not.toBeNull();
    const secondGate = await world.currentGateId();
    await page.goto(`/#/gate-approval?runId=${world.runId}&gateId=${secondGate}`);
    await new GateConsole(page).approve('Rework accepted');
    await world.waitForStatus('completed', 60_000);
  } finally {
    if ((await world.getRun()).status === 'waiting_gate') await world.cancelRun();
  }
});
