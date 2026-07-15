import { test } from '@playwright/test';
import { World } from '../fixtures/api-world';

test('ai-stub-agent @fast: ран с ai-нодой выполняется стаб claude-агентом и доходит до terminal', async ({ request }) => {
  const world = new World(request);

  await test.step('Дано: проект и flow с ai-нодой (стаб claude активен через профиль e2e)', async () => {
    await world.withProject();
    await world.importFlow('ai-stub');
  });

  await test.step('Когда: оператор запускает ран', async () => {
    await world.launchRun();
  });

  await test.step('Тогда: ран завершается — ai-нода отработала стаб-агентом', async () => {
    await world.waitForStatus('completed', 60000);
  });
});
