import { expect, test, type APIRequestContext } from '@playwright/test';
import { World } from '../fixtures/api-world';
import { startDebugRun, nodeAttempts } from '../fixtures/debug-world';
import { GateConsole } from '../pages/GateConsole';
import { FlowDebugPage } from '../pages/FlowDebugPage';

test.use({ actionTimeout: 15_000 });

async function updateAiInstruction(request: APIRequestContext, world: World): Promise<void> {
  const flowId = world.flowCanonicalName!.split('@')[0]!;
  const fetched = await request.get(`/api/flows/${flowId}`, { headers: world.authHeaders() });
  expect(fetched.ok(), await fetched.text()).toBeTruthy();
  const draft = ((await fetched.json()) as { data: { flow_yaml: string; resource_version: number } }).data;
  const changedYaml = draft.flow_yaml.replace('Refined by agent.', 'Refined by agent after debug continuation.');
  expect(changedYaml).not.toBe(draft.flow_yaml);
  const saved = await request.post(`/api/flows/${flowId}/save`, {
    headers: world.authHeaders(world.adminToken, world.idempotent()),
    data: {
      flow_id: flowId, coding_agent: 'claude', team_code: null, platform_code: 'BACK',
      tags: [], flow_kind: null, risk_level: null, scope: 'team', lifecycle_status: 'active',
      forked_from: null, forked_by: null, source_ref: null, source_path: null,
      flow_yaml: changedYaml, publish: false, release: false, base_version: null,
      resource_version: draft.resource_version,
    },
  });
  expect(saved.ok(), await saved.text()).toBeTruthy();
}

test('debug run continues from an AI checkpoint using the updated draft instruction', async ({ page, request }) => {
  test.setTimeout(180_000);
  const world = await startDebugRun(page, request, 'ai-gate-smoke');
  try {
    const firstGate = await world.waitForGate('human_approval', 60_000);
    await page.goto(`/#/flow-debug?flowId=${encodeURIComponent(world.flowCanonicalName!)}&runId=${world.runId}`);
    await expect(page.getByRole('row', { name: /Run Status Waiting/ })).toBeVisible();
    await new FlowDebugPage(page).openActions();
    await page.getByRole('menuitem', { name: /Stop|Остановить/ }).click();
    await world.waitForStatus('cancelled', 30_000);

    await updateAiInstruction(request, world);
    const optionsUrl = `/api/runs/${world.runId}/debug-continuation/options?node_id=ai-refine`;
    await expect.poll(async () => {
      const response = await request.get(optionsUrl, { headers: world.authHeaders() });
      const options = ((await response.json()) as { data: { compatible: boolean; attempts: Array<{ available: boolean }> } }).data;
      return options.compatible && options.attempts.some(attempt => attempt.available);
    }, { timeout: 30_000 }).toBe(true);

    await page.reload();
    await expect(page.getByRole('row', { name: /Run Status Cancelled/ })).toBeVisible();
    await page.locator('.react-flow__node[data-id="ai-refine"]').click();
    await new FlowDebugPage(page).openActions();
    await page.getByRole('menuitem', { name: /Continue from selected node|Продолжить с выбранной ноды/ }).click();
    const dialog = page.getByRole('dialog');
    await expect(dialog.getByRole('radio').first()).toBeEnabled();
    await dialog.getByRole('radio').first().check();
    const continueUrl = `/api/runs/${world.runId}/debug-continuations`;
    const continued = page.waitForResponse(response => response.request().method() === 'POST'
      && new URL(response.url()).pathname === continueUrl);
    await dialog.getByRole('button', { name: /^(Continue|Продолжить)$/ }).click();
    const receipt = await continued;
    expect(receipt.ok(), await receipt.text()).toBe(true);
    const accepted = ((await receipt.json()) as { data: { operation_id: string } }).data;

    await expect.poll(() => nodeAttempts(request, world, 'ai-refine'), { timeout: 60_000 })
      .toBeGreaterThanOrEqual(2);
    await expect.poll(async () => {
      const run = await world.getRun();
      return run.status === 'waiting_gate' && run.current_gate?.gate_kind === 'human_approval'
        && run.current_gate.gate_id !== firstGate ? run.current_gate.gate_id : null;
    }, { timeout: 60_000 }).not.toBeNull();
    const key = await receipt.request().headerValue('Idempotency-Key');
    expect(key).toBeTruthy();
    const replay = await request.post(continueUrl, {
      headers: world.authHeaders(world.adminToken, { 'Idempotency-Key': key! }),
      data: receipt.request().postDataJSON(),
    });
    expect(replay.ok(), await replay.text()).toBe(true);
    expect((await replay.json()).data).toMatchObject({ operation_id: accepted.operation_id, status: 'COMMITTED' });
    const nextGate = await world.currentGateId();
    await page.goto(`/#/gate-approval?runId=${world.runId}&gateId=${nextGate}`);
    await new GateConsole(page).approve('Continued run accepted');
    await world.waitForStatus('completed', 60_000);
  } finally {
    if ((await world.getRun()).status === 'waiting_gate') await world.cancelRun();
  }
});
