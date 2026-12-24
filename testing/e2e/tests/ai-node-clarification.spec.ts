import { expect, test, type Page } from '@playwright/test';
import { World } from '../fixtures/api-world';
import type { Gate } from '../fixtures/types';
import { chooseAntSelectOption } from '../lib/antd';
import { RunConsolePage } from '../pages/RunConsolePage';

interface FlowDraft {
  canonical_name: string;
  flow_yaml: string;
  resource_version: number;
}

interface Clarification {
  gate_id: string;
  gate_kind: string;
  node_id: string;
  node_execution_id: string;
  assignee_role: string;
  turn_no: number;
  can_answer: boolean;
  answered_by: string | null;
  form: { fields: Array<{ id: string; type?: string; options?: string[]; value: string | null }> };
  original_form: Clarification['form'];
  filled_form: Clarification['form'] | null;
}

async function openFromInbox(page: Page, gateId: string): Promise<void> {
  await page.goto('/#/gates-inbox?kind=ai_clarification');
  await page.getByTestId('gates-inbox-row').and(page.locator(`[data-gate-id="${gateId}"]`)).click();
  await expect(page).toHaveURL(new RegExp(`gate-clarification.*gateId=${gateId}`));
}

test('two AI clarifications continue the same attempt and route once', async ({ page, request }) => {
  test.setTimeout(90_000);
  const world = new World(request);
  await world.withProject();
  await world.importFlow('ai-node-clarification');
  const flowId = world.flowCanonicalName!.split('@')[0]!;
  const headers = world.authHeaders();

  await test.step('Enable and publish clarification from the AI node settings', async () => {
    await page.goto(`/#/flows/${flowId}`);
    await page.getByRole('button', { name: /^Actions/ }).click();
    await page.getByRole('menuitem', { name: /Edit$/ }).click();
    await page.getByRole('tab', { name: 'Outline', exact: false }).click();
    await page.getByRole('button', { name: 'Select node implement', exact: true }).click();
    await page.getByRole('tab', { name: 'General', exact: true }).click();
    await page.getByTestId('flow-ai-clarification-enabled').check();
    await chooseAntSelectOption(page, page.getByTestId('flow-ai-clarification-assignee'), 'Product Owner');
    const saved = page.waitForResponse((response) =>
      response.url().endsWith(`/api/flows/${flowId}/save`) && response.request().method() === 'POST');
    await page.getByRole('button', { name: 'Save', exact: true }).click();
    const draftResponse = await saved;
    expect(draftResponse.ok(), await draftResponse.text()).toBe(true);
    const { data: draft } = await draftResponse.json() as { data: FlowDraft };
    expect(draft.flow_yaml).toMatch(/clarification:\n\s+enabled: true\n\s+assignee: PRODUCT_OWNER/);
    const publish = await request.post(`/api/flows/${flowId}/save`, {
      headers: world.authHeaders(world.adminToken, world.idempotent()),
      data: {
        flow_id: flowId, coding_agent: 'claude', platform_code: 'BACK',
        scope: 'team', lifecycle_status: 'active', flow_yaml: draft.flow_yaml,
        resource_version: draft.resource_version, publish: true, release: false,
      },
    });
    expect(publish.ok(), await publish.text()).toBe(true);
    world.flowCanonicalName = ((await publish.json()) as { data: FlowDraft }).data.canonical_name;
  });

  await world.launchRun({ debugMode: false, featureRequest: 'Use both answers in the clarification result' });
  const runId = world.runId!;
  const getClarification = async (gateId: string): Promise<Clarification> => {
    const response = await request.get(`/api/gates/${gateId}/clarification`, { headers });
    expect(response.ok(), await response.text()).toBe(true);
    return ((await response.json()) as { data: Clarification }).data;
  };

  const firstGate = await world.waitForGate('ai_clarification');
  const first = await getClarification(firstGate);
  const firstOptions = ['Create a new request', 'Reject the duplicate'];
  expect(first).toMatchObject({
    gate_kind: 'ai_clarification', node_id: 'implement', assignee_role: 'PRODUCT_OWNER',
    turn_no: 1, can_answer: true,
    form: { fields: [{ id: 'duplicate_request', type: 'radio', options: firstOptions, value: null }] },
  });
  await openFromInbox(page, firstGate);
  await page.getByTestId('human-input-custom-duplicate_request').click();
  await page.getByTestId('human-input-custom-value-duplicate_request').fill('Return existing request');
  await page.getByTestId('ai-clarification-answer').click();

  const secondGate = await world.waitForGate((gate) =>
    gate?.gate_kind === 'ai_clarification' && gate.gate_id !== firstGate);
  expect(await getClarification(secondGate)).toMatchObject({
    gate_kind: 'ai_clarification', node_execution_id: first.node_execution_id, turn_no: 2, can_answer: true,
  });
  await openFromInbox(page, secondGate);
  await page.getByTestId('human-input-input-notification').fill('Owner only');
  await page.getByTestId('ai-clarification-answer').click();
  // The worker can take one 30-second queue poll to resume before publishing.
  await world.waitForStatus('completed', 45_000);

  const artifacts = await world.listArtifacts();
  const results = artifacts.filter((artifact) => artifact.path?.endsWith('clarification-result.txt'));
  expect(results).toHaveLength(1);
  expect(await world.artifactContent(results[0]!.artifact_version_id!)).toBe('Return existing request\nOwner only\n');
  const nodeResponse = await request.get(`/api/runs/${runId}/nodes`, { headers });
  const { data: executions } = (await nodeResponse.json()) as { data: Array<{
    node_execution_id: string; node_id: string; attempt_no: number; agent_session_id: string;
  }> };
  expect(executions.map((execution) => execution.node_id)).toEqual(['implement', 'done']);
  expect(executions[0]).toMatchObject({ node_execution_id: first.node_execution_id, attempt_no: 1 });
  const gateResponse = await request.get(`/api/runs/${runId}/gates`, { headers });
  const { data: gates } = (await gateResponse.json()) as { data: Gate[] };
  expect(gates.map((gate) => gate.gate_id).sort()).toEqual([firstGate, secondGate].sort());
  for (const [gateId, field, answer] of [
    [firstGate, 'duplicate_request', 'Return existing request'], [secondGate, 'notification', 'Owner only'],
  ] as const) {
    expect(await getClarification(gateId)).toMatchObject({
      can_answer: false, answered_by: 'admin', form: { fields: [{ id: field, value: answer }] },
    });
  }
  const answeredFirst = await getClarification(firstGate);
  expect(answeredFirst.original_form).toEqual(first.original_form);
  expect(answeredFirst.filled_form).toMatchObject({
    fields: [{ id: 'duplicate_request', options: firstOptions, value: 'Return existing request' }],
  });

  await test.step('Scroll the node clarification history in a short viewport', async () => {
    await page.setViewportSize({ width: 1280, height: 600 });
    await new RunConsolePage(page).open(runId);
    await page.locator('.react-flow__node[data-id="implement"]').click();
    await page.getByRole('tab', { name: 'Clarifications', exact: true }).click();
    const history = page.getByRole('tabpanel', { name: 'Clarifications' });
    await history.getByRole('tab', { name: /\bClarification 1\b/ }).click();
    await expect(history.getByText('Return existing request', { exact: true })).toBeVisible();
    await history.getByRole('tab', { name: /\bClarification 2\b/ }).click();
    await expect(history.getByText('Owner only', { exact: true })).toBeVisible();
    await expect.poll(() => history.evaluate((panel) => panel.scrollHeight - panel.clientHeight)).toBeGreaterThan(0);

    await history.hover();
    const initialScroll = await history.evaluate((panel) => panel.scrollTop);
    await page.mouse.wheel(0, 600);
    await expect.poll(() => history.evaluate((panel) => panel.scrollTop)).toBeGreaterThan(initialScroll);
  });
});
