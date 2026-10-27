import { randomUUID } from 'node:crypto';
import { expect, test } from '@playwright/test';

import { FakeJenkins } from '../fixtures/fake-jenkins';
import { World } from '../fixtures/api-world';

/**
 * Выбор адаптера внешнего гейта зависит от КОМАНДЫ рана, а не от флоу:
 * один и тот же flow запускается в двух командах — в команде A один
 * ACTIVE-адаптер (AUTO_SINGLE), в команде B три (нужен явный выбор).
 * Отдельные fake-Jenkins на каждый адаптер доказывают, какой именно
 * конфиг получил триггер.
 */

test.describe('external gate adapter selection by team', () => {
  test('команда с 1 конфигом биндится автоматически, команда с 3 требует выбор', async ({ request }) => {
    test.setTimeout(300_000);

    // Четыре изолированных Jenkins: по одному на каждый адаптер
    const fakeA = await FakeJenkins.start({ resultForAttempt: () => 'SUCCESS' });
    const fakeB1 = await FakeJenkins.start({ resultForAttempt: () => 'SUCCESS' });
    const fakeB2 = await FakeJenkins.start({ resultForAttempt: () => 'SUCCESS' });
    const fakeB3 = await FakeJenkins.start({ resultForAttempt: () => 'SUCCESS' });
    const world = new World(request);
    let teamAId = '';
    let teamBId = '';
    let projectAId = '';
    let projectBId = '';
    // Adapter id глобально уникален (не неймспейсится командой) и не удаляется —
    // на долгоживущем стенде суффиксуем раном, чтобы прогон был независим от прошлых.
    const stamp = randomUUID().slice(0, 6);
    const adapterA = `jenkins@team-a-${stamp}`;
    const adapterB1 = `jenkins@team-b-1-${stamp}`;
    const adapterB2 = `jenkins@team-b-2-${stamp}`;
    const adapterB3 = `jenkins@team-b-3-${stamp}`;
    const adapterYaml = (baseUrl: string, jobPath: string): string => [
      'connection:',
      `  baseUrl: ${baseUrl}`,
      '  username: svc-e2e',
      'job:',
      `  path: ${jobPath}`,
    ].join('\n');

    await test.step('Дано: две свежие команды — A (1 адаптер) и B (3 адаптера), общий flow', async () => {
      // Обе команды создаём с нуля: сценарий независим от состояния стенда
      // (прошлые прогоны могли оставить ACTIVE-адаптеры в Default Team)
      const createTeam = async (name: string): Promise<string> => {
        const res = await request.post('/api/admin/teams', {
          headers: world.authHeaders(),
          data: { name },
        });
        expect(res.ok(), await res.text()).toBeTruthy();
        return ((await res.json()) as { data: { id: string } }).data.id;
      };
      teamAId = await createTeam(`Selection Team A ${randomUUID().slice(0, 6)}`);
      teamBId = await createTeam(`Selection Team B ${randomUUID().slice(0, 6)}`);

      // Черновой проект world нужен только как источник фикстурного репозитория.
      // Флоу публикуем: external-gate-preflight (как и model-preflight) работает
      // только с PUBLISHED-флоу — черновик даёт 400 «Flow is not published».
      await world.withProject();
      await world.publishFlow('external-gate');
      const projects = ((await (
        await request.get('/api/projects', { headers: world.authHeaders() })
      ).json()) as { data?: Array<{ id: string; repositories?: Array<{ repo_url: string; default_branch: string }> }> }).data ?? [];
      const scratch = projects.find((p) => p.id === world.projectId);
      expect(scratch).toBeDefined();
      const repo = scratch!.repositories?.[0];

      const createProject = async (teamId: string, label: string): Promise<string> => {
        const res = await request.post('/api/projects', {
          headers: world.authHeaders(),
          data: {
            name: `${label} project ${randomUUID().slice(0, 6)}`,
            scm_provider_id: world.scmProviderId,
            team_id: teamId,
            repositories: [{ alias: 'main', repo_url: repo?.repo_url, default_branch: repo?.default_branch ?? 'main' }],
          },
        });
        expect(res.ok(), await res.text()).toBeTruthy();
        return ((await res.json()) as { data: { id: string } }).data.id;
      };
      projectAId = await createProject(teamAId, 'Team A');
      projectBId = await createProject(teamBId, 'Team B');

      const createAdapter = async (teamId: string, id: string, fake: FakeJenkins, jobPath: string): Promise<void> => {
        const res = await request.post(`/api/teams/${teamId}/external-gates/adapters`, {
          headers: world.authHeaders(),
          data: {
            id,
            providerType: 'jenkins',
            displayName: id,
            configYaml: adapterYaml(fake.url, jobPath),
            secretInput: 'token',
            activate: true,
            // fast-polling для e2e; completion-настройки живут в полях адаптера
            completion_mode: 'polling',
            completion_timeout_seconds: 300,
            poll_interval_seconds: 5,
          },
        });
        expect(res.ok(), `${id}: ${await res.text()}`).toBeTruthy();
      };
      await createAdapter(teamAId, adapterA, fakeA, 'team-a/gate-job');
      await createAdapter(teamBId, adapterB1, fakeB1, 'team-b-one/gate-job');
      await createAdapter(teamBId, adapterB2, fakeB2, 'team-b-two/gate-job');
      await createAdapter(teamBId, adapterB3, fakeB3, 'team-b-three/gate-job');
    });

    await test.step('Команда A: префлайт ok, запуск БЕЗ выбора — автоматический биндинг', async () => {
      const preflight = ((await (
        await request.get(
          `/api/runs/external-gate-preflight?flow_canonical_name=${encodeURIComponent(world.flowCanonicalName!)}&project_id=${projectAId}`,
          { headers: world.authHeaders() },
        )
      ).json()) as { data?: Array<{ node_id: string; status: string; active_adapters: unknown[] }> }).data ?? [];
      expect(preflight).toHaveLength(1);
      expect(preflight[0]!.status).toBe('ok');
      expect(preflight[0]!.active_adapters).toHaveLength(1);

      world.projectId = projectAId;
      await world.launchRun({ flow: world.flowCanonicalName ?? undefined }); // без external_gate_bindings
      await world.waitForStatus('completed', 120_000);

      const gates = ((await (
        await request.get(`/api/runs/${world.runId}/external-gates`, { headers: world.authHeaders() })
      ).json()) as { data?: Array<{ adapter_id: string; route: string | null }> }).data ?? [];
      expect(gates[0]!.adapter_id).toBe(adapterA);
      expect(gates[0]!.route).toBe('on_success');

      // Триггер ушёл только в fake адаптера команды A
      expect(fakeA.recordedRequests().some((r) => r.url.includes('/team-a/job/gate-job/buildWithParameters'))).toBe(true);
      expect(fakeB1.recordedRequests()).toHaveLength(0);
      expect(fakeB2.recordedRequests()).toHaveLength(0);
      expect(fakeB3.recordedRequests()).toHaveLength(0);
    });

    await test.step('Команда B: префлайт choice_required, без выбора — отказ', async () => {
      const preflight = ((await (
        await request.get(
          `/api/runs/external-gate-preflight?flow_canonical_name=${encodeURIComponent(world.flowCanonicalName!)}&project_id=${projectBId}`,
          { headers: world.authHeaders() },
        )
      ).json()) as { data?: Array<{ node_id: string; status: string; active_adapters: Array<{ id: string }> }> }).data ?? [];
      expect(preflight[0]!.status).toBe('choice_required');
      expect(preflight[0]!.active_adapters.map((a) => a.id).sort()).toEqual([
        adapterB1, adapterB2, adapterB3,
      ]);

      const res = await request.post(`/api/projects/${projectBId}/runs`, {
        headers: world.authHeaders(world.adminToken, world.idempotent()),
        data: {
          flow_canonical_name: world.flowCanonicalName,
          feature_request: 'team B without choice',
          publish_mode: 'local',
          ai_session_mode: 'isolated_attempt_sessions',
          debug_mode: true,
        },
      });
      expect(res.status()).toBe(400);
      expect(await res.text()).toContain('EXTERNAL_ADAPTER_CHOICE_REQUIRED');
    });

    await test.step('Команда B: чужой адаптер отклонён, явный выбор jenkins@team-b-2 работает', async () => {
      // Адаптер команды A нельзя выбрать для рана команды B
      const foreign = await request.post(`/api/projects/${projectBId}/runs`, {
        headers: world.authHeaders(world.adminToken, world.idempotent()),
        data: {
          flow_canonical_name: world.flowCanonicalName,
          feature_request: 'foreign adapter',
          publish_mode: 'local',
          ai_session_mode: 'isolated_attempt_sessions',
          debug_mode: true,
          external_gate_bindings: { 'e2e-gate': adapterA },
        },
      });
      expect(foreign.status()).toBe(400);
      expect(await foreign.text()).toContain('belongs to another team');

      world.projectId = projectBId;
      await world.launchRun({
        flow: world.flowCanonicalName ?? undefined,
        externalGateBindings: { 'e2e-gate': adapterB2 },
      });
      await world.waitForStatus('completed', 120_000);

      const gates = ((await (
        await request.get(`/api/runs/${world.runId}/external-gates`, { headers: world.authHeaders() })
      ).json()) as { data?: Array<{ adapter_id: string; route: string | null }> }).data ?? [];
      expect(gates[0]!.adapter_id).toBe(adapterB2);
      expect(gates[0]!.route).toBe('on_success');

      // Триггер получил ВЫБРАННЫЙ fake (b-2) с его job-путём; остальные молчат
      const b2Triggers = fakeB2.recordedRequests().filter((r) => r.url.endsWith('/buildWithParameters'));
      expect(b2Triggers).toHaveLength(1);
      expect(b2Triggers[0]!.url).toContain('/team-b-two/job/gate-job/buildWithParameters');
      expect(fakeB1.recordedRequests()).toHaveLength(0);
      expect(fakeB3.recordedRequests()).toHaveLength(0);
      // И повторно адаптер команды A не дёргался
      const aTriggers = fakeA.recordedRequests().filter((r) => r.url.endsWith('/buildWithParameters'));
      expect(aTriggers).toHaveLength(1); // только запуск команды A
    });

    await [fakeA, fakeB1, fakeB2, fakeB3].reduce(async (p, f) => { await p; await f.stop(); }, Promise.resolve());
  });
});
