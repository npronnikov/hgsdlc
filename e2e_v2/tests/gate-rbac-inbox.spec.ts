import { test, expect } from '@playwright/test';
import { World } from '../fixtures/api-world';
import { TESTIDS } from '../../frontend2/src/shared/testids/testids';

test('gate-rbac-inbox: PRODUCT_OWNER видит свой гейт в инбоксе, admin без роли — нет', async ({ browser, request }) => {
  const poUsername = `po-v2-${Date.now().toString(36)}`;
  const world = new World(request);
  let poState = '';
  let poToken = '';

  await test.step('Дано: ран smoke-flow на human_input и пользователь с ролью PRODUCT_OWNER', async () => {
    await world.launchSmokeRun();
    await world.withUser({ username: poUsername, password: 'po-v2-pass', teamRole: 'PRODUCT_OWNER' });
    poState = await world.userStorageStatePath(poUsername);
    poToken = await world.userToken(poUsername);
  });

  await test.step('Тогда (positive control): PRODUCT_OWNER видит свой гейт в инбоксе через API', async () => {
    await expect
      .poll(async () => (await world.gatesInbox(poToken)).some((g) => g.run_id === world.runId), { timeout: 20000 })
      .toBe(true);
  });

  await test.step('И: admin без team-роли не видит гейт в инбоксе (gate уже живёт — проверка осмыслена)', async () => {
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
