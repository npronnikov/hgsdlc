import { execFileSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { expect, test } from '@playwright/test';
import { World } from '../fixtures/api-world';
import { RunConsolePage } from '../pages/RunConsolePage';

for (const branch of ['', 'feature/71+fix&v2#3']) {
  test(`pushes failed run changes to the ${branch ? 'selected' : 'default'} branch`, async ({ page, request }) => {
    const world = new World(request);
    const repo = world.makeRepo();
    await world.withProject({ repo });
    await world.publishFlow('failure-snapshot');
    await world.launchRun({ debugMode: false, publishMode: 'branch' });
    await world.waitForStatus('failed');
    await page.addInitScript(() => localStorage.setItem('hg-i18n-lang', 'en'));
    const consolePage = await new RunConsolePage(page).open(world.runId!);
    const standard = `failure/${world.runId}`;
    const destination = branch || standard;
    const field = await consolePage.openFailureSnapshot(branch || 'draft');
    if (!branch) await field.clear();
    await expect(page.getByText(`main → ${destination}`)).toBeVisible();

    const [response] = await Promise.all([
      page.waitForResponse(res => new URL(res.url()).pathname.endsWith('/failure-snapshots') && res.request().method() === 'POST'),
      page.getByRole('button', { name: 'Save to remote' }).click(),
    ]);
    expect(new URL(response.url()).searchParams.get('branch')).toBe(branch || null);
    expect((await response.json()).data.snapshot).toMatchObject({ branch: destination, status: 'succeeded' });
    const git = (...args: string[]) => execFileSync('git', ['-C', fileURLToPath(repo), ...args], { encoding: 'utf8' }).trim();
    expect(git('show', `refs/heads/${destination}:draft.txt`)).toBe('draft from failed run');
    if (branch) expect(git('branch', '--list', standard)).toBe('');
    expect((await world.getRun()).status).toBe('failed');
  });
}
