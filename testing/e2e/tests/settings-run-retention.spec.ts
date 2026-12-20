import { expect, test } from '@playwright/test';
import { World } from '../fixtures/api-world';

test('changes terminal retention with analytics confirmation and previews manual purge', async ({ page, request }) => {
  test.setTimeout(60_000);
  const world = new World(request);
  const headers = world.authHeaders();
  const response = await request.get('/api/settings/runtime', { headers });
  expect(response.ok()).toBe(true);
  const { data: original } = await response.json();

  await page.addInitScript(() => localStorage.setItem('hg-i18n-lang', 'en'));
  try {
    await page.goto('/#/settings?section=cleanup-metrics');
    const retention = page.getByRole('spinbutton', { name: 'Terminal run retention, days' });
    await expect(retention).toBeVisible();
    await expect(page.getByText(/Analytics uses runs over 7, 30 or 90 days/)).toBeVisible();
    await expect(page.getByText('Minimum free disk space', { exact: true })).toHaveCount(0);
    await expect(page.getByText('Workspace retention, days (other runs)', { exact: true })).toHaveCount(0);

    const nextRetention = original.workspace_retention_days_terminal === 30 ? 7 : 30;
    await retention.fill(String(nextRetention));
    const nextCron = original.workspace_cleanup_cron === '0 17 4 * * *' ? '0 18 4 * * *' : '0 17 4 * * *';
    await page.getByRole('textbox', { name: 'Automatic run deletion schedule (cron)' }).fill(nextCron);
    const saveButton = page.locator('#hg-header-actions-root').getByRole('button', { name: 'Save', exact: true });
    await saveButton.click();
    const warning = page.getByRole('dialog', { name: 'Insufficient history for analytics' });
    await expect(warning).toBeVisible();
    await expect(warning.getByText(nextRetention === 30 ? /\(days\): 90\./ : /\(days\): 30, 90\./)).toBeVisible();
    await warning.getByRole('button', { name: 'Cancel' }).click();
    await expect(warning).toBeHidden();
    await expect(retention).toHaveValue(String(nextRetention));
    const unchanged = await request.get('/api/settings/runtime', { headers });
    expect((await unchanged.json()).data.workspace_retention_days_terminal).toBe(original.workspace_retention_days_terminal);

    await saveButton.click();
    const saved = page.waitForResponse(r => r.url().endsWith('/api/settings/runtime') && r.request().method() === 'PUT');
    await warning.getByRole('button', { name: 'Save' }).click();
    const saveResponse = await saved;
    expect(saveResponse.ok()).toBe(true);
    const payload = saveResponse.request().postDataJSON();
    expect(payload.workspace_retention_days_terminal).toBe(nextRetention);
    expect(payload.workspace_cleanup_cron).toBe(nextCron);
    expect(payload).not.toHaveProperty('disk_min_free_gb');
    expect(payload).not.toHaveProperty('workspace_retention_days_active');
    await expect.poll(async () => {
      const jobs = await request.get('/api/settings/jobs', { headers });
      expect(jobs.ok()).toBe(true);
      const entry = (await jobs.json()).data.scheduler.entries.find((job: { jobName: string }) => job.jobName === 'run-retention-purge');
      return entry && { cron: entry.timing.cron, scope: entry.targetKind, next: Boolean(entry.nextExecution) };
    }, { timeout: 25_000 }).toEqual({ cron: nextCron, scope: 'GLOBAL', next: true });

    await page.getByRole('button', { name: 'Delete runs by date' }).click();
    const purge = page.getByRole('dialog', { name: 'Delete runs' });
    await expect(purge.getByText(/Deleted runs will no longer be included in analytics/)).toBeVisible();
    const confirm = purge.getByRole('button', { name: 'Delete runs' });
    await expect(confirm).toBeDisabled();
    const yesterday = new Date();
    yesterday.setDate(yesterday.getDate() - 1);
    const cutoff = [yesterday.getFullYear(), String(yesterday.getMonth() + 1).padStart(2, '0'),
      String(yesterday.getDate()).padStart(2, '0')].join('-');
    const previewResponse = page.waitForResponse(r => r.url().endsWith('/api/runs/purge')
      && r.request().method() === 'POST' && r.request().postDataJSON().dry_run === true);
    await purge.getByRole('textbox', { name: 'Delete runs created through' }).click();
    await page.getByTitle(cutoff, { exact: true }).click();
    const preview = await previewResponse;
    expect(preview.ok()).toBe(true);
    const previewPayload = preview.request().postDataJSON();
    const previewData = (await preview.json()).data;
    await expect(purge.getByText(`Eligible runs: ${previewData.candidate_run_count}. Workspace directories: ${previewData.workspace_directory_count}. Protected runs: ${previewData.protected_run_count}.`)).toBeVisible();
    const deleted = page.waitForResponse(r => r.url().endsWith('/api/runs/purge')
      && r.request().method() === 'POST' && r.request().postDataJSON().dry_run === false);
    await confirm.click();
    const result = await deleted;
    expect(result.ok()).toBe(true);
    expect(result.request().postDataJSON()).toEqual({ ...previewPayload, dry_run: false });
    await expect(purge).toBeHidden();

    await page.getByRole('button', { name: 'Background Jobs', exact: true }).click();
    await expect(page.getByRole('row', { name: /Run retention purge/ })).toBeVisible();
    await expect(page.getByRole('row', { name: /Workspace deletion queue/ })).toBeVisible();
  } finally {
    const restored = await request.put('/api/settings/runtime', { headers, data: {
      workspace_retention_days_terminal: original.workspace_retention_days_terminal,
      workspace_cleanup_cron: original.workspace_cleanup_cron,
    } });
    expect(restored.ok()).toBe(true);
  }
});
