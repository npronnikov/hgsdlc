import { expect, test, type APIRequestContext, type Page } from '@playwright/test';
import { World } from '../fixtures/api-world';

const leaveDialog = (page: Page) => page.getByRole('dialog', { name: 'Leave the flow editor?' });
const flowsLink = (page: Page) => page.locator('.hg-breadcrumbs').getByRole('link', { name: 'Flows', exact: true });
const saveButton = (page: Page) => page.getByRole('button', { name: 'Save', exact: true });

async function assumeInitialSetupComplete(page: Page) {
  await page.route('**/api/settings/first-run', (route) => route.fulfill({
    json: { status: 'ok', data: {
      scm_configured: true, agent_configured: true, catalog_empty: false, compatible_flow: true,
    } },
  }));
}

async function openDraft(page: Page, request: APIRequestContext, fixture: string) {
  const world = await new World(request).importFlow(fixture);
  const id = world.flowCanonicalName!.split('@')[0];
  await page.goto('/#/flows/' + id);
  await page.getByRole('button', { name: /^Actions/ }).click();
  await page.getByRole('menuitem', { name: /Edit/ }).click();
  await expect(saveButton(page)).toBeVisible();
  return id;
}

function waitForSave(page: Page, id: string) {
  return page.waitForResponse(response => new URL(response.url()).pathname === `/api/flows/${id}/save`
    && response.request().method() === 'POST');
}

test('a native hash change can be cancelled and retried without losing the draft or its history', async ({ page }) => {
  await page.goto('/#/flows');
  await page.getByRole('link', { name: 'New Flow' }).click();
  const id = page.getByRole('textbox', { name: 'Flow ID' });
  await id.fill('unsaved-hash-edit');
  const projects = '/#/projects';
  await page.goto(projects);
  const dialog = leaveDialog(page);
  await expect(dialog).toBeVisible();
  await dialog.getByRole('button', { name: 'Keep editing' }).click();
  await expect(page).toHaveURL(/#\/flows\/create$/);
  await expect(id).toHaveValue('unsaved-hash-edit');

  await page.goto(projects);
  await dialog.getByRole('button', { name: 'Discard changes' }).click();
  await expect(page).toHaveURL(/#\/projects$/);
  await expect(page.getByRole('button', { name: /New project/ })).toBeVisible();
  await page.goBack();
  await expect(id).toHaveValue('');
  await page.goBack();
  await expect(page).toHaveURL(/#\/flows(?:\?|$)/);
});

test('rapid native hash changes restore the draft on cancel and replay the full traversal on discard', async ({ page }) => {
  await assumeInitialSetupComplete(page);
  await page.goto('/#/flows');
  await page.getByRole('link', { name: 'New Flow' }).click();
  const id = page.getByRole('textbox', { name: 'Flow ID' });
  await id.fill('rapid-hash-edit');
  const editorUrl = page.url();
  const changeHashes = () => page.evaluate(() => {
    location.hash = '#/projects';
    location.hash = '#/overview';
  });

  await changeHashes();
  const dialog = leaveDialog(page);
  await dialog.getByRole('button', { name: 'Keep editing' }).click();
  await expect(page).toHaveURL(editorUrl);
  await expect(id).toHaveValue('rapid-hash-edit');

  await changeHashes();
  await dialog.getByRole('button', { name: 'Discard changes' }).click();
  await expect(page).toHaveURL(/#\/overview$/);
  await expect(id).toBeHidden();
  await page.goBack();
  await expect(page.getByRole('button', { name: /New project/ })).toBeVisible();
  await page.goBack();
  await expect(page).toHaveURL(editorUrl);
  await expect(id).toHaveValue('');
});

test('cancelling a native hash replacement preserves the editor entry and confirming replaces it', async ({ page }) => {
  await page.goto('/#/flows?codingAgent=claude');
  const create = page.getByRole('link', { name: 'New Flow' });
  await expect(create).toBeVisible();
  const catalogUrl = page.url();
  await create.click();
  const id = page.getByRole('textbox', { name: 'Flow ID' });
  await id.fill('unsaved-replace');
  const editorUrl = page.url();
  await page.evaluate(() => location.replace('#/projects'));
  const dialog = leaveDialog(page);
  await dialog.getByRole('button', { name: 'Keep editing' }).click();
  await expect(page).toHaveURL(editorUrl);
  await expect(id).toHaveValue('unsaved-replace');

  await page.evaluate(() => location.replace('#/projects'));
  await dialog.getByRole('button', { name: 'Discard changes' }).click();
  await expect(page.getByRole('button', { name: /New project/ })).toBeVisible();
  await expect(page).toHaveURL(/#\/projects$/);
  await page.goBack();
  await expect(page).toHaveURL(catalogUrl);
  await expect(create).toBeVisible();
});

test.describe('logout with an unsaved draft', () => {
  test.use({ storageState: { cookies: [], origins: [] } });

  test('keeps the session on cancel and logs out once on discard', async ({ page }) => {
    await assumeInitialSetupComplete(page);
    await page.goto('/#/login');
    await page.getByLabel('Username').fill(process.env.E2E_USER || 'admin');
    await page.getByLabel('Password').fill(process.env.E2E_PASSWORD || 'admin');
    await page.getByRole('button', { name: 'Sign in' }).click();
    await expect(page).toHaveURL(/#\/overview$/);
    await page.goto('/#/flows/create');
    const id = page.getByRole('textbox', { name: 'Flow ID' });
    await id.fill('unsaved-logout');
    let logoutRequests = 0;
    page.on('request', req => {
      if (new URL(req.url()).pathname === '/api/auth/logout') logoutRequests++;
    });
    const chooseLogout = async () => {
      await page.locator('.profile-menu-trigger').hover();
      await page.getByRole('menuitem', { name: /\bLogout$/ }).click();
    };
    await chooseLogout();
    const dialog = leaveDialog(page);
    await dialog.getByRole('button', { name: 'Keep editing' }).click();
    await expect(page).toHaveURL(/#\/flows\/create$/);
    await expect(id).toHaveValue('unsaved-logout');
    expect(logoutRequests).toBe(0);
    await chooseLogout();
    await dialog.getByRole('button', { name: 'Discard changes' }).click();
    await expect(page.getByRole('button', { name: 'Sign in' })).toBeVisible();
    await expect(page).toHaveURL(/#\/login$/);
    expect(logoutRequests).toBe(1);
  });
});

test('an unfinished custom handler survives cancelled navigation', async ({ page, request }) => {
  await openDraft(page, request, 'smoke');
  await page.getByRole('button', { name: /Add handler$/ }).click();
  const name = page.getByTitle('Custom route name, e.g. on_rework', { exact: true }).last();
  await name.fill('on_review_branch');
  await flowsLink(page).click();
  const dialog = leaveDialog(page);
  await dialog.getByRole('button', { name: 'Keep editing' }).click();
  await expect(name).toHaveValue('on_review_branch');
  await flowsLink(page).click();
  await dialog.getByRole('button', { name: 'Discard changes' }).click();
  await expect(page).toHaveURL(/#\/flows(?:\?|$)/);
});

test('normalized catalog fields finish the save and allow navigation', async ({ page, request }) => {
  const id = await openDraft(page, request, 'stderr-smoke');
  await page.getByText('Flow settings', { exact: true }).click();
  const team = page.getByTitle('Owner team code for this flow.', { exact: true });
  await team.fill('  review-team  ');
  const response = waitForSave(page, id);
  await saveButton(page).click();
  expect((await response).ok()).toBe(true);
  await expect(team).toHaveValue('review-team');
  await expect(saveButton(page)).toBeHidden();
  await flowsLink(page).click();
  await expect(page).toHaveURL(/#\/flows(?:\?|$)/);
});

test('a YAML comment entered during a save can be kept and saved', async ({ page, request }) => {
  const id = await openDraft(page, request, 'stderr-smoke');
  await page.getByText('Flow settings', { exact: true }).click();
  const title = page.getByTitle('Short display name of the flow.', { exact: true });
  const originalTitle = await title.inputValue();
  await page.getByRole('tab', { name: 'YAML' }).click();
  const lines = page.locator('.monaco-editor .view-lines').first();
  await expect(lines).toContainText('id:');
  let release!: () => void;
  const held = new Promise<void>(resolve => { release = resolve; });
  const path = `/api/flows/${id}/save`;
  await page.route('**' + path, async route => {
    const response = await route.fetch();
    await held;
    await route.fulfill({ response });
  }, { times: 1 });
  const submitted = page.waitForRequest(req => new URL(req.url()).pathname === path && req.method() === 'POST');
  const firstSave = waitForSave(page, id);
  const comment = '# pending comment';
  try {
    await saveButton(page).click();
    await submitted;
    await lines.click({ position: { x: 20, y: 10 } });
    await page.keyboard.press('Control+Home');
    await page.keyboard.press('Home');
    await page.keyboard.insertText(comment + '\n');
    // Observe two auto-applications in the inspector. The graph matches the
    // original again when the response arrives, with only the comment added.
    const titleLine = lines.locator('.view-line').filter({ hasText: /^title:/ }).first();
    await titleLine.click({ position: { x: 1, y: 6 } });
    await page.keyboard.press('Home');
    for (const _ of 'title: ') await page.keyboard.press('ArrowRight');
    await page.keyboard.insertText('X');
    await expect(title).toHaveValue('X' + originalTitle);
    await page.keyboard.press('Backspace');
    await expect(title).toHaveValue(originalTitle);
  } finally {
    release();
  }
  expect((await firstSave).ok()).toBe(true);
  await flowsLink(page).click();
  await leaveDialog(page).getByRole('button', { name: 'Keep editing' }).click();
  const secondSave = waitForSave(page, id);
  await saveButton(page).click();
  const saved = await secondSave;
  expect(saved.ok()).toBe(true);
  expect((await saved.json()).data.flow_yaml).toContain(comment);
  await flowsLink(page).click();
  await expect(page).toHaveURL(/#\/flows(?:\?|$)/);
});
