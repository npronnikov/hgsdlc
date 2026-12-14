import { expect, test } from '@playwright/test';
import { World } from '../fixtures/api-world';
import { RunConsolePage } from '../pages/RunConsolePage';
import { TESTIDS } from '../../../frontend/src/shared/testids/testids';

test('run panels restore from centered rails and retain Info across collapse and fullscreen', async ({ page, request }) => {
  const world = new World(request);
  await world.launchSmokeRun();
  await page.addInitScript(() => {
    localStorage.setItem('hg-i18n-lang', 'en');
    if (!sessionStorage.getItem('panel-test-seeded')) {
      localStorage.setItem('runConsole.hiddenPanels', JSON.stringify(['graph', 'run', 'info', 'timeline']));
      sessionStorage.setItem('panel-test-seeded', 'true');
    }
  });
  await page.setViewportSize({ width: 1440, height: 1000 });
  await new RunConsolePage(page).open(world.runId!);
  await expect(page.getByTestId(TESTIDS.run.centerTab('graph'))).toBeVisible();
  await expect(page.getByRole('button', { name: /views/i })).toHaveCount(0);

  for (const width of [1440, 1101, 1100, 390]) {
    await page.setViewportSize({ width, height: 1000 });
    for (const side of ['left', 'right', 'bottom']) {
      const panel = page.getByTestId(TESTIDS.run.panel(side));
      const rail = panel.getByRole('button');
      await expect(rail).toBeVisible();
      const bounds = await rail.boundingBox();
      expect(bounds).toBeTruthy();
      expect(width > 1100 && side !== 'bottom' ? bounds!.width : bounds!.height).toBe(30);
      const centered = await rail.evaluate((el) => {
        const outer = el.getBoundingClientRect();
        const label = el.querySelector('.run-console-panel-rail-label')!.getBoundingClientRect();
        return Math.abs(outer.x + outer.width / 2 - label.x - label.width / 2) < 1
          && Math.abs(outer.y + outer.height / 2 - label.y - label.height / 2) < 1;
      });
      expect(centered).toBe(true);
    }
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
  }

  await page.setViewportSize({ width: 1440, height: 1000 });
  const info = page.getByTestId(TESTIDS.run.panel('bottom'));
  await info.getByRole('button', { name: 'Expand Information panel', exact: true }).click();
  await expect(info.getByRole('button', { name: 'Collapse Information panel', exact: true })).toBeVisible();
  const content = info.locator('.run-console-panel-content');
  await content.evaluate((el) => el.setAttribute('data-retention-check', 'retained'));
  const fullscreen = info.getByRole('button', { name: 'Fullscreen Information panel', exact: true });
  await fullscreen.click();
  await expect.poll(() => page.evaluate(() => document.fullscreenElement?.classList.contains('run-console-panel-content'))).toBe(true);
  await info.getByRole('button', { name: 'Exit fullscreen for Information panel', exact: true }).click();
  await expect.poll(() => page.evaluate(() => document.fullscreenElement === null)).toBe(true);
  await info.getByRole('button', { name: 'Collapse Information panel', exact: true }).click();
  await expect(fullscreen).toBeHidden();
  await info.getByRole('button', { name: 'Expand Information panel', exact: true }).click();
  await expect(content).toHaveAttribute('data-retention-check', 'retained');
  await info.getByRole('button', { name: 'Collapse Information panel', exact: true }).click();
  await page.reload();
  await expect(info.getByRole('button', { name: 'Expand Information panel', exact: true })).toBeVisible();
  await info.getByRole('button', { name: 'Expand Information panel', exact: true }).click();
  await expect(page.getByTestId(TESTIDS.run.centerTab('graph'))).toBeVisible();
});
