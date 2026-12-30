import { randomUUID } from 'node:crypto';
import { expect, test } from '@playwright/test';
import { TESTIDS } from '../../../frontend/src/shared/testids/testids';
import { World } from '../fixtures/api-world';
import { chooseAntSelectOption } from '../lib/antd';

interface LaunchProfile {
  id: string;
  resource_version: number;
  shared_with_product_owner: boolean;
  product_owner_repository_alias: string | null;
}

test('Product Owner launches only a shared Launch Profile in Simple Mode', async ({ browser, request }) => {
  test.setTimeout(120_000);
  const world = new World(request);
  const tag = randomUUID().slice(0, 8);
  const teamName = `PO journey ${tag}`;
  const po = `po_journey_${tag}`;
  const outsider = `po_outside_${tag}`;
  const dev = `dev_profile_${tag}`;
  const password = `e2e-${randomUUID()}`;

  await world.withNewTeam(teamName);
  const owningTeam = world.teamId;
  await world.withUser({ username: po, password, teamRole: 'PRODUCT_OWNER', teamId: owningTeam });
  await world.withUser({ username: dev, password, teamRole: 'DEV', teamId: owningTeam });
  await world.withProject({ name: `PO project ${tag}`, teamId: owningTeam });
  await world.publishFlow('smoke');
  const projectId = world.projectId!;
  const profileName = `Review readiness ${tag}`;
  const devToken = await world.userToken(dev);
  const poToken = await world.userToken(po);

  const created = await request.put(`/api/projects/${projectId}/launch-profiles`, {
    headers: world.authHeaders(devToken),
    data: {
      name: profileName,
      flow_canonical_name: world.flowCanonicalName,
      flow_repository_alias: 'main',
      publish_mode: 'local',
      gate_mode: 'require_all_gates',
      external_gate_bindings: {},
      expected_resource_version: null,
    },
  });
  expect(created.ok(), await created.text()).toBe(true);
  let profile = ((await created.json()) as { data: LaunchProfile }).data;
  expect(profile.shared_with_product_owner).toBe(false);

  const hidden = await request.get(`/api/projects/${projectId}/launch-profiles`, {
    headers: world.authHeaders(poToken),
  });
  expect(hidden.ok(), await hidden.text()).toBe(true);
  expect(((await hidden.json()) as { data: LaunchProfile[] }).data).toEqual([]);

  const shared = await request.put(`/api/projects/${projectId}/launch-profiles/${profile.id}/product-owner-access`, {
    headers: world.authHeaders(devToken),
    data: {
      shared_with_product_owner: true,
      product_owner_repository_alias: 'main',
      expected_resource_version: profile.resource_version,
    },
  });
  expect(shared.ok(), await shared.text()).toBe(true);
  profile = ((await shared.json()) as { data: LaunchProfile }).data;
  expect(profile).toMatchObject({ shared_with_product_owner: true, product_owner_repository_alias: 'main' });

  await world.withNewTeam(`PO outside ${tag}`);
  await world.withUser({ username: outsider, password, teamRole: 'PRODUCT_OWNER', teamId: world.teamId });
  const outsiderToken = await world.userToken(outsider);
  const forbidden = await request.post(`/api/projects/${projectId}/launch-profiles/${profile.id}/runs`, {
    headers: world.authHeaders(outsiderToken, world.idempotent()),
    data: { feature_request: `Outside request ${tag}`, expected_resource_version: profile.resource_version },
  });
  expect([403, 404]).toContain(forbidden.status());

  const context = await browser.newContext({ storageState: await world.userStorageStatePath(po) });
  try {
    const page = await context.newPage();
    await page.goto('/#/product-pipeline');
    await expect(page).toHaveURL(/run-launch/);
    await expect(page.getByTestId('launch-parameters')).toHaveCount(0);
    await chooseAntSelectOption(page, page.getByTestId('launch-project'), `PO project ${tag}`);
    await chooseAntSelectOption(page, page.locator('.run-launch-profile-search'), profileName);
    await page.locator('#run-launch-feature-request').fill(`Review release readiness for ${tag}`);
    await expect(page.locator('.launch-summary')).toContainText('main');
    const launchResponse = page.waitForResponse((response) => response.url().includes(`/launch-profiles/${profile.id}/runs`)
      && response.request().method() === 'POST');
    await page.getByTestId('launch-run').click();
    const launched = await launchResponse;
    expect(launched.ok(), await launched.text()).toBe(true);
    world.runId = ((await launched.json()) as { data?: { run_id?: string } }).data?.run_id ?? null;
    expect(world.runId).toBeTruthy();
    await world.waitForGate('human_input', 60_000);
    await expect(page).toHaveURL(new RegExp(`runId=${world.runId}`));
    await page.goto(`/#/run-console?runId=${world.runId}&view=classic`);
    await expect(page.getByTestId('simple-toggle-gate')).toBeVisible();
    await expect(page.getByTestId('toggle-run-view')).toHaveCount(0);
    await world.advanceToApprovalGate();
    await expect(page.getByTestId('simple-gate-waiting')).toContainText('Approval required from');
    await expect(page.getByTestId('simple-toggle-gate')).toHaveCount(0);
    const approvalId = (await world.getRun()).current_gate!.gate_id;
    const review = await request.get(`/api/runtime/gates/${approvalId}/review`, {
      headers: world.authHeaders(poToken),
    });
    expect(review.status()).toBe(403);

    await world.approve();
    await world.waitForStatus('completed', 30_000);
    await expect(page.getByTestId('simple-publication')).toContainText('main', { timeout: 15_000 });
    await expect(page.getByTestId('simple-summary')).toContainText('Completed without publication');
    await expect(page.getByTestId('simple-toggle-code')).toHaveCount(0);
    await expect(page.getByTestId(TESTIDS.run.codeEditor)).toHaveCount(0);
  } finally {
    await context.close();
    if (world.runId && (await world.getRun()).status === 'waiting_gate') await world.cancelRun();
  }
});
