import { test, expect } from '@playwright/test';
import { World } from '../fixtures/api-world';
import { TESTIDS } from '../../../frontend/src/shared/testids/testids';

// Независимый сценарий: мир строится через API, данные — только через API.
// Проверяет границу роли AUDITOR на уровне API и то, как её видит оболочка, и что
// обычному пользователю журнал закрыт полностью. Администратору без роли аудитора сервер
// отдаёт только факт записи событий: кто и над чем действовал, откуда и что изменилось — видит аудитор.

/** Ячейки строки CSV-выгрузки журнала: разделитель «;», кавычки по RFC 4180, файл начинается с BOM. */
function csvCells(line: string): string[] {
  const text = line.replace(/^\uFEFF/, '');
  const cells: string[] = [];
  let cell = '';
  let quoted = false;
  for (let i = 0; i < text.length; i += 1) {
    const char = text[i]!;
    if (quoted) {
      // кавычка внутри закавыченной ячейки удвоена
      if (char === '"' && text[i + 1] === '"') {
        cell += '"';
        i += 1;
      } else if (char === '"') {
        quoted = false;
      } else {
        cell += char;
      }
    } else if (char === '"') {
      quoted = true;
    } else if (char === ';') {
      cells.push(cell);
      cell = '';
    } else {
      cell += char;
    }
  }
  cells.push(cell);
  return cells;
}

/** Ушёл ли запрос или адрес с фильтром контекста — поиском или выборкой по пользователю, проекту и сущности. */
function hasContextFilter(url: string): boolean {
  return /[?&](q|user|project_id|entity_type|entity_id)=/.test(url);
}

test('user-activity-auditor: аудитор видит только журнал действий, обычному пользователю журнал закрыт, администратору без роли аудитора — только факт записи', async ({ browser, request, storageState }) => {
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
    // у аудитора страница с контекстом: отметки masked у неё нет
    expect(data).not.toHaveProperty('masked');
  });

  await test.step('Карточка записи читается по номеру строки, субъекты для фильтра — только аудитору', async () => {
    const listed = await request.get('/api/user-activity?types=LOGIN&limit=1', { headers: world.authHeaders(auditorToken) });
    const seq = ((await listed.json()).data as { items: Array<{ seq?: number }> }).items[0]?.seq;
    expect(seq).toBeTruthy();
    // аудитору карточка приходит целиком — та же запись, что в списке
    const card = await request.get(`/api/user-activity/${seq}`, { headers: world.authHeaders(auditorToken) });
    expect(card.status()).toBe(200);
    expect(await card.json()).toMatchObject({ data: { seq, user_id: expect.any(String) } });
    // субъекты берутся из записанных событий; администратору без роли аудитора выбор субъекта закрыт
    const actors = await request.get('/api/user-activity/actors?q=adm', { headers: world.authHeaders(auditorToken) });
    expect(actors.status()).toBe(200);
    expect(((await actors.json()).data as Array<{ user_id: string }>)
      .map((actor) => actor.user_id)).toContain('admin');
    expect((await request.get('/api/user-activity/actors?q=adm', { headers: world.authHeaders() })).status()).toBe(403);
  });

  await test.step('А администратору без роли аудитора сервер отдаёт только факт записи: фильтры контекста закрыты, выгрузка с пометкой', async () => {
    const adminHeaders = world.authHeaders();
    // поиск и выборка по пользователю, проекту и сущности отвечают на вопрос «кто и над чем» — иначе маскировка
    // строк обходилась бы выборкой; список и выгрузка отвечают 403 forbidden
    for (const query of ['user=admin', 'q=admin', 'project_id=00000000-0000-0000-0000-000000000001', 'entity_type=user', 'entity_id=admin']) {
      for (const path of ['/api/user-activity', '/api/user-activity/export']) {
        const res = await request.get(`${path}?${query}`, { headers: adminHeaders });
        expect(res.status(), `GET ${path}?${query}`).toBe(403);
        expect(((await res.json()) as { error?: { code?: string } }).error?.code).toBe('forbidden');
      }
    }

    // тип, результат и время говорят о самом событии — эти фильтры открыты
    const list = await request.get('/api/user-activity?types=LOGIN&page=0', { headers: adminHeaders });
    expect(list.status()).toBe(200);
    const data = (await list.json()).data as { masked?: boolean; items: Array<Record<string, unknown>> };
    expect(data.masked).toBe(true);
    expect(data.items.length).toBeGreaterThan(0);
    for (const item of data.items) {
      // факт записи — когда, какое событие и с каким результатом
      expect(item.occurred_at, 'occurred_at').toBeTruthy();
      expect(item.event_type, 'event_type').toBe('LOGIN');
      expect(typeof item.result, 'result').toBe('string');
      // контекста и данных в строке нет вовсе — не пустые и не затёртые, а отсутствующие
      for (const field of ['user_id', 'username_snapshot', 'ip', 'user_agent', 'entity_type', 'entity_id', 'project_id', 'details', 'session_id', 'error_message',
        'seq', 'error_code', 'is_scheduled', 'coalesce_count', 'schema_version']) {
        expect(item, `поле ${field}`).not.toHaveProperty(field);
      }
    }

    // выгрузка: та же шапка CSV, столбцы контекста и данных — с отметкой [masked], о чём говорит заголовок ответа
    const masked = await request.get('/api/user-activity/export?types=LOGIN', { headers: adminHeaders });
    expect(masked.status()).toBe(200);
    expect(masked.headers()['x-export-masked']).toBe('true');
    const maskedLines = (await masked.text()).split('\r\n').filter((line) => line !== '');
    const header = csvCells(maskedLines[0]!);
    expect(header).toEqual([
      'occurred_at', 'seq', 'user_id', 'username_snapshot', 'event_type', 'category', 'action', 'entity_type', 'entity_id',
      'entity_title', 'project_id', 'result', 'error_code', 'ip', 'user_agent', 'http_method', 'http_path', 'status_code',
      'on_behalf_of', 'is_scheduled', 'coalesce_count', 'details_json', 'request_id', 'session_id', 'auth_method',
      'source_node', 'error_message', 'schema_version',
    ]);
    const cell = (line: string, column: string): string => csvCells(line)[header.indexOf(column)]!;
    expect(maskedLines.length).toBeGreaterThan(1);
    for (const line of maskedLines.slice(1)) {
      for (const column of ['user_id', 'username_snapshot', 'ip', 'entity_id', 'project_id', 'details_json', 'error_message']) {
        expect(cell(line, column), `${column} в строке выгрузки`).toBe('[masked]');
      }
      expect(cell(line, 'event_type')).toBe('LOGIN');
      // номер строки — навигация списка, читателю без контекста не отдаётся
      expect(cell(line, 'seq')).toBe('[masked]');
    }

    // у аудитора той же шапки файл с контекстом и данными, и заголовка о маскировке нет
    const whole = await request.get('/api/user-activity/export?types=LOGIN', { headers: world.authHeaders(auditorToken) });
    expect(whole.status()).toBe(200);
    expect(whole.headers()['x-export-masked']).toBeUndefined();
    const wholeLines = (await whole.text()).split('\r\n').filter((line) => line !== '');
    expect(csvCells(wholeLines[0]!)).toEqual(header);
    // вход администратора из global-setup — в файле с его именем и адресом
    expect(wholeLines.slice(1).some((line) => cell(line, 'user_id') === 'admin' && cell(line, 'ip') !== '' && cell(line, 'ip') !== '[masked]'))
      .toBe(true);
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
      // аудитор видит журнал с контекстом: объяснения о режиме без контекста у него нет
      await expect(page.getByTestId(TESTIDS.userActivity.alertMasked)).toHaveCount(0);

      // Все фильтры — в панели действий шапки, как на остальных экранах; переключателя «Все / Мои» нет
      const header = page.locator('#hg-header-actions-root');
      for (const control of [
        TESTIDS.userActivity.search, TESTIDS.userActivity.userSelect,
        TESTIDS.userActivity.typeSelect, TESTIDS.userActivity.resultSelect,
      ]) {
        await expect(header.getByTestId(control)).toBeVisible();
      }
      // Поле свободного поиска одно; пользователь выбирается отдельным фильтром — Select с подсказками.
      // Поле поиска названо для экранного диктора (aria-label), а что оно ищет — перечисляет заполнитель;
      // фильтр по пользователю — тоже Select (combobox), а не второе текстовое поле с именем «Пользователь»
      const searchField = header.getByTestId(TESTIDS.userActivity.search);
      await expect(searchField).toHaveAccessibleName(/Search the journal|Поиск по журналу/);
      await expect(searchField).toHaveAttribute('placeholder', /User, entity, IP|Пользователь, сущность, IP/);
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

  await test.step('А в интерфейсе администратор без роли аудитора видит только факт записи: баннер, без поиска, «Скрыто» в колонке «Кто»', async () => {
    // storageState — вход администратора из global-setup: глобальная роль ADMIN, без роли аудитора
    const ctx = await browser.newContext({ storageState });
    const page = await ctx.newPage();
    const journalRequests: string[] = [];
    const refused: string[] = [];
    page.on('request', (req) => {
      const url = new URL(req.url());
      if (url.pathname === '/api/user-activity') journalRequests.push(url.search);
    });
    page.on('response', (res) => {
      if (new URL(res.url()).pathname.startsWith('/api/user-activity') && res.status() === 403) refused.push(res.url());
    });
    try {
      // чужая ссылка — выборка по пользователю и поиском: администратору эти фильтры сервер закрыл,
      // страница снимает их до запроса и заменяет адрес, а не уходит в 403
      await page.goto('/#/user-activity?user=admin&q=admin&types=LOGIN');
      await expect(page.getByTestId(TESTIDS.userActivity.table)).toBeVisible();
      await expect(page).toHaveURL(/#\/user-activity\?types=LOGIN$/);

      // страница объясняет у таблицы, что виден только факт записи
      const banner = page.getByTestId(TESTIDS.userActivity.alertMasked);
      await expect(banner).toBeVisible();
      await expect(banner).toContainText(/only the fact that events were recorded|только факт записи событий/);
      // свободного поиска нет — ни в шапке, ни на странице
      const header = page.locator('#hg-header-actions-root');
      await expect(header.getByTestId(TESTIDS.userActivity.search)).toHaveCount(0);
      await expect(page.getByTestId(TESTIDS.userActivity.search)).toHaveCount(0);
      // фильтры самого события, быстрые фильтры и выгрузка на месте
      await expect(header.getByTestId(TESTIDS.userActivity.typeSelect)).toBeVisible();
      await expect(header.getByTestId(TESTIDS.userActivity.resultSelect)).toBeVisible();
      const tableCard = page.getByTestId(TESTIDS.userActivity.tableCard);
      await expect(tableCard.getByTestId(TESTIDS.userActivity.presets)).toBeVisible();
      await expect(tableCard.getByTestId(TESTIDS.userActivity.exportCsv)).toBeVisible();
      await expect(page.getByTestId(TESTIDS.userActivity.scopeFilters)).toHaveCount(0);

      // в колонке «Кто» — «Скрыто» (колонка находится по шапке «Пользователь»), а не пустая ячейка,
      // которая читалась бы как системное событие
      const table = page.getByTestId(TESTIDS.userActivity.table);
      const whoColumn = await table.locator('thead th').evaluateAll((ths) => ths
        .findIndex((th) => /^(User|Пользователь)$/.test(th.textContent?.trim() ?? '')));
      expect(whoColumn).toBeGreaterThan(0);
      const rows = table.getByTestId(TESTIDS.userActivity.row);
      await expect(rows.first()).toBeVisible();
      for (const row of await rows.all()) {
        await expect(row.locator('td').nth(whoColumn)).toContainText(/Hidden|Скрыто/);
      }
      // среди входов есть вход самого администратора — его имени в таблице нет
      await expect(rows.filter({ hasText: 'admin' })).toHaveCount(0);

      // карточка события — о том же: заголовок — тип, «Кто» — «Скрыто», то же объяснение
      await rows.first().click();
      const drawer = page.getByTestId(TESTIDS.userActivity.drawer);
      await expect(drawer).toBeVisible();
      await expect(drawer.getByTestId(TESTIDS.userActivity.drawerAlertMasked)).toBeVisible();
      await expect(drawer).not.toContainText('admin');
      await expect(drawer.getByTestId(TESTIDS.userActivity.history('entity'))).toHaveCount(0);

      // журнал читался фильтрами самого события — без фильтров контекста из ссылки и без отказов
      expect(journalRequests.length).toBeGreaterThan(0);
      expect(journalRequests.every((search) => !hasContextFilter(search))).toBe(true);
      expect(journalRequests.at(-1)).toBe('?types=LOGIN&page=0');
      expect(refused).toEqual([]);
    } finally {
      await ctx.close();
    }
  });
});
