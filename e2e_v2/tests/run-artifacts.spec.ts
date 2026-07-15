import { test, expect } from '@playwright/test';
import { World } from '../fixtures/api-world';
import { ArtifactsPage } from '../pages/ArtifactsPage';

test('run-artifacts @fast: артефакты рана видны на странице Artifacts', async ({ page, request }) => {
  const world = new World(request);
  const artifacts = new ArtifactsPage(page);

  await test.step('Дано: ран smoke-flow с сабмитнутым опросником', async () => {
    await world.launchSmokeRun();
    await world.submitHumanInput({ summary: 'artifacts e2e', risk: 'low' });
  });

  await test.step('Тогда: артефакт опросника сохранён на ране', async () => {
    await expect
      .poll(async () => (await world.listArtifacts()).some((a) => a.artifact_key === 'questionnaire'), { timeout: 15000 })
      .toBe(true);
  });

  await test.step('И: страница Artifacts рендерит артефакт опросника', async () => {
    await artifacts.open(world.runId!);
    await expect
      .poll(async () => artifacts.item('questionnaire').count(), { timeout: 15000 })
      .toBeGreaterThanOrEqual(1);
  });
});
