import { expect, test, type Locator, type Page } from '@playwright/test';
import { World } from '../fixtures/api-world';
import { SubagentsCatalogPage } from '../pages/SubagentsCatalogPage';
import { TESTIDS } from '../../../frontend/src/shared/testids/testids';

const modifier = process.platform === 'darwin' ? 'Meta' : 'Control';

async function openOneTab(source: Page, action: () => Promise<void>, expectedHash: string): Promise<Page> {
  const context = source.context();
  const before = context.pages().length;
  const originalUrl = source.url();
  const pagination = await source.locator('.ant-pagination').allTextContents();
  const pending = context.waitForEvent('page', { timeout: 15000 });
  // Consume the rejection if the triggering locator itself fails.
  void pending.catch(() => {});
  await action();
  const target = await pending;
  await target.waitForLoadState('domcontentloaded');
  await expect(target).toHaveURL((url) => url.hash === expectedHash);
  // Wait for the application's authenticated shell, not just a blank window with a URL.
  await expect(target.locator('.hg-layout')).toBeVisible();
  if (expectedHash.startsWith('#/run-console?runId=')) {
    await expect(target.getByTestId(TESTIDS.run.status)).toBeVisible();
  } else if (expectedHash.startsWith('#/gate-input?')) {
    await expect(target.getByTestId(TESTIDS.gate.summaryCard)).toBeVisible();
  }
  expect(context.pages()).toHaveLength(before + 1);
  expect(source.url()).toBe(originalUrl);
  expect(await source.locator('.ant-pagination').allTextContents()).toEqual(pagination);
  return target;
}

async function checkGestures(source: Page, background: Locator, link: Locator, hash: string) {
  for (const action of [
    () => background.click({ modifiers: [modifier] }),
    () => background.click({ button: 'middle' }),
    () => link.click({ modifiers: [modifier] }),
    () => link.click({ button: 'middle' }),
  ]) {
    const target = await openOneTab(source, action, hash);
    await target.reload();
    await expect(target).toHaveURL((url) => url.hash === hash);
    await expect(target.locator('.hg-layout')).toBeVisible();
    await target.close();
  }
}

test('navigation: run and gate rows open exactly one tab and preserve source filters', async ({ page, request }) => {
  test.setTimeout(120_000);
  const world = new World(request);
  await world.withProject();
  await world.publishFlow('smoke');
  await world.launchRun({ debugMode: false });
  const gateId = await world.waitForFirstGate();
  await page.goto(`/#/run-console?search=${world.runId}`);
  const runLink = page.getByTestId('run-list-row-link');
  await expect(runLink).toHaveCount(1);
  const runHash = `#/run-console?runId=${world.runId}`;
  await checkGestures(page, runLink.locator('xpath=ancestor::tr').locator('td').last(), runLink, runHash);
  await expect(page.getByPlaceholder('Search run id, flow, branch, node')).toHaveValue(world.runId!);
  const count = page.context().pages().length;
  await runLink.click();
  await expect(page).toHaveURL((url) => url.hash === runHash);
  expect(page.context().pages()).toHaveLength(count);

  await page.goto(`/#/gates-inbox?search=${world.runId}`);
  const row = page.getByTestId(TESTIDS.gatesInbox.row).filter({ hasText: world.runId! });
  await expect(row).toHaveCount(1);
  const gateLink = row.getByRole('link');
  const gateHash = `#/gate-input?runId=${world.runId}&gateId=${gateId}&gateKind=human_input`;
  await checkGestures(page, row.locator('td').last(), gateLink, gateHash);
  await expect(page.getByTestId(TESTIDS.gatesInbox.search)).toHaveValue(world.runId!);
});

test('navigation: catalog cards, creation links and breadcrumbs preserve unsaved input', async ({ page, request }) => {
  test.setTimeout(120_000);
  const world = new World(request);
  const id = `tab-navigation-${Date.now().toString(36)}`;
  await world.withSubagent(id);
  const catalog = new SubagentsCatalogPage(page);
  await catalog.open();
  await catalog.search(id);
  const card = catalog.card(id);
  await expect(card).toBeVisible();
  await checkGestures(page, card.getByText('e2e_v2 fixture subagent'), card.getByRole('link'), `#/subagents/${id}`);
  await expect(page.getByTestId(TESTIDS.catalog.subagentSearch)).toHaveValue(id);

  const count = page.context().pages().length;
  await card.getByRole('button').click({ modifiers: [modifier] });
  await expect(page.getByRole('menuitem', { name: 'Remove', exact: true })).toBeVisible();
  expect(page.context().pages()).toHaveLength(count);
  await page.keyboard.press('Escape');
  const created = await openOneTab(page, () => page.getByRole('link', { name: 'New Subagent' }).click({ modifiers: [modifier] }), '#/subagents/create');
  await expect(created.locator('.rule-editor-page')).toBeVisible();
  const name = created.locator('input[title="Short display name of the subagent in the catalog."]');
  await name.fill('Unsaved navigation draft');
  const crumb = created.locator('.hg-breadcrumbs').getByRole('link', { name: 'Subagents', exact: true });
  const listing = await openOneTab(created, () => crumb.click({ modifiers: [modifier] }), '#/subagents');
  await expect(name).toHaveValue('Unsaved navigation draft');
  await listing.close();
  await created.close();
});

test('navigation: project cards and collapsed sidebar links work in both themes and from keyboard', async ({ page, request }) => {
  test.setTimeout(120_000);
  const world = new World(request);
  const name = `tab-project-${Date.now().toString(36)}`;
  await world.withProject({ name });
  await page.goto('/#/projects');
  const card = page.getByTestId(TESTIDS.project.card).filter({ hasText: name });
  await expect(card).toBeVisible();
  const link = card.getByRole('link', { name, exact: true });
  await checkGestures(page, card.locator('.project-repository-columns'), link, `#/projects/${world.projectId}/settings`);

  for (const theme of ['light', 'dark']) {
    await page.evaluate((mode) => document.documentElement.setAttribute('data-theme', mode), theme);
    // Menu anchors cover the icon and padding through AntD's stretched hit area.
    const menuItem = page.getByRole('menuitem').filter({ has: page.getByRole('link', { name: 'Projects', exact: true }) });
    const target = await openOneTab(page, () => menuItem.click({ modifiers: [modifier], position: { x: 12, y: 12 } }), '#/projects');
    await target.close();
    const menuLink = menuItem.getByRole('link');
    await menuLink.focus();
    await page.keyboard.press('Shift+Tab');
    await page.keyboard.press('Tab');
    await expect(menuLink).toBeFocused();
    expect(await menuItem.evaluate((element) => getComputedStyle(element).outlineStyle)).not.toBe('none');
    await link.focus();
    await page.keyboard.press('Shift+Tab');
    await page.keyboard.press('Tab');
    await expect(link).toBeFocused();
    expect(await link.evaluate((element) => getComputedStyle(element).outlineStyle)).not.toBe('none');
  }
  const before = page.context().pages().length;
  await card.getByRole('button').first().click();
  const settingsItem = page.getByRole('menuitem').filter({ has: page.getByRole('link', { name: 'Project Settings', exact: true }) });
  await expect(settingsItem).toBeVisible();
  // rc-menu's focus() resolves items by this identifier, registered after mounting.
  await expect(settingsItem).toHaveAttribute('data-menu-id', /.+/);
  await page.keyboard.press('Tab');
  await expect(settingsItem).toBeFocused();
  await page.keyboard.press('Enter');
  await expect(page).toHaveURL((url) => url.hash === `#/projects/${world.projectId}/settings`);
  expect(page.context().pages()).toHaveLength(before);
});
