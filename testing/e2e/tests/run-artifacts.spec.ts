import { test, expect } from '@playwright/test';
import { World } from '../fixtures/api-world';
import { ArtifactsPage } from '../pages/ArtifactsPage';

test('run-artifacts: артефакт опросника сохранён на ране, его контент читается и виден на странице Artifacts', async ({ page, request }) => {
  const world = new World(request);
  const artifacts = new ArtifactsPage(page);
  const SUMMARY = 'artifacts e2e';

  const initialVersion = await test.step('Дано: ран smoke-flow с сабмитнутым опросником', async () => {
    await world.launchSmokeRun();
    const questionnaire = (await world.listArtifacts()).find((artifact) =>
      artifact.artifact_key === 'questionnaire' && artifact.kind === 'human_input');
    expect(questionnaire?.version_no).toBeDefined();
    await world.submitHumanInput({ summary: SUMMARY, risk: 'low' });
    return questionnaire!.version_no!;
  });

  let versionId: string | undefined;
  await test.step('Тогда: артефакт опросника сохранён на ране', async () => {
    await expect
      .poll(async () => {
        versionId = (await world.listArtifacts()).find((artifact) => artifact.artifact_key === 'questionnaire'
          && artifact.kind === 'human_input' && (artifact.version_no ?? 0) > initialVersion)?.artifact_version_id;
        return versionId;
      }, { timeout: 15000 })
      .toBeTruthy();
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
