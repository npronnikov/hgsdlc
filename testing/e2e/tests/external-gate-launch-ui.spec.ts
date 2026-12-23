import { randomUUID } from 'node:crypto';
import { expect, test } from '@playwright/test';
import { World } from '../fixtures/api-world';
import { FakeJenkins } from '../fixtures/fake-jenkins';
import { chooseAntSelectOption } from '../lib/antd';
import { TESTIDS } from '../../../frontend/src/shared/testids/testids';

test.use({ actionTimeout: 15_000 });

test('launch UI requires an adapter choice and dispatches only to the selected Jenkins', async ({ page, request }) => {
  test.setTimeout(240_000);
  const first = await FakeJenkins.start({ resultForAttempt: () => 'SUCCESS' });
  const second = await FakeJenkins.start({ resultForAttempt: () => 'SUCCESS' });
  const world = new World(request);
  const projectName = `External gate UI ${randomUUID().slice(0, 8)}`;
  try {
    await world.withProject({ name: projectName });
    await world.publishFlow('external-gate');
    const addAdapter = async (name: string, url: string) => {
      const response = await request.post(`/api/projects/${world.projectId}/external-gates/adapters`, {
        headers: world.authHeaders(),
        data: {
          providerType: 'jenkins', displayName: name,
          configYaml: `connection:\n  baseUrl: ${url}\n  username: svc-e2e\njob:\n  path: e2e/gate-job\n`,
          secretInput: 'fake-token', activate: true, completion_mode: 'polling',
          completion_timeout_seconds: 300,
        },
      });
      expect(response.ok(), await response.text()).toBeTruthy();
      return ((await response.json()) as { data: { id: string } }).data.id;
    };
    await addAdapter('First Jenkins', first.url);
    const selectedId = await addAdapter('Second Jenkins', second.url);

    await page.goto('/#/run-launch');
    await page.getByTestId('launch-parameters').click();
    await chooseAntSelectOption(page, page.locator('.run-launch-project-item .ant-select'), projectName);
    await chooseAntSelectOption(page, page.locator('.run-launch-flow-item .ant-select'), world.flowCanonicalName!);
    await page.locator('.run-launch-section-task textarea').first().fill('External gate adapter UI selection');
    const adapterSelect = page.getByTestId(TESTIDS.runLaunch.externalGateSelect('e2e-gate'));
    await expect(adapterSelect).toBeVisible();
    const launch = page.locator('.page-header-controls').getByRole('button', { name: /(?:Launch|Запустить)$/ });
    await expect(launch).toBeDisabled();
    await chooseAntSelectOption(page, adapterSelect, 'Second Jenkins');
    await expect(launch).toBeEnabled();

    const launched = page.waitForResponse(response => new URL(response.url()).pathname === '/api/runs'
      && response.request().method() === 'POST', { timeout: 15_000 });
    await launch.click();
    const response = await launched;
    expect(response.ok(), await response.text()).toBeTruthy();
    expect(response.request().postDataJSON().external_gate_bindings).toEqual({ 'e2e-gate': selectedId });
    world.runId = ((await response.json()) as { data: { run_id: string } }).data.run_id;
    await world.waitForStatus('completed', 120_000);
    expect(second.recordedRequests().some(entry => entry.url.endsWith('/buildWithParameters'))).toBe(true);
    expect(first.recordedRequests().some(entry => entry.url.endsWith('/buildWithParameters'))).toBe(false);
  } finally {
    await first.stop();
    await second.stop();
  }
});
