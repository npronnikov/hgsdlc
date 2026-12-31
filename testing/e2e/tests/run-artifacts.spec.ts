import { test, expect } from '@playwright/test';
import { readFile } from 'node:fs/promises';
import { RunConsolePage } from '../pages/RunConsolePage';
import { World } from '../fixtures/api-world';
import { ArtifactsPage } from '../pages/ArtifactsPage';
import { GateInputPage } from '../pages/GateInputPage';
import { TESTIDS } from '../../../frontend/src/shared/testids/testids';

test('run-artifacts: артефакт опросника сохранён на ране, его контент читается и виден на странице Artifacts', async ({ page, request }) => {
  // Exercise the bounded Blob fallback without opening a native system file picker.
  await page.addInitScript(() => {
    Object.defineProperty(window, 'showSaveFilePicker', { value: undefined, configurable: true });
  });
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

  const previousDownloadPath = await test.step('Скачивание из открытого гейта сохраняет точные байты производителя', async () => {
    await page.setViewportSize({ width: 1440, height: 900 });
    const opening = (await world.getRun()).current_gate!;
    await new RunConsolePage(page).openAtGate(world.runId!);
    await page.locator('.run-console-debug-exec-item').filter({ hasText: 'command-seed-changes' }).click();
    const info = page.getByTestId('run-panel-bottom');
    await info.getByRole('tab', { name: /^(Artifacts|Артефакты)$/ }).click();
    await info.getByRole('row').filter({ hasText: 'input/questionnaire.json' }).click();
    const button = info.getByTestId('run-artifact-download');
    await expect(button).toBeVisible();
    await page.setViewportSize({ width: 900, height: 900 });
    // At 900 px the Run Console stacks the graph and panels in a vertical scroller.
    await button.scrollIntoViewIfNeeded();
    await expect(button).toBeInViewport();
    await button.focus();
    await expect(button).toBeFocused();
    const path = `/api/gates/${gateId}/artifacts/${sourceId}/download?expected_gate_version=${opening.resource_version}`;
    const requestStarted = page.waitForRequest((req) => new URL(req.url()).pathname === path.split('?')[0]);
    const downloadStarted = page.waitForEvent('download');
    await button.press('Enter');
    const [download, transfer] = await Promise.all([downloadStarted, requestStarted]);
    expect(transfer.method()).toBe('GET');
    expect(new URL(transfer.url()).search).toBe(new URL(path, page.url()).search);
    expect(download.suggestedFilename()).toBe('questionnaire.json');
    expect(await download.failure()).toBeNull();
    const saved = await download.path();
    if (!saved) throw new Error('No local download');
    expect(await readFile(saved)).toEqual(Buffer.from(sourceContent, 'utf8'));
    await download.delete();
    return path;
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
    const stale = await request.get(previousDownloadPath, { headers: world.authHeaders() });
    expect(stale.status()).toBe(409);
    expect(stale.headers()['content-disposition']).toBeUndefined();
    expect((await stale.json()).error.code).toBe('GATE_VERSION_CONFLICT');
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
