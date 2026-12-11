import { test, expect } from '@playwright/test';
import { World } from '../fixtures/api-world';
import { TESTIDS } from '../../frontend/src/shared/testids/testids';

// Независимый сценарий: мир строится через API, данные — только через API.
// Проверяет границу роли AUDITOR на уровне API и то, как её видит оболочка, и что
// обычному пользователю журнал закрыт полностью.
test('user-activity-auditor: аудитор видит только журнал действий, обычному пользователю журнал закрыт', async ({ browser, request }) => {
  const auditor = `auditor_${Date.now().toString(36)}`;
  const member = `member_${Date.now().toString(36)}`;
  const password = 'activity-v1-pass';
  const world = new World(request);
  let auditorToken = '';
  let memberToken = '';
  let auditorState = '';

  await test.step('Дано: аудитор и обычный пользователь команды', async () => {
    await world.withTeam();
    await world.withUser({ username: auditor, password, globalRole: 'AUDITOR' });
    await world.withUser({ username: member, password, teamRole: 'TEAM_MEMBER' });
    auditorToken = await world.userToken(auditor);
    memberToken = await world.userToken(member);
    auditorState = await world.userStorageStatePath(auditor);
  });

  await test.step('Тогда: аудитор читает журнал целиком — все пользователи, с адресами', async () => {
    const res = await request.get('/api/user-activity?types=LOGIN&limit=100', { headers: world.authHeaders(auditorToken) });
    expect(res.status()).toBe(200);
    const data = (await res.json()).data as { items: Array<{ user_id: string; ip?: string }> };
    expect(data.items.length).toBeGreaterThan(0);
    // global-setup входит администратором: его вход виден аудитору
    expect(data.items.some((item) => item.user_id === 'admin' && item.ip)).toBe(true);
  });

  await test.step('И: всё вне журнала и входа закрыто аудитору на уровне API', async () => {
    for (const path of ['/api/projects', '/api/overview', '/api/settings/runtime', '/api/settings/user-activity', '/api/admin/users']) {
      const res = await request.get(path, { headers: world.authHeaders(auditorToken) });
      expect(res.status(), `GET ${path}`).toBe(403);
    }
    const me = await request.get('/api/auth/me', { headers: world.authHeaders(auditorToken) });
    expect(me.status()).toBe(200);
    const permissions = (await me.json()).data.permissions as Record<string, boolean>;
    expect(permissions.user_activity_view).toBe(true);
    expect(permissions.catalog_view).toBe(false);
  });

  await test.step('А: обычному пользователю закрыт весь журнал — список, сводка, выгрузка и настройки событий', async () => {
    for (const path of ['/api/user-activity?limit=100', '/api/user-activity/summary', '/api/user-activity/export', '/api/settings/user-activity']) {
      const res = await request.get(path, { headers: world.authHeaders(memberToken) });
      expect(res.status(), `GET ${path}`).toBe(403);
    }
    const me = await request.get('/api/auth/me', { headers: world.authHeaders(memberToken) });
    const permissions = (await me.json()).data.permissions as Record<string, boolean>;
    expect(permissions.user_activity_view).toBe(false);
  });

  await test.step('А в интерфейсе обычный пользователь не видит ничего связанного с журналом', async () => {
    const ctx = await browser.newContext({ storageState: await world.userStorageStatePath(member) });
    const page = await ctx.newPage();
    const journalRequests: string[] = [];
    page.on('request', (req) => {
      if (new URL(req.url()).pathname.startsWith('/api/user-activity')) journalRequests.push(req.url());
    });
    try {
      await page.goto('/#/overview');
      await expect(page.locator('.hg-sider')).toBeVisible();
      // пункт меню журнала не показывается тем, кому журнал закрыт
      await expect(page.locator('.hg-sider .ant-menu-item[data-menu-id$="/user-activity"]')).toHaveCount(0);
      // прямой адрес маршрута — отказ в доступе, страница журнала не монтируется и не ходит в его API
      await page.goto('/#/user-activity');
      await expect(page.locator('.ant-result-403')).toBeVisible();
      await expect(page.getByTestId(TESTIDS.userActivity.table)).toHaveCount(0);
      expect(journalRequests).toEqual([]);
    } finally {
      await ctx.close();
    }
  });

  await test.step('А в интерфейсе у аудитора один пункт меню, чужой маршрут возвращает его в журнал', async () => {
    const ctx = await browser.newContext({ storageState: auditorState });
    const page = await ctx.newPage();
    // Ассистент монтируется глобально; для аудитора он не монтируется вовсе — иначе его
    // фоновая подписка стучится в закрытый для роли API и переподключается по 403 бесконечно
    const assistantRequests: string[] = [];
    page.on('request', (req) => {
      if (new URL(req.url()).pathname.startsWith('/api/assistant/')) assistantRequests.push(req.url());
    });
    try {
      await page.goto('/#/overview');
      await expect(page).toHaveURL(/#\/user-activity/);
      await expect(page.locator('.hg-sider .ant-menu-item')).toHaveCount(1);
      await expect(page.getByTestId(TESTIDS.userActivity.table)).toBeVisible();
      await expect(page.getByTestId(TESTIDS.assistant.launcher)).toHaveCount(0);

      // Все фильтры — в панели действий шапки, как на остальных экранах; переключателя «Все / Мои» нет
      const header = page.locator('#hg-header-actions-root');
      for (const control of [TESTIDS.userActivity.search, TESTIDS.userActivity.typeSelect, TESTIDS.userActivity.resultSelect]) {
        await expect(header.getByTestId(control)).toBeVisible();
      }
      // поле поиска одно, и имя пользователя ищется через него: отдельного поля «Пользователь» нет
      await expect(header.getByRole('textbox', { name: /User, entity, IP|Пользователь, сущность, IP/ })).toHaveCount(1);
      await expect(header.getByRole('textbox', { name: /^(User|Пользователь)$/ })).toHaveCount(0);
      await expect(header.getByRole('radio')).toHaveCount(0);
      // Быстрые фильтры и действия над списком — строкой инструментов внутри карточки таблицы
      const tableCard = page.getByTestId(TESTIDS.userActivity.tableCard);
      await expect(tableCard.getByTestId(TESTIDS.userActivity.presets)).toBeVisible();
      await expect(tableCard.getByTestId(TESTIDS.userActivity.exportCsv)).toBeVisible();
      await expect(header.getByTestId(TESTIDS.userActivity.presets)).toHaveCount(0);
      await expect(header.getByTestId(TESTIDS.userActivity.exportCsv)).toHaveCount(0);
      const presetRequest = page.waitForResponse((res) => res.url().includes('/api/user-activity?') && res.url().includes('from='));
      await tableCard.getByTestId(TESTIDS.userActivity.preset('lastHour')).click();
      await presetRequest;
      // собственный вход аудитора попал в журнал (список приходит после дебаунса)
      await expect(page.getByTestId(TESTIDS.userActivity.row).filter({ hasText: auditor }).first()).toBeVisible();

      await page.goto('/#/projects');
      await expect(page).toHaveURL(/#\/user-activity/);
      await expect(page.getByTestId(TESTIDS.userActivity.table)).toBeVisible();
      expect(assistantRequests).toEqual([]);
    } finally {
      await ctx.close();
    }
  });
});
