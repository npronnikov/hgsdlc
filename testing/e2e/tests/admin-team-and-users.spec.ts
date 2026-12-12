import { test, expect } from '@playwright/test';
import { World } from '../fixtures/api-world';
import { AdminUsersPage } from '../pages/AdminUsersPage';
import { TESTIDS } from '../../../frontend/src/shared/testids/testids';

test('admin/team-and-users: команда и пользователь создаются в админке', async ({ page, request }) => {
  const world = new World(request);
  const stamp = Date.now().toString(36);
  const teamName = `e2e-team-${stamp}`;
  const username = `e2euser_${stamp}`;
  const admin = new AdminUsersPage(page);

  await test.step('Дано: открыта админка пользователей', async () => {
    await admin.open();
  });

  await test.step('Когда: оператор создаёт команду', async () => {
    await admin.clickNewTeam();
    const dialog = admin.dialog();
    await dialog.getByLabel('Name').fill(teamName);
    await dialog.getByRole('button', { name: 'Create' }).click();
  });

  await test.step('Тогда: команда появляется в каталоге и в API', async () => {
    await expect.poll(async () => (await world.listTeams()).some((t) => t.name === teamName), { timeout: 15000 }).toBe(true);
    await expect(admin.teamCardByName(teamName)).toBeVisible({ timeout: 15000 });
  });

  await test.step('Когда: оператор создаёт пользователя в этой команде', async () => {
    await admin.clickNewUser();
    const dialog = admin.dialog();
    await dialog.getByLabel('Username').fill(username);
    await dialog.getByLabel('Display name').fill(username);
    await dialog.getByLabel('Password').fill('e2e-user-pass');
    await admin.choose(TESTIDS.admin.accountTypeSelect, 'Team');
    await admin.choose(TESTIDS.admin.teamRoleSelect, 'TEAM_MEMBER');
    await admin.choose(TESTIDS.admin.teamSelect, teamName);
    await dialog.getByRole('button', { name: 'Create' }).click();
  });

  await test.step('Тогда: пользователь создан с ролью TEAM_MEMBER и виден в UI', async () => {
    await expect.poll(async () => (await world.listUsers()).some((u) => u.username === username), { timeout: 15000 }).toBe(true);
    const user = (await world.listUsers()).find((u) => u.username === username);
    expect(user?.team_role).toBe('TEAM_MEMBER');
    await admin.teamCardByName(teamName).click();
    await expect(admin.userRowByUsername(username)).toBeVisible({ timeout: 15000 });
  });
});
