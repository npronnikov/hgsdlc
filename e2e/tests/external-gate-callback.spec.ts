import { randomUUID } from 'node:crypto';
import { expect, test } from '@playwright/test';
import { FakeJenkins } from '../fixtures/fake-jenkins';
import { World } from '../fixtures/api-world';

test('project adapter callback token authorizes both callback routes and rotates', async ({ request }) => {
  test.setTimeout(240_000);
  const jenkins = await FakeJenkins.start({ resultForAttempt: () => 'SUCCESS' });
  const world = new World(request);
  try {
    await world.withProject();
    await world.publishFlow('external-gate');
    const created = await request.post(`/api/projects/${world.projectId}/external-gates/adapters`, {
      headers: world.authHeaders(),
      data: { providerType: 'jenkins', displayName: `Callback CI ${randomUUID()}`,
        configYaml: JSON.stringify({ connection: { baseUrl: jenkins.url, username: 'svc-e2e' },
          job: { path: 'e2e/gate-job' }, request: { parameters: [
            { name: 'RETURN_URL', value: '${gate.callback_url}', in: 'body' },
          ] } }),
        secretInput: 'fake-token', activate: true, completion_mode: 'callback',
        completion_timeout_seconds: 300, poll_interval_seconds: 5 },
    });
    expect(created.ok(), await created.text()).toBeTruthy();
    expect(created.headers()['cache-control']).toContain('no-store');
    const adapter = ((await created.json()) as { data: { id: string; callback_token: string } }).data;
    expect(adapter.callback_token).toMatch(/^hgdcb_/);

    const listed = await request.get(`/api/projects/${world.projectId}/external-gates/adapters`, {
      headers: world.authHeaders(),
    });
    expect(await listed.text()).not.toContain(adapter.callback_token);

    await world.launchRun({ flow: world.flowCanonicalName ?? undefined,
      externalGateBindings: { 'e2e-gate': adapter.id } });
    let gateId = '';
    await expect.poll(async () => {
      const response = await request.get(`/api/runs/${world.runId}/external-gates`, {
        headers: world.authHeaders(),
      });
      const gates = ((await response.json()) as { data: Array<{ id: string }> }).data;
      gateId = gates[0]?.id ?? '';
      return gateId;
    }, { timeout: 120_000 }).not.toBe('');

    const callbackUrl = `/api/external-gates/callback/${world.runId}/${gateId}`;
    const invalid = await request.post(callbackUrl, { headers: {
      Authorization: `ApiKey ${adapter.callback_token}`,
    }, data: { status: 'success' } });
    expect(invalid.status()).toBe(401);

    const rotated = await request.post(
      `/api/projects/${world.projectId}/external-gates/adapters/${adapter.id}/callback-token/rotate`,
      { headers: world.authHeaders() },
    );
    expect(rotated.ok(), await rotated.text()).toBeTruthy();
    const nextToken = ((await rotated.json()) as { data: { callback_token: string } }).data.callback_token;
    expect(nextToken).not.toBe(adapter.callback_token);
    const old = await request.post(callbackUrl, {
      headers: { Authorization: `Bearer ${adapter.callback_token}` },
      data: { status: 'success' },
    });
    expect(old.status()).toBe(401);

    const providerBody = { gate_id: gateId, building: true, result: null };
    const provider = await request.post('/api/external-gates/callback/jenkins', {
      headers: { Authorization: `Bearer ${nextToken}`, 'X-HGSDLC-Event-Id': 'building' },
      data: providerBody,
    });
    expect(provider.status(), await provider.text()).toBe(202);

    const headers = { Authorization: `Bearer ${nextToken}`, 'X-HGSDLC-Event-Id': 'terminal' };
    const accepted = await request.post(callbackUrl, { headers, data: { status: 'success' } });
    expect(accepted.status(), await accepted.text()).toBe(202);
    const duplicate = await request.post(callbackUrl, { headers, data: { status: 'success' } });
    expect(duplicate.status(), await duplicate.text()).toBe(202);
    await world.waitForStatus('completed', 120_000);
    expect(jenkins.recordedRequests().some(r => r.body?.includes(nextToken))).toBe(false);
  } finally {
    await jenkins.stop();
  }
});
