import http from 'node:http';
import { AddressInfo } from 'node:net';
import { randomUUID } from 'node:crypto';
import { test, expect } from '@playwright/test';
import { World } from '../fixtures/api-world';

/**
 * Внешний гейт на fake-Jenkins: локальный HTTP-сервер отвечает на trigger,
 * queue/build поллинг и evidence-запросы. Проверяются polling-режим,
 * late binding, redaction секрета в журнале exchange и маршруты
 * on_success / on_rework (полный цикл возврата к ai-узлу).
 */

import { FakeJenkins } from '../fixtures/fake-jenkins';

test.describe('external gate (jenkins provider, polling mode)', () => {
  test('green build: ран проходит гейт по on_success и завершается', async ({ request }) => {
    test.setTimeout(240_000);
    const jenkins = await FakeJenkins.start({ resultForAttempt: () => 'SUCCESS' });
    const world = new World(request);
    const stamp = randomUUID().slice(0, 8);
    let adapterId = '';

    await test.step('Дано: fake Jenkins, адаптер и опубликованный flow с external_gate', async () => {
      await world.withProject();
      const configYaml = [
        'connection:',
        `  baseUrl: ${jenkins.url}`,
        '  username: svc-e2e',
        'job:',
        '  path: e2e/gate-job',
        '  parameters:',
        '    ENVIRONMENT: e2e',
      ].join('\n');
      const res = await request.post(`/api/projects/${world.projectId}/external-gates/adapters`, {
        headers: world.authHeaders(),
        data: {
          providerType: 'jenkins',
          displayName: `E2E Fake Jenkins ${stamp}`,
          configYaml,
          secretInput: 'fake-jenkins-token',
          activate: true,
          // completion-параметры — поля адаптера (БД), не YAML: fast-polling для e2e
          completion_mode: 'polling',
          completion_timeout_seconds: 300,
          poll_interval_seconds: 5,
        },
      });
      expect(res.ok(), `adapter create: ${await res.text()}`).toBeTruthy();
      adapterId = ((await res.json()) as { data: { id: string } }).data.id;
      await world.importFlow('external-gate');
    });

    await test.step('Когда: ран запущен и fake Jenkins отвечает SUCCESS', async () => {
      await world.launchRun({
        flow: world.flowCanonicalName ?? undefined,
        externalGateBindings: { 'e2e-gate': adapterId },
      });
    });

    await test.step('Тогда: ран completed, гейт resolved по on_success, секрет redacted', async () => {
      await world.waitForStatus('completed', 90_000);

      const gates = await (async () => {
        const res = await request.get(`/api/runs/${world.runId}/external-gates`, {
          headers: world.authHeaders(),
        });
        const payload = (await res.json()) as { data?: Array<{
          id: string; status: string; route: string | null; node_id: string; poll_count: number;
        }> };
        return payload.data ?? [];
      })();
      expect(gates).toHaveLength(1);
      expect(gates[0]!.status).toBe('resolved');
      expect(gates[0]!.route).toBe('on_success');

      const exchanges = await (async () => {
        const res = await request.get(
          `/api/external-gates/executions/${gates[0]!.id}/exchanges`,
          { headers: world.authHeaders() },
        );
        const payload = (await res.json()) as { data?: Array<{
          exchange_type: string; request_headers_json: string | null;
          request_body: string | null; direction: string;
        }> };
        return payload.data ?? [];
      })();
      const trigger = exchanges.find((e) => e.exchange_type === 'TRIGGER');
      expect(trigger, 'trigger exchange journalized').toBeTruthy();
      // Секрет и токен не попадают в журнал; контекст рана передаётся в параметрах
      expect(trigger!.request_headers_json).toContain('<redacted>');
      expect(trigger!.request_body).not.toContain('fake-jenkins-token');
      expect(trigger!.request_body).toContain('HGSDLC_RUN_BRANCH=');
      expect(trigger!.request_body).toContain('HGSDLC_RUN_ID=');
      // Polling-цепочка зафиксирована: queue → build → terminal
      expect(exchanges.some((e) => e.exchange_type === 'QUEUE_POLL')).toBeTruthy();
      expect(exchanges.some((e) => e.exchange_type === 'BUILD_POLL')).toBeTruthy();

      // Fake Jenkins видел trigger с Basic-авторизацией и контекстом рана
      const seen = jenkins.recordedRequests();
      const triggerSeen = seen.find((r) => r.url.endsWith('/buildWithParameters'));
      expect(triggerSeen?.auth).toContain('Basic ');
      expect(triggerSeen?.body).toContain('HGSDLC_RUN_BRANCH=');
      expect(seen.some((r) => r.url.includes('/api/json'))).toBeTruthy();
    });

    await jenkins.stop();
  });

  test('approval gate then external gate: апрув передаёт ран внешней проверке', async ({ request }) => {
    test.setTimeout(240_000);
    const jenkins = await FakeJenkins.start({ resultForAttempt: () => 'SUCCESS' });
    const world = new World(request);
    const stamp = randomUUID().slice(0, 8);
    let adapterId = '';

    await test.step('Дано: fake Jenkins и flow кодинг → human_approval → external_gate', async () => {
      await world.withProject();
      const configYaml = [
        'connection:',
        `  baseUrl: ${jenkins.url}`,
        '  username: svc-e2e',
        'job:',
        '  path: e2e/gate-job',
      ].join('\n');
      const res = await request.post(`/api/projects/${world.projectId}/external-gates/adapters`, {
        headers: world.authHeaders(),
        data: {
          providerType: 'jenkins',
          displayName: `E2E Approval Then CI ${stamp}`,
          configYaml,
          secretInput: 'fake-jenkins-token',
          activate: true,
          // completion-параметры — поля адаптера (БД), не YAML: fast-polling для e2e
          completion_mode: 'polling',
          completion_timeout_seconds: 300,
          poll_interval_seconds: 5,
        },
      });
      expect(res.ok(), `adapter create: ${await res.text()}`).toBeTruthy();
      adapterId = ((await res.json()) as { data: { id: string } }).data.id;
      await world.importFlow('gate-then-external');
    });

    let gateId = '';
    await test.step('Когда: ран ждёт human_approval — до апрува Jenkins не дёргается', async () => {
      await world.launchRun({
        flow: world.flowCanonicalName ?? undefined,
        externalGateBindings: { 'e2e-gate': adapterId },
      });
      gateId = await world.waitForGate('human_approval');
      expect(gateId).not.toBe('');
      // Внешняя система ещё не вызвана: гейт-нодa не исполнялась
      expect(jenkins.recordedRequests().some((r) => r.url.endsWith('/buildWithParameters'))).toBe(false);
    });

    await test.step('И: оператор апрувит гейт', async () => {
      await world.approve('approved: proceed to CI');
    });

    await test.step('Тогда: ран проходит внешний гейт и завершается, Jenkins вызван после апрува', async () => {
      await world.waitForStatus('completed', 120_000);

      // Апрув зафиксирован аудитом рана
      const audit = await request.get(`/api/runs/${world.runId}/audit`, { headers: world.authHeaders() });
      const auditEvents = ((await audit.json()) as { data?: Array<{ event_type?: string }> }).data ?? [];
      expect(auditEvents.some((event) => event.event_type === 'gate_approved')).toBeTruthy();
      expect(auditEvents.some((event) => event.event_type === 'external_gate_resolved')).toBeTruthy();

      // Внешний гейт исполнен и разрешён успехом
      const gates = await (async () => {
        const res = await request.get(`/api/runs/${world.runId}/external-gates`, {
          headers: world.authHeaders(),
        });
        return ((await res.json()) as { data?: Array<{ status: string; route: string | null }> }).data ?? [];
      })();
      expect(gates).toHaveLength(1);
      expect(gates[0]!.status).toBe('resolved');
      expect(gates[0]!.route).toBe('on_success');

      // Триггер пришёл в fake Jenkins уже после апрува
      const seen = jenkins.recordedRequests();
      const trigger = seen.find((r) => r.url.endsWith('/buildWithParameters'));
      expect(trigger).toBeTruthy();
      expect(trigger!.auth).toContain('Basic ');
    });

    await jenkins.stop();
  });

  test('red build: гейт возвращает ран к кодингу по on_rework, вторая попытка зелёная', async ({ request }) => {
    test.setTimeout(300_000);
    const results = ['FAILURE', 'SUCCESS'] as const;
    const jenkins = await FakeJenkins.start({
      resultForAttempt: (attempt) => results[Math.min(attempt - 1, results.length - 1)]!,
    });
    const world = new World(request);
    const stamp = randomUUID().slice(0, 8);
    let adapterId = '';

    await test.step('Дано: fake Jenkins с FAILURE→SUCCESS и адаптер', async () => {
      await world.withProject();
      const configYaml = [
        'connection:',
        `  baseUrl: ${jenkins.url}`,
        '  username: svc-e2e',
        'job:',
        '  path: e2e/gate-job',
      ].join('\n');
      const res = await request.post(`/api/projects/${world.projectId}/external-gates/adapters`, {
        headers: world.authHeaders(),
        data: {
          providerType: 'jenkins',
          displayName: `E2E Fake Jenkins Red ${stamp}`,
          configYaml,
          secretInput: 'fake-jenkins-token',
          activate: true,
          // completion-параметры — поля адаптера (БД), не YAML: fast-polling для e2e
          completion_mode: 'polling',
          completion_timeout_seconds: 300,
          poll_interval_seconds: 5,
        },
      });
      expect(res.ok(), `adapter create: ${await res.text()}`).toBeTruthy();
      adapterId = ((await res.json()) as { data: { id: string } }).data.id;
      await world.importFlow('external-gate');
    });

    await test.step('Когда: ран запущен — первая проверка красная, вторая зелёная', async () => {
      await world.launchRun({
        flow: world.flowCanonicalName ?? undefined,
        externalGateBindings: { 'e2e-gate': adapterId },
      });
    });

    await test.step('Тогда: ран completed после цикла rework, обе попытки в журнале', async () => {
      await world.waitForStatus('completed', 150_000);

      const gates = await (async () => {
        const res = await request.get(`/api/runs/${world.runId}/external-gates`, {
          headers: world.authHeaders(),
        });
        const payload = (await res.json()) as { data?: Array<{ id: string; status: string; route: string | null }> };
        return payload.data ?? [];
      })();
      expect(gates).toHaveLength(2);
      expect(gates.some((g) => g.route === 'on_rework')).toBeTruthy();
      expect(gates.some((g) => g.route === 'on_success')).toBeTruthy();

      // У красной попытки собран evidence и reason содержит console-выдержку
      const reworkGate = gates.find((g) => g.route === 'on_rework')!;
      const exchanges = await (async () => {
        const res = await request.get(
          `/api/external-gates/executions/${reworkGate.id}/exchanges`,
          { headers: world.authHeaders() },
        );
        const payload = (await res.json()) as { data?: Array<{ exchange_type: string }> };
        return payload.data ?? [];
      })();
      expect(exchanges.some((e) => e.exchange_type === 'EVIDENCE_CONSOLE')).toBeTruthy();

      const run = await world.getRun();
      expect(run.status).toBe('completed');
    });

    await jenkins.stop();
  });
});
