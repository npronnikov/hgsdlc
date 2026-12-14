import { expect, test } from '@playwright/test';
import { PERMISSION_KEYS } from '../../../frontend/src/shared/auth/types';

test('retries failed evidence from the case page without restarting the candidate', async ({ page }) => {
  const detail = {
    data: { id: 'case-1', ordinal: 1, sourceRunUuid: 'source-run', candidateRunUuid: 'candidate-run',
      sourceRunAvailable: true, candidateRunAvailable: true, featureRequest: 'Исправить обработку ошибок API',
      status: 'EVIDENCE_FAILED', candidateStatus: 'COMPLETED', candidateNodeId: null, judgeStatus: 'NOT_RUN',
      availabilityStatus: 'HEALTHY', healthReason: null, healthCheckedAt: null,
      errorCode: 'EVIDENCE_FAILED', errorMessage: 'Временная ошибка записи материалов' },
    evidenceManifest: null, processMetrics: null, evidenceRoot: null,
    tokenUsage: { reference: null, challenger: null }, evaluations: [],
  };
  const mutations: string[] = [];
  await page.addInitScript(() => {
    localStorage.setItem('authToken', 'benchmark-ui-test');
    localStorage.setItem('hg-i18n-lang', 'ru');
  });
  await page.route(/^http:\/\/127\.0\.0\.1:15173\/api\//, async route => {
    const endpoint = new URL(route.request().url()).pathname.replace('/api', '');
    let data: unknown = [];
    if (endpoint === '/auth/me') data = { username: 'reviewer', roles: ['ADMIN'],
      permissions: Object.fromEntries(PERMISSION_KEYS.map(key => [key, true])) };
    else if (endpoint === '/benchmark/runs/run-1/cases/case-1') data = detail;
    else if (endpoint === '/benchmark/runs/run-1/cases/case-1/judge/retry') {
      mutations.push(endpoint);
      detail.data.status = 'EVIDENCE_PENDING';
      detail.data.errorCode = '';
      detail.data.errorMessage = '';
    } else if (route.request().method() === 'POST') mutations.push(endpoint);
    await route.fulfill({ json: { status: 'ok', data } });
  });
  await page.goto('/#/benchmark/runs/run-1/cases/case-1');
  await expect(page.getByRole('heading', { name: 'Кейс 1', exact: true })).toBeVisible();
  await expect(page.getByRole('tabpanel', { name: 'Сравнение' }).getByRole('alert')).toContainText('Временная ошибка записи материалов');
  await expect(page.getByRole('alert')).toHaveCount(1);
  await expect(page.getByRole('region', { name: 'Эталон', exact: true })).toHaveCount(0);
  await expect(page.getByRole('region', { name: 'Кандидат', exact: true })).toHaveCount(0);
  await page.getByRole('button', { name: 'Действия', exact: true }).click();
  await expect(page.getByRole('menuitem', { name: 'Повторить оценку', exact: true })).toBeVisible();
  await page.screenshot({ path: test.info().outputPath('benchmark-evidence-error-and-retry.png'), fullPage: true, animations: 'disabled' });
  await page.getByRole('menuitem', { name: 'Повторить оценку', exact: true }).click();
  const dialog = page.getByRole('dialog');
  await expect(dialog).toContainText('При необходимости данные будут подготовлены заново.');
  await expect(dialog).toBeVisible();
  await expect(dialog).not.toHaveClass(/ant-zoom-(appear|enter)/);
  await page.screenshot({ path: test.info().outputPath('benchmark-evidence-retry.png'), fullPage: true, animations: 'disabled' });
  await dialog.getByRole('button', { name: 'OK', exact: true }).click();
  await expect(dialog).toBeHidden();
  await expect.poll(() => mutations).toEqual(['/benchmark/runs/run-1/cases/case-1/judge/retry']);
  await expect(page.getByRole('tabpanel', { name: 'Сравнение' })).toContainText('Оценка ещё не получена');
  await expect(page.getByRole('region', { name: 'Эталон', exact: true })).toHaveCount(0);
  await expect(page.getByRole('region', { name: 'Кандидат', exact: true })).toHaveCount(0);
  await page.getByRole('button', { name: 'Действия', exact: true }).click();
  await expect(page.getByRole('menuitem', { name: 'Повторить оценку', exact: true })).toHaveCount(0);
});
