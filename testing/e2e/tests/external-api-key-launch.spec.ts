import { expect, test } from '@playwright/test';
import { randomUUID } from 'node:crypto';
import { World } from '../fixtures/api-world';

for (const type of ['SYSTEM', 'USER'] as const) {
  test(`external-api-key-launch ${type}: внешний запуск по ApiKey создаёт ран на разрешённом проекте и 403 на чужом`, async ({ request }) => {
    const world = new World(request);
    let projectA = '';
    let projectB = '';
    let plaintext = '';

    await test.step('Дано: два проекта, опубликованный smoke-flow и API-ключ, scoped на проект A', async () => {
      await world.publishFlow('smoke');
      await world.withProject({ name: `ext-key-A-${Date.now().toString(36)}` });
      projectA = world.projectId!;
      await world.withProject({ name: `ext-key-B-${Date.now().toString(36)}` });
      projectB = world.projectId!;
      const actorUserId = type === 'USER' ? (await world.listUsers()).find(user => user.username === 'admin')?.id : undefined;
      if (type === 'USER') expect(typeof actorUserId).toBe('string');
      const apiKey = await world.createApiKey({
        name: `e2e-ext-${Date.now().toString(36)}`,
        projectIds: [projectA],
        actorUserId: typeof actorUserId === 'string' ? actorUserId : undefined,
      });
      plaintext = apiKey.api_key;
      expect(plaintext).toBeTruthy();
    });

    await test.step('Когда: внешний запуск на разрешённом проекте A (Authorization: ApiKey)', async () => {
      const res = await request.post('/api/external/v1/runs/launch', {
        headers: { Authorization: `ApiKey ${plaintext}`, 'Content-Type': 'application/json', 'Idempotency-Key': randomUUID() },
        data: {
          project_id: projectA,
          flow_canonical_name: world.flowCanonicalName,
          feature_request: 'external launch e2e',
        },
      });
      expect(res.status()).toBe(201);
      const body = await res.json();
      world.runId = body?.data?.run_id ?? body?.run_id;
      world.projectId = projectA;
      expect(world.runId).toBeTruthy();
    });

    await test.step('Тогда: ран доходит до первого гейта (ключ авторизует выполнение)', async () => {
      await world.waitForFirstGate();
    });

    await test.step('А внешний запуск на чужом проекте B тем же ключом → 403', async () => {
      const res = await request.post('/api/external/v1/runs/launch', {
        headers: { Authorization: `ApiKey ${plaintext}`, 'Content-Type': 'application/json', 'Idempotency-Key': randomUUID() },
        data: {
          project_id: projectB,
          flow_canonical_name: world.flowCanonicalName,
          feature_request: 'external launch forbidden',
        },
      });
      expect(res.status()).toBe(403);
    });
  });
}
