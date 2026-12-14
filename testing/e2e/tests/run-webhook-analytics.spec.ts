import { randomUUID } from 'node:crypto';
import { createServer } from 'node:http';
import { expect, test } from '@playwright/test';
import { World } from '../fixtures/api-world';
import { chooseAntSelectOption } from '../lib/antd';

test('completed DEV Run delivers its project webhook and is discoverable in Analytics filters', async ({ browser, request }) => {
  test.setTimeout(90_000);
  const world = new World(request);
  const tag = randomUUID().slice(0, 8);
  const team = `Hook analytics ${tag}`;
  const username = `hook_dev_${tag}`;
  const password = `e2e-${randomUUID()}`;
  const tokenValue = `hook-${tag}`;
  const deliveries: Array<{ token: string | undefined; payload: Record<string, unknown> }> = [];
  const server = createServer(async (req, res) => {
    const chunks: Buffer[] = [];
    for await (const chunk of req) chunks.push(Buffer.from(chunk));
    deliveries.push({
      token: req.headers['x-webhook-token'] as string | undefined,
      payload: JSON.parse(Buffer.concat(chunks).toString('utf8')) as Record<string, unknown>,
    });
    res.writeHead(200, { 'Content-Type': 'text/plain', 'Content-Length': '2', Connection: 'close' });
    res.end('OK');
  });
  await new Promise<void>((resolve, reject) => server.listen(0, '127.0.0.1', (error?: Error) => error ? reject(error) : resolve()));
  try {
    const address = server.address();
    if (!address || typeof address === 'string') throw new Error('Webhook receiver has no TCP address');
    await world.withNewTeam(team);
    await world.withUser({ username, password, teamRole: 'DEV', teamId: world.teamId });
    await world.withProject({ name: `Hook project ${tag}` });
    await world.publishFlow('ai-stub');
    const devToken = await world.userToken(username);
    const settings = await request.put(`/api/projects/${world.projectId}/webhooks/settings`, {
      headers: world.authHeaders(devToken), data: { outbound_enabled: true },
    });
    expect(settings.ok(), await settings.text()).toBe(true);
    const hook = await request.post(`/api/projects/${world.projectId}/webhooks/outbound`, {
      headers: world.authHeaders(devToken),
      data: {
        name: 'completion-audit',
        display_name: 'Completion audit',
        url: `http://127.0.0.1:${address.port}/hook`,
        method: 'POST',
        event: 'RUN_COMPLETED',
        header_name: 'X-Webhook-Token',
        token: tokenValue,
      },
    });
    expect(hook.ok(), await hook.text()).toBe(true);
    expect((await hook.text())).not.toContain(tokenValue);

    const launched = await request.post('/api/runs', {
      headers: world.authHeaders(devToken, world.idempotent()),
      data: {
        project_id: world.projectId,
        flow_canonical_name: world.flowCanonicalName,
        feature_request: `Webhook analytics check ${tag}`,
        ai_session_mode: 'isolated_attempt_sessions',
        publish_mode: 'local',
        repository_aliases: ['main'],
      },
    });
    expect(launched.ok(), await launched.text()).toBe(true);
    world.runId = ((await launched.json()) as { data?: { run_id?: string } }).data?.run_id ?? null;
    expect(world.runId).toBeTruthy();
    await world.waitForStatus('completed', 60_000);

    await expect.poll(() => deliveries.find((delivery) => delivery.payload.runId === world.runId),
      { timeout: 15_000 }).toMatchObject({
      token: tokenValue,
      payload: { event: 'RUN_COMPLETED', runId: world.runId },
    });
    await expect.poll(async () => {
      const records = await request.get(`/api/runs/${world.runId}/outbound-records`, {
        headers: world.authHeaders(devToken),
      });
      expect(records.ok(), await records.text()).toBe(true);
      return ((await records.json()) as { data: Array<{ event: string; http_status: number }> }).data;
    }, { timeout: 10_000 }).toEqual(expect.arrayContaining([
      expect.objectContaining({ event: 'RUN_COMPLETED', http_status: 200 }),
    ]));
    const options = await request.get('/api/analytics/options', { headers: world.authHeaders(devToken) });
    expect(options.ok(), await options.text()).toBe(true);
    const available = ((await options.json()) as {
      data: { teams: Array<{ id: string }>; projects: Array<{ id: string }> };
    }).data;
    expect(available.teams.map((item) => item.id)).toContain(world.teamId);
    expect(available.projects.map((item) => item.id)).toContain(world.projectId);

    const context = await browser.newContext({ storageState: await world.userStorageStatePath(username) });
    try {
      const page = await context.newPage();
      await page.goto('/#/analytics');
      await expect(page.getByRole('tab', { name: 'Team results' })).toBeVisible();
      await chooseAntSelectOption(page, page.locator('.page-header-controls .ant-select').nth(2), `Hook project ${tag}`);
      await expect(page).toHaveURL(new RegExp(`project_id=${world.projectId}`));
    } finally {
      await context.close();
    }
  } finally {
    await new Promise<void>((resolve) => server.close(() => resolve()));
  }
});
