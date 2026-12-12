import { randomUUID } from 'node:crypto';
import { expect, test } from '@playwright/test';
import { FakeJenkins } from '../fixtures/fake-jenkins';
import { World } from '../fixtures/api-world';

test('schedule pins its external gate adapter across later adapter additions', async ({ request }) => {
  test.setTimeout(300_000);
  const first = await FakeJenkins.start({ resultForAttempt: () => 'SUCCESS' });
  const second = await FakeJenkins.start({ resultForAttempt: () => 'SUCCESS' });
  const world = new World(request);
  try {
    await world.withProject();
    await world.publishFlow('external-gate');
    const createAdapter = async (name: string, url: string) => {
      const res = await request.post(`/api/projects/${world.projectId}/external-gates/adapters`, {
        headers: world.authHeaders(),
        data: { providerType: 'jenkins', displayName: name,
          configYaml: `connection:\n  baseUrl: ${url}\n  username: svc-e2e\njob:\n  path: e2e/gate-job\n`,
          secretInput: 'fake-token', activate: true, completion_mode: 'polling',
          completion_timeout_seconds: 300, poll_interval_seconds: 5 },
      });
      expect(res.ok(), await res.text()).toBeTruthy();
      return ((await res.json()) as { data: { id: string } }).data.id;
    };
    const firstId = await createAdapter(`Scheduled CI ${randomUUID()}`, first.url);
    const created = await request.post('/api/run-schedules', {
      headers: world.authHeaders(world.adminToken, world.idempotent()),
      data: { project_id: world.projectId, target_branch: 'main',
        flow_canonical_name: world.flowCanonicalName, feature_request: 'scheduled gate',
        ai_session_mode: 'isolated_attempt_sessions', publish_mode: 'local',
        gate_mode: 'require_all_gates', cron_expr: '0 0 0 * * *', timezone: 'UTC',
        overlap_strategy: 'skip', repository_aliases: ['main'],
        external_gate_bindings: { 'e2e-gate': firstId } },
    });
    expect(created.ok(), await created.text()).toBeTruthy();
    const schedule = ((await created.json()) as { data: { id: string; external_gate_bindings: Record<string, string> } }).data;
    expect(schedule.external_gate_bindings).toEqual({ 'e2e-gate': firstId });

    const paused = await request.post(`/api/run-schedules/${schedule.id}/pause`, {
      headers: world.authHeaders(),
    });
    expect(paused.ok(), await paused.text()).toBe(true);
    expect(((await paused.json()) as { data: { status: string } }).data.status).toBe('paused');
    const blockedWhilePaused = await request.post(`/api/run-schedules/${schedule.id}/trigger`, {
      headers: world.authHeaders(world.adminToken, world.idempotent()),
    });
    expect(blockedWhilePaused.status()).toBe(400);
    expect(await blockedWhilePaused.text()).toContain('Schedule is paused');
    const resumed = await request.post(`/api/run-schedules/${schedule.id}/resume`, {
      headers: world.authHeaders(),
    });
    expect(resumed.ok(), await resumed.text()).toBe(true);
    expect(((await resumed.json()) as { data: { status: string } }).data.status).toBe('active');

    const trigger = async () => {
      const res = await request.post(`/api/run-schedules/${schedule.id}/trigger`, {
        headers: world.authHeaders(world.adminToken, world.idempotent()),
      });
      expect(res.ok(), await res.text()).toBeTruthy();
      const row = ((await res.json()) as { data: { last_run_id: string; last_launch_error_code?: string } }).data;
      expect(row.last_launch_error_code).toBeNull();
      expect(row.last_run_id).toBeTruthy();
      world.runId = row.last_run_id;
      await world.waitForStatus('completed', 120_000);
      const gates = await request.get(`/api/runs/${row.last_run_id}/external-gates`, { headers: world.authHeaders() });
      const executions = ((await gates.json()) as { data: Array<{ adapter_id: string }> }).data;
      expect(executions[0]?.adapter_id).toBe(firstId);
    };

    await trigger();
    await createAdapter(`Additional CI ${randomUUID()}`, second.url);
    await trigger();
    expect(second.recordedRequests().filter(r => r.url.endsWith('/buildWithParameters'))).toHaveLength(0);

    const interactive = await request.post(`/api/projects/${world.projectId}/runs`, {
      headers: world.authHeaders(world.adminToken, world.idempotent()),
      data: { flow_canonical_name: world.flowCanonicalName, feature_request: 'ambiguous interactive',
        publish_mode: 'local', ai_session_mode: 'isolated_attempt_sessions', debug_mode: true },
    });
    expect(interactive.status()).toBe(400);
    expect(await interactive.text()).toContain('EXTERNAL_ADAPTER_CHOICE_REQUIRED');
  } finally {
    await first.stop();
    await second.stop();
  }
});
