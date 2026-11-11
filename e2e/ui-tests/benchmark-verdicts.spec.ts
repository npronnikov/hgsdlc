import { expect, test } from '@playwright/test';
import { PERMISSION_KEYS } from '../../frontend/src/shared/auth/types';

test('shows system recommendations and final user decisions in recent benchmark runs', async ({ page }) => {
  await page.setViewportSize({ width: 1440, height: 1200 });
  const benchmarkId = 'abcdef12-0000-4000-8000-000000000001';
  const project = { id: 'project', name: 'Benchmark project', status: 'active' };
  const scenarios = [
    { systemRecommendation: 'RECOMMEND', userDecision: null, label: 'Кандидат рекомендован' },
    { systemRecommendation: 'NOT_RECOMMEND', userDecision: null, label: 'Кандидат не рекомендован' },
    { systemRecommendation: 'NOT_RECOMMEND', userDecision: 'RECOMMEND', label: 'Кандидат рекомендован' },
    { systemRecommendation: 'RECOMMEND', userDecision: 'NOT_RECOMMEND', label: 'Кандидат не рекомендован' },
    { systemRecommendation: 'INCONCLUSIVE', userDecision: null, label: 'Нет однозначной рекомендации' },
    { systemRecommendation: null, userDecision: null, label: '—' },
  ];
  const runs = scenarios.map((_, i) => ({ id: `1234567${i}-0000-4000-8000-000000000001`, benchmarkId,
    benchmarkVersion: i, createdAt: '2026-11-12T09:00:00Z', status: 'COMPLETED', cases: [] }));
  const benchmark = { id: benchmarkId, projectId: project.id, runs,
    basket: { id: 'basket', referenceFlow: 'reference@1', cases: [] }, envKeys: [],
    config: { challengerFlow: 'candidate@2', gateMode: 'AUTOMATIC', judgeName: 'Judge', judgeModel: 'model', skills: [], subagents: [] },
    runVerdicts: Object.fromEntries(runs.map((run, i) => [run.id, scenarios[i]])) };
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
    else if (endpoint === `/benchmark/v3/benchmarks/${benchmarkId}`) data = benchmark;
    await route.fulfill({ json: { status: 'ok', data } });
  });
  await page.goto(`/#/benchmark/${benchmarkId}`);
  await expect(page.getByRole('columnheader', { name: 'Вердикт', exact: true })).toBeVisible();
  for (const [i, scenario] of scenarios.entries()) {
    const row = page.getByRole('row').filter({ has: page.getByRole('link', { name: `BM-1234567${i}` }) });
    const verdict = row.getByRole('cell').nth(4);
    await expect(verdict).toContainText(scenario.label);
    if (scenario.systemRecommendation || scenario.userDecision) {
      await expect(verdict.locator('.ant-tag')).toHaveCount(1);
      await expect(verdict).toContainText(scenario.userDecision ? 'Решение пользователя' : 'Рекомендация системы по прогону');
    }
  }
  await page.screenshot({ path: test.info().outputPath('benchmark-run-verdicts.png'), fullPage: true, animations: 'disabled' });
});
