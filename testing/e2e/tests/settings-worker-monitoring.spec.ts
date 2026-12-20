import { expect, test } from '@playwright/test';

test.use({ viewport: { width: 390, height: 844 } });

test('switches workers from the table on a narrow screen and keeps offline history', async ({ page }) => {
  const workerA = 'worker-a-' + 'long-name-'.repeat(9);
  const workerB = 'worker-b-' + 'long-name-'.repeat(9);
  await page.addInitScript(() => {
    localStorage.setItem('hg-i18n-lang', 'en');
    localStorage.setItem('hg-theme-mode', 'light');
  });
  await page.route('**/api/runtime/server-state/workers', async (route) => {
    await route.fulfill({ json: { status: 'ok', data: {
      selection_required: true,
      workers: [
        { worker_id: workerA, incarnation_id: 'a', online: true, schedule_leader: true },
        { worker_id: workerB, incarnation_id: 'b', online: false },
      ],
    } } });
  });
  const jobWorkers: Array<string | null> = [];
  await page.route(/\/api\/settings\/jobs(?:\?.*)?$/, async (route) => {
    const workerId = new URL(route.request().url()).searchParams.get('worker_id');
    jobWorkers.push(workerId);
    const timing = { intervalMillis: 30_000, initialDelayMillis: 20_000, fixedRate: false, cron: null, zone: null };
    const now = new Date().toISOString();
    await route.fulfill({ json: { status: 'ok', data: {
      local: [],
      scheduler: { running: true, databaseAvailable: true, observedAt: now, lastSuccessfulReadAt: now, entries: [
        { jobName: 'pr-queue', instanceId: 'pr/b', targetKind: 'WORKER', workerId: workerB, incarnationId: 'b', timing,
          status: 'OFFLINE', nextExecution: now, overdueMillis: 0, picked: false, pickedBy: null, lastSuccess: null,
          lastFailure: null, consecutiveFailures: 0, currentExecution: null, lastExecution: null, latestDelivery: null },
      ] },
      worker: workerId === workerA ? { workerId, incarnationId: 'a', value: [{ name: 'worker-run-queue', timing }] } : null,
    } } });
  });
  const historyRequests: URLSearchParams[] = [];
  await page.route(/\/api\/settings\/jobs\/history(?:\?.*)?$/, async (route) => {
    historyRequests.push(new URL(route.request().url()).searchParams);
    await route.fulfill({ json: { status: 'ok', data: { enabled: true, entries: [], offset: 0, limit: 25, hasMore: false } } });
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
  await page.getByRole('button', { name: 'Workers', exact: true }).click();
  await expect(page).toHaveURL(/#\/settings\?section=workers$/);
  await expect(page.getByRole('columnheader', { name: 'Worker', exact: true })).toHaveCSS('background-color', 'rgb(255, 255, 255)');
  await expect(page.getByRole('columnheader', { name: 'Schedule leader', exact: true })).toBeVisible();
  await expect(page.getByRole('tab', { name: 'Overview', exact: true })).toHaveAttribute('aria-selected', 'true');
  await page.getByRole('tab', { name: 'Metrics', exact: true }).click();
  await expect.poll(() => metricWorkers.at(-1)).toBe(workerA);
  const workerBButton = page.getByRole('button', { name: workerB, exact: true });
  const workerBRow = page.getByRole('row').filter({ has: workerBButton });
  const workerBStatus = workerBRow.getByRole('cell', { name: 'Unavailable', exact: true });
  await workerBStatus.click();
  const workerBDetails = page.getByRole('region', { name: workerB, exact: true });
  await expect(workerBDetails.getByRole('heading', { name: workerB })).toBeVisible();
  await expect.poll(() => metricWorkers.at(-1)).toBe(workerB);
  await expect(workerBDetails.getByText('Worker offline', { exact: true })).toBeVisible();

  await workerBDetails.getByRole('tab', { name: 'Overview', exact: true }).click();
  await expect(workerBDetails.getByText('Live disk space unavailable', { exact: true })).toBeVisible();
  await expect(workerBButton).toHaveAttribute('aria-pressed', 'true');
  await workerBDetails.getByRole('tab', { name: 'Historical file cleanup log', exact: true }).click();
  await expect(workerBDetails.getByRole('heading', { name: 'Historical workspace cleanup', exact: true })).toBeVisible();
  const logTab = workerBDetails.getByRole('tab', { name: 'Application logs', exact: true });
  await logTab.click();
  await expect(logTab).toHaveAttribute('aria-selected', 'true');
  await expect(page.getByText('Worker offline', { exact: true })).toBeVisible();
  expect(logWorkers).toHaveLength(0);
  await page.getByRole('button', { name: workerA, exact: true }).press('Enter');
  await expect.poll(() => logWorkers.at(-1)).toBe(workerA);
  await expect(page.getByText('selected worker log marker', { exact: true })).toBeVisible();
  await expect(page).toHaveURL(/#\/settings\?section=workers$/);
  await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth)).toBe(390);

  const workerADetails = page.getByRole('region', { name: workerA, exact: true });
  await workerADetails.getByRole('tab', { name: 'Background jobs', exact: true }).click();
  await expect.poll(() => jobWorkers.at(-1)).toBe(workerA);
  await page.getByRole('button', { name: workerB, exact: true }).click();
  await expect.poll(() => jobWorkers.at(-1)).toBeNull();
  await expect(workerBDetails.getByRole('button', { name: 'Run pull requests', exact: true })).toBeVisible();
  await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth)).toBe(390);
  await workerBDetails.getByRole('button', { name: 'Run pull requests', exact: true }).click();
  const job = page.getByRole('dialog', { name: 'Run pull requests', exact: true });
  await expect(job.getByText('RUNTIME_PR_QUEUE_INTERVAL_MS', { exact: true })).toBeVisible();
  await job.getByRole('button', { name: 'Scheduler history', exact: true }).first().click();
  await expect.poll(() => historyRequests.at(-1)?.get('job_name')).toBe('pr-queue');
  await expect.poll(() => historyRequests.at(-1)?.get('worker_id')).toBe(workerB);
  await expect(page).toHaveURL(/#\/settings\?section=workers$/);
  await page.getByRole('button', { name: 'Background Jobs', exact: true }).click();
  await expect(page).toHaveURL(/section=background-jobs$/);
  await page.getByRole('button', { name: 'Run retention purge', exact: true }).click();
  const workspace = page.getByRole('dialog', { name: 'Run retention purge', exact: true });
  await expect(workspace.getByText('runtime.workspace_cleanup_cron', { exact: true })).toBeVisible();
  await expect(workspace.getByText('runtime.disk_min_free_gb', { exact: true })).toHaveCount(0);
  await expect(workspace.getByText('runtime.workspace_retention_days_active', { exact: true })).toHaveCount(0);
  await workspace.getByRole('link', { name: 'Open data maintenance', exact: true }).first().click();
  await expect(page).toHaveURL(/section=cleanup-metrics&focus=workspace$/);
  await expect(page.getByRole('heading', { name: 'Data Maintenance', exact: true })).toBeVisible();
  await expect(page.getByRole('spinbutton', { name: 'History retention, days' })).toBeVisible();
  await expect(page.getByRole('spinbutton', { name: 'Chat retention, days' })).toBeVisible();
  await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth)).toBe(390);
  await page.getByRole('button', { name: 'Workers', exact: true }).click();
  await page.reload();
  await expect(page.getByRole('heading', { name: 'Workers', exact: true })).toBeVisible();
  await expect(page.getByRole('tab', { name: 'Overview', exact: true })).toHaveAttribute('aria-selected', 'true');
});

test('shows recovery confirmation inside the warning for a starting worker', async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('hg-i18n-lang', 'ru');
  });
  await page.route('**/api/runtime/server-state/workers', async (route) => {
    await route.fulfill({ json: { status: 'ok', data: {
      selection_required: true,
      workers: [
        { worker_id: 'worker-ready', incarnation_id: 'ready', online: true, state: 'READY' },
        {
          worker_id: 'worker-starting', incarnation_id: 'starting', online: false, state: 'STARTING',
          recovery_problem: {
            code: 'WAITING_FOR_PREVIOUS_WRITERS',
            volume_id: 'workspace-volume',
            predecessors: ['old-incarnation'],
            confirmable_predecessors: ['old-incarnation'],
          },
        },
      ],
    } } });
  });

  await page.goto('/#/settings?section=workers');
  const ready = page.getByRole('region', { name: 'worker-ready', exact: true });
  await expect(ready.getByRole('button', { name: 'Остановить воркер', exact: true })).toBeVisible();

  const selectWorker = page.getByRole('button', { name: 'worker-starting', exact: true });
  const row = page.getByRole('row').filter({ has: selectWorker });
  await expect(row.getByText('Запускается', { exact: true })).toBeVisible();
  await expect(row.getByText('Ожидает подтверждения остановки', { exact: true })).toBeVisible();
  await selectWorker.click();

  const starting = page.getByRole('region', { name: 'worker-starting', exact: true });
  const warning = starting.getByRole('alert');
  await expect(warning.getByText('Ожидает подтверждения остановки', { exact: true })).toBeVisible();
  const confirmPrevious = warning.getByRole('button', { name: 'Подтвердить остановку прежнего экземпляра', exact: true });
  await expect(confirmPrevious).toBeVisible();
  await expect(starting.getByRole('button', { name: 'Остановить воркер', exact: true })).toHaveCount(0);
  await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth)).toBe(390);
  await confirmPrevious.click();

  const confirmation = page.getByRole('dialog', { name: 'Подтвердить остановку прежнего экземпляра' });
  await expect(confirmation.getByText('old-incarnation', { exact: true })).toBeVisible();
  await expect(confirmation.getByRole('button', { name: 'Подтвердить остановку', exact: true })).toBeDisabled();
});

test('follows job and maintenance deep links in the dark theme on a narrow screen', async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('hg-i18n-lang', 'en');
    localStorage.setItem('hg-theme-mode', 'dark');
  });
  await page.goto('/#/settings?section=background-jobs&job=system-data-prune');
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark');
  const task = page.getByRole('dialog', { name: 'System data cleanup', exact: true });
  await expect(task.getByText('0 0 4 * * * · Spring cron', { exact: true })).toBeVisible();
  await expect(task.getByText('runtime.server_metric_retention_days', { exact: true })).toBeVisible();
  await expect(task.getByText('runtime.scheduler_history_retention_days', { exact: true })).toBeVisible();
  await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth)).toBe(390);
  await task.getByRole('link', { name: 'Open data maintenance', exact: true }).and(task.locator('a[href$="focus=history"]')).click();
  await expect(page).toHaveURL(/section=cleanup-metrics&focus=history$/);
  await expect(page.getByRole('heading', { name: 'Data Maintenance', exact: true })).toBeVisible();
  await expect(page.getByRole('spinbutton', { name: 'History retention, days' })).toBeVisible();
  await expect(page.locator('#maintenance-history')).toBeFocused();
  await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth)).toBe(390);
  await page.goBack();
  await expect(task).toBeVisible();
  await page.goForward();
  await expect(page.getByRole('heading', { name: 'Data Maintenance', exact: true })).toBeVisible();
});
