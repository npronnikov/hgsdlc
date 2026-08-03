import { test, expect } from '@playwright/test';
import { World } from '../fixtures/api-world';
import { ArtifactsPage } from '../pages/ArtifactsPage';

test('run-artifacts: артефакт опросника сохранён на ране, его контент читается и виден на странице Artifacts', async ({ page, request }) => {
  const world = new World(request);
  const artifacts = new ArtifactsPage(page);
  const SUMMARY = 'artifacts e2e';

  await test.step('Дано: ран smoke-flow с сабмитнутым опросником', async () => {
    await world.launchSmokeRun();
    await world.submitHumanInput({ summary: SUMMARY, risk: 'low' });
  });

  let versionId: string | undefined;
  await test.step('Тогда: артефакт опросника сохранён на ране', async () => {
    await expect
      .poll(async () => (await world.listArtifacts()).find((a) => a.artifact_key === 'questionnaire'), { timeout: 15000 })
      .toBeTruthy();
    versionId = (await world.listArtifacts()).find((a) => a.artifact_key === 'questionnaire')?.artifact_version_id;
  });

  await test.step('И: контент артефакта читается и содержит сабмитнутый summary', async () => {
    const content = await world.artifactContent(versionId!);
    expect(content).toContain(SUMMARY);
  });

  await test.step('И: страница Artifacts рендерит артефакт опросника', async () => {
    await artifacts.open(world.runId!);
    await expect
      .poll(async () => artifacts.item('questionnaire').count(), { timeout: 15000 })
      .toBeGreaterThanOrEqual(1);
  });
});
