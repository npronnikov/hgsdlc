import { test, expect } from '@playwright/test';
import { World } from '../fixtures/api-world';
import { ArtifactsPage } from '../pages/ArtifactsPage';
import { GateInputPage } from '../pages/GateInputPage';
import { TESTIDS } from '../../../frontend/src/shared/testids/testids';

test('run-artifacts: артефакт опросника сохранён на ране, его контент читается и виден на странице Artifacts', async ({ page, request }) => {
  const world = new World(request);
  const artifacts = new ArtifactsPage(page);
  const gateInput = new GateInputPage(page);
  const SUMMARY = 'artifacts e2e';

  const { gateId, initialVersion, sourceId, sourceContent, checkoutContent } = await test.step('Дано: ран smoke-flow с исходным опросником', async () => {
    const gateId = await world.launchSmokeRun();
    const versions = await world.listArtifacts();
    const questionnaire = versions.find((artifact) =>
      artifact.artifact_key === 'questionnaire' && artifact.kind === 'human_input');
    const source = versions.find((artifact) =>
      artifact.artifact_key === 'questionnaire' && artifact.node_id === 'command-seed-changes');
    expect(questionnaire?.version_no).toBeDefined();
    expect(source?.artifact_version_id).toBeDefined();
    const sourceId = source!.artifact_version_id!;
    const sourceContent = await world.artifactContent(sourceId);
    expect(JSON.parse(sourceContent).kind).toBe('human-form');
    const checkoutContent = (await world.runFile('main/input/questionnaire.json')).content;
    expect(checkoutContent).toContain('Checkout-only summary');
    expect(checkoutContent).toContain('checkout draft');
    expect(sourceContent).not.toContain('Checkout-only summary');

    await gateInput.open(world.runId!, gateId);
    await gateInput.waitForForm();
    await expect(page.getByText('Change summary', { exact: true })).toBeVisible();
    await expect(page.getByTestId(TESTIDS.humanInput.input('summary'))).toHaveValue('');
    return { gateId, initialVersion: questionnaire!.version_no!, sourceId, sourceContent, checkoutContent };
  });

  await test.step('Когда: пустой обязательный файл отклонён Worker', async () => {
    // API отправляет файл, который UI не позволил бы сабмитить. Это проверяет
    // восстановление исходной формы именно после серверной валидации.
    const gate = (await world.getRun()).current_gate!;
    const response = await request.post(`/api/gates/${gateId}/submit-input`, {
      headers: world.authHeaders(world.adminToken, world.idempotent()),
      data: {
        expected_gate_version: gate.resource_version,
        comment: 'Reject blank questionnaire',
        artifacts: [{
          artifact_key: 'questionnaire',
          path: 'input/questionnaire.json',
          scope: 'run',
          content_base64: Buffer.from(' ', 'utf8').toString('base64'),
        }],
      },
    });
    expect(response.status(), await response.text()).toBe(202);
    await expect.poll(async () => {
      const run = await world.getRun();
      return [run.status, run.current_gate?.gate_id, run.current_gate?.status];
    }, { timeout: 30000 }).toEqual(['waiting_gate', gateId, 'failed_validation']);
  });

  await test.step('И: после повторного открытия оператор видит исходные вопросы и заполняет форму заново', async () => {
    await gateInput.open(world.runId!, gateId);
    await page.reload();
    await gateInput.waitForForm();
    await expect(page.getByText('Change summary', { exact: true })).toBeVisible();
    await expect(page.getByTestId(TESTIDS.humanInput.input('summary'))).toHaveValue('');
    await expect(page.getByTestId(TESTIDS.humanInput.group('risk')).locator('input:checked')).toHaveCount(0);
    await gateInput.fillForm({ summary: SUMMARY, risk: 'low', areas: ['backend', 'docs'], reviewer: 'admin' });
    await gateInput.submit();
    await world.waitForGate('human_approval');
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

  await test.step('И: артефакт содержит только вопросы и ответы, исходные файлы сохранены', async () => {
    const content = await world.artifactContent(versionId!);
    expect(JSON.parse(content)).toEqual([
      { question: 'Change summary', answer: SUMMARY },
      { question: 'Risk level', answer: 'low' },
      { question: 'Affected areas', answer: ['backend', 'docs'] },
      { question: 'Reviewer', answer: 'admin' },
    ]);
    expect(await world.artifactContent(sourceId)).toBe(sourceContent);
    expect((await world.runFile('main/input/questionnaire.json')).content).toBe(checkoutContent);
  });

  await test.step('И: страница Artifacts рендерит артефакт опросника', async () => {
    await artifacts.open(world.runId!);
    await expect
      .poll(async () => artifacts.item('questionnaire').count(), { timeout: 15000 })
      .toBeGreaterThanOrEqual(1);
  });
});
