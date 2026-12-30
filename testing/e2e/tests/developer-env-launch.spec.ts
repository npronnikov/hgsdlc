import { randomUUID } from 'node:crypto';
import { expect, test } from '@playwright/test';
import { World } from '../fixtures/api-world';
import { chooseAntSelectOption } from '../lib/antd';
import { RunConsolePage } from '../pages/RunConsolePage';

test('developer journey: required Flow env is entered in Run Launch and reaches the command', async ({ browser, request }) => {
  test.setTimeout(90_000);
  const world = new World(request);
  const tag = randomUUID().slice(0, 8);
  const flowId = `journey-env-${tag}`;
  const username = `journey_env_dev_${tag}`;
  const password = `e2e-${randomUUID()}`;
  const value = `release-${tag}`;
  const yaml = `id: ${flowId}
version: "0.1"
canonical_name: ${flowId}@0.1
title: Journey environment launch
start_node_id: write-env
failure_node_id: done
env_fields:
  - key: CHECK_NAME
    title: Check name
    hint: Enter a release name
nodes:
  - id: write-env
    title: Save the launch value
    type: command
    execution_context: []
    instruction: |
      set -e
      mkdir -p qa
      printf '%s\\n' '\${env.CHECK_NAME}' > qa/env-check.txt
    on_success:
      transition: done
  - id: done
    title: Done
    type: terminal
    execution_context: []
`;

  await world.withNewTeam(`Env journey ${tag}`);
  await world.withUser({ username, password, teamRole: 'DEV', teamId: world.teamId });
  await world.withProject({ name: `Env project ${tag}` });
  const saved = await request.post(`/api/flows/${flowId}/save`, {
    headers: world.authHeaders(world.adminToken, world.idempotent()),
    data: {
      flow_id: flowId,
      coding_agent: 'claude',
      team_code: `Env journey ${tag}`,
      platform_code: 'BACK',
      tags: ['journey'],
      scope: 'team',
      lifecycle_status: 'active',
      flow_yaml: yaml,
      publish: true,
      release: false,
      resource_version: 0,
    },
  });
  expect(saved.ok(), await saved.text()).toBe(true);

  const token = await world.userToken(username);
  const context = await browser.newContext({ storageState: await world.userStorageStatePath(username) });
  try {
    const page = await context.newPage();
    const view = new RunConsolePage(page);
    await page.goto(`/#/run-launch?projectId=${world.projectId}`);
    await view.toggleMode();
    await chooseAntSelectOption(page, page.locator('.run-launch-flow-item .ant-select'), `${flowId}@0.1`);
    const envInput = page.getByRole('textbox', { name: 'Check name' });
    await expect(envInput).toHaveAttribute('placeholder', 'Enter a release name');
    await page.locator('#run-launch-feature-request').fill(`Write release marker for ${tag}`);
    await view.toggleMode();
    await expect(page.getByTestId('launch-parameters')).toBeVisible();
    await expect(page.getByTestId('launch-run')).toBeDisabled();
    await page.getByRole('button', { name: 'Open parameters' }).click();
    await expect(page.getByTestId('launch-parameters')).toHaveCount(0);
    await expect(envInput).toBeFocused();
    await envInput.fill(value);
    await chooseAntSelectOption(page, page.locator('.run-launch-publish-mode-item .ant-select'), 'No publication');
    await view.toggleMode();
    await view.toggleMode();
    await expect(page.locator('.launch-summary')).toBeVisible();
    await expect(page.locator('.launch-summary')).not.toContainText(value);
    await page.locator('#run-launch-feature-request').press('Control+Enter');
    await expect(page).toHaveURL(/run-console\?runId=/);
    const runId = new URL(page.url().replace('/#/', '/')).searchParams.get('runId');
    expect(runId).toBeTruthy();
    world.runId = runId;
    await world.waitForStatus('completed', 60_000);

    const params = await request.get(`/api/runs/${runId}/launch-params`, { headers: world.authHeaders(token) });
    expect(params.ok(), await params.text()).toBe(true);
    expect(await params.text()).toContain(value);
    const file = await request.get(`/api/runs/${runId}/file?path=qa%2Fenv-check.txt`, {
      headers: world.authHeaders(token),
    });
    expect(file.ok(), await file.text()).toBe(true);
    expect(await file.text()).toContain(value);
  } finally {
    await context.close();
  }
});
