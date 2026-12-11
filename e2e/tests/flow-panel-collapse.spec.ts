import { expect, test, type Page } from '@playwright/test';
import { World } from '../fixtures/api-world';

async function checkRails(page: Page, prefix: string, breakpoint: number): Promise<void> {
  for (const width of [1440, breakpoint + 1, breakpoint, 390]) {
    await page.setViewportSize({ width, height: 1000 });
    for (const side of ['left', 'right', 'bottom']) {
      const rail = page.getByTestId(`${prefix}-panel-${side}`).getByRole('button');
      await expect(rail).toBeVisible();
      const box = await rail.boundingBox();
      expect(box).toBeTruthy();
      expect(width > breakpoint && side !== 'bottom' ? box!.width : box!.height).toBe(30);
      expect(await rail.evaluate((el) => {
        const outer = el.getBoundingClientRect();
        const label = el.querySelector('.run-console-panel-rail-label')!.getBoundingClientRect();
        return Math.abs(outer.x + outer.width / 2 - label.x - label.width / 2) < 1
          && Math.abs(outer.y + outer.height / 2 - label.y - label.height / 2) < 1;
      })).toBe(true);
    }
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
  }
}

for (const route of ['existing', 'create', 'legacy']) {
  test(`Flow ${route}: restore side panels and Problems directly without losing draft state`, async ({ page, request }) => {
    await page.addInitScript(() => localStorage.setItem('hg-i18n-lang', 'en'));
    const world = new World(request);
    await world.importFlow('smoke');
    const path = route === 'existing' ? `/flows/${world.flowCanonicalName!.split('@')[0]}`
      : route === 'create' ? '/flows/create' : '/flow-editor';
    await page.setViewportSize({ width: 1440, height: 1000 });
    await page.goto(`/#${path}`);
    const flow = page.getByTestId('flow-panel-left');
    const inspector = page.getByTestId('flow-panel-right');
    const problems = page.getByTestId('flow-panel-bottom');
    await expect(flow.getByRole('button', { name: 'Collapse Flow panel', exact: true })).toBeVisible();
    await expect(flow).toHaveRole('complementary');
    await expect(flow).toHaveAccessibleName('Flow');
    await expect(inspector).toHaveRole('complementary');
    await expect(inspector).toHaveAccessibleName('Inspector');
    await expect(page.locator('.flow-editor-workspace').getByRole('complementary')).toHaveCount(2);
    await expect(page.getByRole('button', { name: /^Views/ })).toHaveCount(0);
    const content = flow.locator('.run-console-panel-content');
    await content.evaluate(el => el.setAttribute('data-retention', 'retained'));
    if (route === 'create') await flow.getByRole('textbox', { name: 'Flow ID', exact: true }).fill('draft-retained');
    await flow.getByRole('button', { name: 'Collapse Flow panel', exact: true }).click();
    await inspector.getByRole('button', { name: 'Collapse Inspector panel', exact: true }).click();
    await expect(page.locator('.flow-editor-workspace').getByRole('complementary')).toHaveCount(2);
    await checkRails(page, 'flow', 1180);
    await page.setViewportSize({ width: 1440, height: 1000 });
    const expand = flow.getByRole('button', { name: 'Expand Flow panel', exact: true });
    await expand.focus();
    await page.keyboard.press('Enter');
    await expect(content).toBeFocused();
    await expect(content).toHaveAttribute('data-retention', 'retained');
    if (route === 'create') await expect(flow.getByRole('textbox', { name: 'Flow ID', exact: true })).toHaveValue('draft-retained');
    await inspector.getByRole('button', { name: 'Expand Inspector panel', exact: true }).click();
    await problems.getByRole('button', { name: 'Expand Problems panel', exact: true }).click();
    await expect(problems.getByRole('region', { name: 'Problems', exact: true })).toBeVisible();
    await problems.getByRole('button', { name: 'Close: Problems', exact: true }).click();
    await expect(problems.getByRole('button', { name: 'Expand Problems panel', exact: true })).toBeFocused();
    await expect(page.locator('.flow-editor-center-card')).toBeVisible();
  });
}

test('Flow debugger: migrate hidden graph preferences and retain panels across collapse and fullscreen', async ({ page, request }) => {
  const world = new World(request);
  await world.launchSmokeRun();
  await page.addInitScript(() => {
    localStorage.setItem('hg-i18n-lang', 'en');
    localStorage.setItem('flowDebugger.hiddenPanels', JSON.stringify(['graph', 'runs', 'info', 'timeline']));
  });
  await page.setViewportSize({ width: 1440, height: 1000 });
  await page.goto(`/#/flow-debug?flowId=${encodeURIComponent(world.flowCanonicalName!)}&runId=${world.runId}`);
  await expect(page.getByRole('button', { name: /^Views/ })).toHaveCount(0);
  await checkRails(page, 'debug', 1100);
  await page.setViewportSize({ width: 1440, height: 1000 });
  for (const [side, name] of [['left', 'Run'], ['right', 'Execution Timeline'], ['bottom', 'Information']]) {
    await page.getByTestId(`debug-panel-${side}`).getByRole('button', { name: `Expand ${name} panel`, exact: true }).click();
    await expect(page.getByRole('button', { name: `Collapse ${name} panel`, exact: true })).toBeVisible();
  }
  const info = page.getByTestId('debug-panel-bottom');
  const content = info.locator('.run-console-panel-content');
  await content.evaluate(el => el.setAttribute('data-retention', 'retained'));
  await info.getByRole('button', { name: 'Fullscreen information panel', exact: true }).click();
  await expect.poll(() => page.evaluate(() => document.fullscreenElement?.classList.contains('run-console-panel-content'))).toBe(true);
  await expect.poll(() => content.evaluate(el => Math.round(el.getBoundingClientRect().height) === innerHeight)).toBe(true);
  await info.getByRole('button', { name: 'Exit fullscreen for information panel', exact: true }).click();
  await info.getByRole('button', { name: 'Collapse Information panel', exact: true }).click();
  await expect(info.getByRole('button', { name: 'Fullscreen information panel', exact: true })).toBeHidden();
  await info.getByRole('button', { name: 'Expand Information panel', exact: true }).click();
  await expect(content).toHaveAttribute('data-retention', 'retained');
  await expect(page.locator('.flow-debugger-graph-shell')).toBeVisible();
  await expect(page.getByRole('button', { name: /Hide graph panel/i })).toHaveCount(0);
});
