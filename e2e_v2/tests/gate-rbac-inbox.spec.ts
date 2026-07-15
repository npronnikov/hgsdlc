import { test, expect } from '@playwright/test';
import { World } from '../fixtures/api-world';
import { TESTIDS } from '../../frontend/src/testids';

test('gate-rbac-inbox @fast: PRODUCT_OWNER видит свой гейт в инбоксе, admin без роли — нет', async ({ browser, request }) => {
  const poUsername = `po-v2-${Date.now().toString(36)}`;
  const world = new World(request);
  let poState = '';

  await test.step('Дано: ран smoke-flow на human_input и пользователь с ролью PRODUCT_OWNER', async () => {
    await world.launchSmokeRun();
    await world.withUser({ username: poUsername, password: 'po-v2-pass', teamRole: 'PRODUCT_OWNER' });
    poState = await world.userStorageStatePath(poUsername);
  });

  await test.step('Тогда: admin без team-роли не видит гейт в инбоксе', async () => {
    const adminInbox = await world.gatesInbox();
    expect(adminInbox.find((g) => g.run_id === world.runId)).toBeFalsy();
  });

  await test.step('А PRODUCT_OWNER находит свой гейт поиском и открывает его', async () => {
    const ctx = await browser.newContext({ storageState: poState });
    const page = await ctx.newPage();
    await page.goto('/#/gates-inbox');
    await page.getByTestId(TESTIDS.gatesInbox.search).fill(world.runId!);
    const row = page.getByTestId(TESTIDS.gatesInbox.row).filter({ hasText: world.runId! });
    await expect(row).toBeVisible({ timeout: 30000 });
    await row.click();
    await page.waitForURL(/#\/gate-input\?/, { timeout: 30000 });
    await ctx.close();
  });
});
