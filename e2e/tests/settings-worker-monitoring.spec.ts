import { expect, test } from '@playwright/test';

test.use({ viewport: { width: 390, height: 844 } });

test('switches selected workers in narrow monitoring and keeps offline history', async ({ page }) => {
  const workerA = 'worker-a-' + 'long-name-'.repeat(9);
  const workerB = 'worker-b-' + 'long-name-'.repeat(9);
  await page.addInitScript(() => localStorage.setItem('hg-i18n-lang', 'en'));
  await page.route('**/api/runtime/server-state/workers', async (route) => {
    await route.fulfill({ json: { status: 'ok', data: {
      selection_required: true,
      workers: [
        { worker_id: workerA, incarnation_id: 'a', online: true },
        { worker_id: workerB, incarnation_id: 'b', online: false },
      ],
    } } });
  });
  const metricWorkers: string[] = [];
  await page.route('**/api/runtime/server-state/metrics?*', async (route) => {
    const workerId = new URL(route.request().url()).searchParams.get('worker_id') ?? '';
    metricWorkers.push(workerId);
    await route.fulfill({ json: { status: 'ok', data: {
      worker_id: workerId,
      samples: [{
        captured_at: new Date().toISOString(),
        cpu_percent: workerId === workerA ? 20 : 80,
        mem_used_bytes: 4096,
        mem_total_bytes: 8192,
      }],
    } } });
  });

  const logWorkers: string[] = [];
  await page.route('**/api/app-logs/stream?*', async (route) => {
    const workerId = new URL(route.request().url()).searchParams.get('worker_id') ?? '';
    logWorkers.push(workerId);
    await route.fulfill({
      contentType: 'text/event-stream',
      body: `event:snapshot\ndata:${JSON.stringify({ content: 'selected worker log marker' })}\n\n`,
    });
  });

  await page.goto('/#/settings');
  await page.getByText('Monitoring', { exact: true }).click();
  await expect.poll(() => metricWorkers.at(-1)).toBe(workerA);
  await page.getByRole('tab', { name: workerB }).click();
  await expect.poll(() => metricWorkers.at(-1)).toBe(workerB);
  await expect(page.getByText('Worker offline', { exact: true })).toBeVisible();

  await page.getByRole('tab', { name: 'Cleanup', exact: true }).click();
  await expect(page.getByText('Live disk space unavailable', { exact: true })).toBeVisible();
  await expect(page.getByRole('tab', { name: workerB })).toHaveAttribute('aria-selected', 'true');
  const logTab = page.getByRole('tab', { name: 'Log', exact: true });
  await logTab.click();
  await expect(logTab).toHaveAttribute('aria-selected', 'true');
  await expect(page.getByText('Worker offline', { exact: true })).toBeVisible();
  expect(logWorkers).toHaveLength(0);
  await page.getByRole('tab', { name: workerA }).click();
  await expect.poll(() => logWorkers.at(-1)).toBe(workerA);
  await expect(page.getByText('selected worker log marker', { exact: true })).toBeVisible();
  await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth)).toBe(390);
});
