import { test, expect } from '@playwright/test';
import { World } from '../fixtures/api-world';
import { TESTIDS } from '../../../frontend/src/shared/testids/testids';

test('gate-rbac-inbox: PRODUCT_OWNER и admin видят гейт, TEAM_MEMBER без разрешённой роли — нет', async ({ browser, request }) => {
  const poUsername = `po_v2_${Date.now().toString(36)}`;
  const memberUsername = `member_v2_${Date.now().toString(36)}`;
  const world = new World(request);
  let poState = '';
  let poToken = '';
  let memberToken = '';

  await test.step('Дано: ран smoke-flow на human_input и PRODUCT_OWNER с TEAM_MEMBER в той же команде', async () => {
    await world.launchSmokeRun();
    await world.withUser({ username: poUsername, password: 'po-v2-pass', teamRole: 'PRODUCT_OWNER' });
    await world.withUser({ username: memberUsername, password: 'member-v2-pass', teamRole: 'TEAM_MEMBER' });
    poState = await world.userStorageStatePath(poUsername);
    poToken = await world.userToken(poUsername);
    memberToken = await world.userToken(memberUsername);
  });

  await test.step('Тогда (positive control): PRODUCT_OWNER видит свой гейт в инбоксе через API', async () => {
    await expect
      .poll(async () => (await world.gatesInbox(poToken)).some((g) => g.run_id === world.runId), { timeout: 20000 })
      .toBe(true);
  });

  await test.step('И: TEAM_MEMBER без разрешённой роли не видит гейт в инбоксе', async () => {
    const memberInbox = await world.gatesInbox(memberToken);
    expect(memberInbox.some((g) => g.run_id === world.runId)).toBe(false);
  });

  await test.step('А admin видит гейт благодаря операторским правам без team-роли', async () => {
    const adminInbox = await world.gatesInbox();
    expect(adminInbox.some((g) => g.run_id === world.runId)).toBe(true);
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
