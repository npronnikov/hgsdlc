import { expect, test } from '@playwright/test';
import { PERMISSION_KEYS } from '../../../frontend/src/shared/auth/types';
import { chooseAntSelectOption } from '../lib/antd';

const runId = '12345678-0000-4000-8000-000000000001';
const benchmarkId = 'abcdef12-0000-4000-8000-000000000001';
const project = { id: 'project', name: 'Benchmark project', status: 'active' };
const reference = { completeness: 90, correctness: 90, test_coverage: 90, critical_vulnerabilities: 0, critical_errors: 0 };

for (const scenario of ['recommended', 'notRecommended', 'tie', 'partial', 'stale'] as const) {
  test(`records a single user decision for ${scenario} results`, async ({ page }) => {
    const systemRecommends = scenario === 'recommended';
    const challenger = { ...reference, completeness: scenario === 'tie' ? 90 : 95,
      verdict: scenario === 'notRecommended' || scenario === 'stale' ? 'FAIL' : 'PASS', summary: '', findings: [] };
    const cases = [{ id: 'case-1', ordinal: 1, sourceRunUuid: 'source-run', candidateRunUuid: 'candidate-run',
      sourceRunAvailable: true, candidateRunAvailable: true, featureRequest: 'Fix access control',
      status: 'EVALUATED', candidateStatus: 'FINISHED', candidateNodeId: null, judgeStatus: 'VALID',
      availabilityStatus: 'HEALTHY', healthReason: null, healthCheckedAt: '2026-11-11T09:00:00Z',
      errorCode: null, errorMessage: null }];
    if (scenario === 'partial') cases.push({ ...cases[0]!, id: 'case-2', ordinal: 2,
      status: 'JUDGE_FAILED', judgeStatus: 'INVALID' });
    const report = {
      run: { id: runId, benchmarkId, benchmarkVersion: 0, projectId: project.id, basketId: 'basket',
        referenceFlow: 'reference@1', challengerFlow: 'candidate@2', comparisonMode: 'OTHER_FLOW',
        gateMode: 'AUTOMATIC', status: 'COMPLETED', configHash: 'hash', resourceVersion: 1,
        createdAt: '2026-11-11T09:00:00Z', startedAt: '2026-11-11T09:01:00Z', finishedAt: '2026-11-11T09:30:00Z',
        env: {}, envKeys: [], repositoryAliases: [], externalGateBindings: {}, cases },
      summary: { total_cases: cases.length, comparable_cases: 1, coverage: 1 / cases.length, schema_hash: 'schema', evaluation_ids: ['evaluation-1'],
        excluded_cases: [], reference, challenger: { ...challenger, pass: challenger.verdict === 'PASS' ? 1 : 0,
          fail: challenger.verdict === 'FAIL' ? 1 : 0 } },
      recommendation: { id: 'recommendation-1', snapshotId: 'snapshot',
        flow: scenario === 'tie' || scenario === 'partial' ? null
          : systemRecommends || scenario === 'stale' ? 'candidate@2' : 'reference@1',
        reason: 'System recommendation', createdAt: '2026-11-11T09:30:00Z' },
      decisions: [] as Array<Record<string, unknown>>,
      evaluations: [{ id: 'evaluation-1', caseId: 'case-1', attempt: 1, status: 'VALID', schemaHash: 'schema',
        reference, challenger, errors: [], createdAt: '2026-11-11T09:30:00Z' }], judge: null,
    };
    let submissions = 0;
    await page.addInitScript(() => {
      localStorage.setItem('authToken', 'benchmark-ui-test');
      localStorage.setItem('hg-i18n-lang', 'ru');
    });
    await page.route(/^http:\/\/127\.0\.0\.1:15173\/api\//, async route => {
      const endpoint = new URL(route.request().url()).pathname.replace('/api', '');
      let data: unknown = [];
      if (endpoint === '/auth/me') data = { username: 'reviewer', roles: ['ADMIN'],
        permissions: Object.fromEntries(PERMISSION_KEYS.map(key => [key, true])) };
      else if (endpoint === '/projects') data = [project];
      else if (endpoint === '/benchmark/benchmarks/registry') data = {
        projects: [project],
        benchmarks: [{
          id: benchmarkId, projectId: project.id, updatedAt: report.run.finishedAt,
          referenceFlow: report.run.referenceFlow, challengerFlow: report.run.challengerFlow,
          gateMode: report.run.gateMode, basketCaseCount: cases.length, runCount: 1,
          completedRunCount: 1, runCaseCount: cases.length, assistanceRequiredRunCount: 0,
          latestHealthCheck: null, lastRunStatus: report.run.status, hasRunningRun: false,
        }],
      };
      else if (endpoint.endsWith('/report')) data = report;
      else if (endpoint.endsWith('/decisions')) {
        submissions++;
        const body = route.request().postDataJSON();
        expect(body.decision).toBe(systemRecommends ? 'NOT_RECOMMEND' : 'RECOMMEND');
        data = { id: 'decision-1', ...body, actor: 'reviewer', at: '2026-11-11T10:00:00Z', recommendedFlow: report.recommendation.flow };
        report.decisions = [data as Record<string, unknown>];
      }
      await route.fulfill({ json: { status: 'ok', data } });
    });

    await page.goto('/#/benchmark');
    for (const name of ['Бенчмарк', 'Эталон → кандидат', 'Количество кейсов', 'Режим согласования',
      'Количество прогонов', 'Статус последнего прогона']) {
      await expect(page.getByRole('columnheader', { name, exact: true })).toBeVisible();
    }
    await page.screenshot({ path: test.info().outputPath('benchmark-registry.png'), fullPage: true, animations: 'disabled' });
    await page.goto(`/#/benchmark/runs/${runId}`);
    const card = page.locator('.bm-recommendation');
    await expect(card.getByText('Ожидается решение пользователя', { exact: true })).toBeVisible();
    await page.screenshot({ path: test.info().outputPath('benchmark-awaiting-decision.png'), fullPage: true, animations: 'disabled' });
    if (scenario === 'tie' || scenario === 'partial') {
      await card.getByRole('button', { name: 'Решение пользователя', exact: true }).click();
    } else {
      await page.getByRole('button', { name: 'Действия', exact: true }).click();
      await page.getByRole('menuitem', { name: 'Решение пользователя', exact: true }).click();
    }
    const dialog = page.getByRole('dialog');
    await expect(dialog).toContainText('Решение можно принять только один раз');
    await expect(dialog.locator('.ant-select-selection-item')).toHaveText(
      systemRecommends ? 'Кандидат рекомендован' : 'Кандидат не рекомендован');
    const result = systemRecommends ? 'Кандидат не рекомендован' : 'Кандидат рекомендован';
    await chooseAntSelectOption(page, dialog.locator('.ant-select'), result);
    await dialog.getByPlaceholder('Комментарий', { exact: true }).fill('Решение после проверки результатов');
    await dialog.getByRole('button', { name: 'Записать решение', exact: true }).click();
    await expect(dialog).toHaveCount(0);
    await expect(card.locator('.bm-user-decision')).toContainText(result);
    await expect(card.locator('.bm-user-decision')).toContainText('reviewer');
    await expect(card.locator('.bm-user-decision')).toContainText('Решение после проверки результатов');
    await expect(card.getByText('Ожидается решение пользователя')).toHaveCount(0);
    await expect(card.getByRole('button', { name: 'Решение пользователя' })).toHaveCount(0);
    await expect(page.getByText('История решений')).toHaveCount(0);
    await page.getByRole('button', { name: 'Действия', exact: true }).click();
    await expect(page.getByRole('menuitem', { name: 'Решение пользователя', exact: true })).toHaveCount(0);
    await page.keyboard.press('Escape');
    await page.screenshot({ path: test.info().outputPath('benchmark-user-decision.png'), fullPage: true, animations: 'disabled' });
    // A later recommendation must not reinterpret the saved user's decision.
    report.recommendation = { ...report.recommendation, id: 'recommendation-2',
      flow: systemRecommends ? 'reference@1' : 'candidate@2' };
    await page.reload();
    await expect(card.locator('.bm-user-decision')).toContainText(result);
    expect(submissions).toBe(1);
  });
}
