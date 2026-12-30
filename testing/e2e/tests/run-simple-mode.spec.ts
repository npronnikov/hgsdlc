import { expect, test, type Page } from '@playwright/test';
import { writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { World } from '../fixtures/api-world';
import { AssistantConsole } from '../pages/AssistantConsole';
import { RunConsolePage } from '../pages/RunConsolePage';
import { TESTIDS } from '../../../frontend/src/shared/testids/testids';

const lightCodeBackground = 'rgb(242, 244, 248)';

async function expectPlainStatus(page: Page, card: 'simple-summary' | 'simple-error') {
  for (const id of [card, TESTIDS.run.status]) {
    const status = page.getByTestId(id);
    await expect(status).toHaveCSS('background-image', 'none');
    await expect(status).toHaveCSS('background-color', 'rgba(0, 0, 0, 0)');
  }
}

test.use({ viewport: { width: 1536, height: 1050 } });
test.beforeEach(async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('hg-i18n-lang', 'ru');
    Object.defineProperty(navigator, 'clipboard', {
      value: { writeText: async (value: string) => { sessionStorage.setItem('test-log', value); } },
    });
  });
});

async function failureEvents(world: World, request: Page['request'], nodeId: string, code: string) {
  const headers = world.authHeaders();
  const base = '/api/runs/' + world.runId;
  const attempts = await request.get(base + '/nodes', { headers });
  expect(attempts.ok()).toBe(true);
  const rows: { node_id: string; node_execution_id: string; status: string; error_code: string }[] =
    (await attempts.json()).data;
  const failed = rows.find(row => row.node_id === nodeId && row.status === 'failed');
  expect(failed?.error_code).toBe(code);
  const diagnosis = await request.get(base + '/diagnosis', { headers });
  expect(diagnosis.ok()).toBe(true);
  expect((await diagnosis.json()).data).toMatchObject({ execution: failed!.node_execution_id, code });
  const events = (await world.listAudit()).filter(event =>
    'node_execution_id' in event && event.node_execution_id === failed!.node_execution_id);
  expect(events.map(event => event.event_type)).toContain('node_execution_failed');
  return events;
}

test('Simple Mode — выполнение, лог, согласование, возврат к графу и результат', async ({ request, page }) => {
  test.setTimeout(90_000);
  const world = new World(request);
  await world.withProject({ name: 'Orders Web', alias: 'orders-web' });
  await world.publishFlow('orders-csv');
  await world.launchRun({ debugMode: false, featureRequest: 'Добавить экспорт заказов в CSV с фильтром по статусу. Кириллица должна корректно открываться в Excel.' });
  await page.goto('/#/run-console?runId=' + world.runId + '&view=simple');
  const assistant = new AssistantConsole(page);
  const input = page.getByTestId(TESTIDS.assistant.input);
  const simple = page.getByTestId('simple-run');
  const lines = page.getByTestId('simple-line');
  await expect(simple).toBeVisible();
  await expect(assistant.panel()).toBeHidden();
  await assistant.open();
  await expect(lines).toHaveCount(8, { timeout: 14_000 });
  await expect(lines.first()).toContainText('orders=493');
  const summary = simple.getByTestId('simple-summary');
  const log = summary.getByTestId('simple-log');
  const status = summary.getByText('Всё идёт по плану. От вас ничего не требуется.');
  await expect(log).toContainText('8 из 500 строк');
  await expectPlainStatus(page, 'simple-summary');
  await expect(log.locator('.simple-lines')).toHaveCSS('background-color', lightCodeBackground);
  const statusBox = (await status.boundingBox())!;
  expect((await log.boundingBox())!.y).toBeGreaterThanOrEqual(statusBox.y + statusBox.height);
  await expect(input).toBeVisible();
  const divider = page.getByTestId(TESTIDS.assistant.divider);
  await expect(divider).toHaveAttribute('aria-valuenow', '70');
  const middle = (await divider.boundingBox())!;
  const taskBox = (await simple.getByTestId('simple-task').boundingBox())!;
  const inputBox = (await input.boundingBox())!;
  expect(taskBox.x + taskBox.width).toBeLessThan(middle.x);
  expect(inputBox.x).toBeGreaterThan(middle.x + middle.width);
  const sendBox = (await page.getByTestId(TESTIDS.assistant.send).boundingBox())!;
  expect(inputBox.y + inputBox.height).toBeLessThanOrEqual(sendBox.y);
  expect(sendBox.x).toBeGreaterThan(inputBox.x);
  const requestHeading = simple.getByTestId('simple-request');
  const clipped = await requestHeading.evaluate(el => el.scrollHeight > el.clientHeight + 1);
  await expect(page.getByTestId('simple-expand-request')).toHaveCount(clipped ? 1 : 0);
  await page.getByTestId('simple-params').click();
  await expect(page.getByTestId('simple-task')).toContainText('Orders Web');
  await page.getByTestId('simple-params').click();
  await log.getByTestId('simple-collapse').click();
  await expect(lines).toHaveCount(0);
  await expect(log).toContainText('Строк в логе · 500');
  await expect(log).not.toContainText('orders=');
  await expect(status).toBeVisible();
  await log.getByTestId('simple-expand').click();
  const rendered = log.locator('.view-lines');
  await expect(log).toContainText('500');
  await expect(rendered).toContainText('orders=500');
  const lastLine = rendered.locator('.view-line > span').filter({ hasText: 'orders=500' });
  await expect(lastLine).toBeInViewport({ ratio: 0.95 });
  await expect(log.locator('.monaco-editor .lines-content')).toHaveCSS('background-color', lightCodeBackground);
  await expect(log.locator('.monaco-editor .margin:not(.textAreaCover)')).toHaveCSS('background-color', lightCodeBackground);
  await expect(input).toBeInViewport();
  await expect(status).toBeInViewport();
  expect((await log.locator('.monaco-editor').boundingBox())!.height).toBeGreaterThan(420);
  expect(await rendered.locator('.view-line').count()).toBeLessThan(500);
  await simple.getByText('В начало').click();
  await expect(rendered).toContainText(/orders=1\s/);
  const jump = log.getByRole('button', { name: 'В конец лога' });
  await jump.click();
  await expect(lastLine).toBeInViewport({ ratio: 0.95 });
  await expect(jump).toBeHidden();
  await log.getByText('stderr', { exact: true }).click();
  await expect(log).toContainText('Ждём первые строки');
  await expect(log.getByRole('button', { name: 'Копировать весь поток stderr' })).toBeDisabled();
  await log.getByText('stdout', { exact: true }).click();
  await expect(lastLine).toBeInViewport({ ratio: 0.95 });
  await log.getByTestId('simple-collapse').click();
  await expect(rendered).toHaveCount(0);
  await expect(lines).toHaveCount(0);
  await expect(log).toContainText('Строк в логе · 500');
  await simple.getByRole('button', { name: 'Копировать весь поток stdout' }).click();
  await expect.poll(() => page.evaluate(() => sessionStorage.getItem('test-log')?.trim().split('\n').length)).toBe(500);
  await log.getByTestId('simple-tail').click();
  await expect(lines).toHaveCount(8);
  await expect(lines.first()).toContainText('orders=493');
  await expect(lines.last()).toContainText('orders=500');
  await page.setViewportSize({ width: 390, height: 844 });
  await expect(divider).toHaveCount(0);
  await expect(input).toBeInViewport();
  await assistant.close();
  await expect(log.getByTestId('simple-expand')).toBeInViewport();
  expect(await log.evaluate(el => el.scrollWidth <= el.clientWidth)).toBe(true);
  await page.setViewportSize({ width: 1536, height: 1050 });
  await assistant.open();
  await input.fill('Черновик запуска');
  await world.waitForGate('human_approval', 45_000);
  const openGate = page.getByTestId('simple-toggle-gate');
  await expect(openGate).toHaveText('Открыть материалы на ревью');
  await expectPlainStatus(page, 'simple-summary');
  await expect(simple.getByTestId('simple-summary')).toContainText('Проверить экспорт заказов с фильтром по статусу');
  await expect(page.getByTestId(TESTIDS.gate.summaryCard)).toHaveCount(0);
  await openGate.click();
  await new RunConsolePage(page).waitForGate();
  await expect(page.getByTestId(TESTIDS.gate.summaryCard).locator('.ant-tag').first())
    .toHaveCSS('background-color', 'rgba(0, 0, 0, 0)');
  await expect(simple.getByText('exportOrders.js', { exact: false }).first()).toBeVisible();
  await expect(simple.locator('.monaco-editor .view-line').filter({ hasText: 'exportOrders' }).first()).toBeVisible();
  const gateCode = simple.locator('.monaco-editor .lines-content:visible').filter({ hasText: 'exportOrders' }).first();
  const paper = await simple.evaluate(el => getComputedStyle(el).backgroundColor);
  await expect(gateCode).toHaveCSS('background-color', paper);
  const files = simple.getByRole('region', { name: 'Файлы', exact: true });
  const filePane = files.locator('.code-files-content');
  await expect(filePane).toHaveCSS('background-color', paper);
  await files.getByTestId('changed-files-view-toggle').getByRole('radio', { name: 'Дерево' }).locator('..').click();
  const tree = filePane.locator('.ant-tree').first();
  await expect(tree).toHaveCSS('background-color', 'rgba(0, 0, 0, 0)');
  const selectedFile = tree.locator('.ant-tree-node-selected').filter({ hasText: 'exportOrders.js' });
  await expect(selectedFile).toBeVisible();
  await expect(selectedFile).not.toHaveCSS('background-color', 'rgba(0, 0, 0, 0)');
  await expect(selectedFile).not.toHaveCSS('background-color', paper);
  await expect(simple.getByText('Лог команды')).toHaveCount(0);
  await expect(input).toBeVisible();
  await expect(divider).toHaveAttribute('aria-valuenow', '70');
  await expect(input).toHaveValue('');
  await openGate.click();
  await expect(page.getByTestId(TESTIDS.gate.summaryCard)).toBeHidden();
  await expect(simple.getByTestId('simple-summary')).toBeVisible();
  await expect(input).toBeVisible();
  await expect(divider).toHaveAttribute('aria-valuenow', '70');
  await openGate.click();
  await new RunConsolePage(page).waitForGate();
  await input.fill('Черновик согласования');
  await page.getByTestId('simple-fullscreen').click();
  await expect(simple).toHaveClass(/is-large/);
  await expect(gateCode).toHaveCSS('background-color', paper);
  await expect(filePane).toHaveCSS('background-color', paper);
  await expect(selectedFile).toBeVisible();
  await expect(page.getByTestId('simple-task')).toBeHidden();
  await expect(page.getByTestId(TESTIDS.assistant.launcher)).toBeHidden();
  await expect(divider).toHaveCount(0);
  await expect(input).toBeHidden();
  await expect(page.getByTestId(TESTIDS.assistant.send)).toBeHidden();
  await page.keyboard.press('Escape');
  await expect(page.getByTestId('simple-task')).toBeVisible();
  await expect(input).toBeInViewport();
  await expect(input).toHaveValue('Черновик согласования');
  await new RunConsolePage(page).toggleMode();
  await expect(simple).toBeHidden();
  await expect(input).toHaveValue('Черновик согласования');
  await expect(divider).toHaveAttribute('aria-valuenow', '70');
  await new RunConsolePage(page).toggleMode();
  await expect(simple).toBeVisible();
  await expect(input).toHaveValue('Черновик согласования');
  await page.getByTestId('profile-menu').click();
  await page.getByRole('menuitem', { name: 'Тёмная тема' }).click();
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark');
  const darkPaper = await simple.evaluate(el => getComputedStyle(el).backgroundColor);
  expect(darkPaper).not.toBe(paper);
  await expect(gateCode).toHaveCSS('background-color', darkPaper);
  await expect(filePane).toHaveCSS('background-color', darkPaper);
  await page.getByTestId('profile-menu').click();
  await page.getByRole('menuitem', { name: 'Светлая тема' }).click();
  await expect(gateCode).toHaveCSS('background-color', paper);
  await world.approve('Фильтр и кодировка проверены');
  await world.waitForStatus('completed', 30000);
  await expect(simple.getByText('Завершено без публикации')).toBeVisible({ timeout: 15000 });
  await expectPlainStatus(page, 'simple-summary');
  const publication = simple.getByTestId('simple-publication');
  const steps = simple.getByTestId('simple-done');
  await expect(publication).toContainText('orders-web');
  await expect(steps).toContainText('Согласовать изменения экспорта');
  await expect(simple).not.toContainText('Журнал публикации');
  await expect(simple).not.toContainText('Технические подробности');
  await expect(simple.getByText('user_approved')).toHaveCount(0);
  await expect(input).toHaveValue('Черновик запуска');
  await input.clear();
  const toggleCode = simple.getByTestId('simple-toggle-code');
  const editor = simple.getByTestId(TESTIDS.run.codeEditor);
  await expect(toggleCode).toHaveText('Показать изменения');
  await toggleCode.click();
  await expect(toggleCode).toHaveAttribute('aria-expanded', 'true');
  await expect(requestHeading).toBeInViewport();
  await expect(summary).toBeHidden();
  await expect(steps).toBeHidden();
  await expect(publication).toBeHidden();
  const projectFiles = editor.locator('.code-files-content');
  await expect(projectFiles).toHaveCSS('background-color', paper);
  await expect(projectFiles.getByRole('tree')).toBeVisible();
  await expect(projectFiles.locator('.ant-tree')).toHaveCSS('background-color', 'rgba(0, 0, 0, 0)');
  await expect.poll(async () => {
    const area = (await simple.boundingBox())!;
    const panel = (await editor.boundingBox())!;
    return Math.max(Math.abs(area.width - panel.width), Math.abs(area.y + area.height - panel.y - panel.height));
  }).toBeLessThanOrEqual(1);
  await simple.getByTestId('simple-fullscreen').click();
  await expect(requestHeading).toBeHidden();
  await expect(editor).toBeInViewport();
  await page.keyboard.press('Escape');
  await expect(requestHeading).toBeInViewport();
  await expect(summary).toBeHidden();
  await toggleCode.click();
  await expect(editor).toBeHidden();
  await expect(toggleCode).toHaveAttribute('aria-expanded', 'false');
  await expect(summary).toBeVisible();
  await expect(steps).toBeVisible();
  await expect(publication).toBeVisible();
});

for (const [flow, requestText, reason] of [
  ['orders-count', 'Проверить выгрузку оплаченных заказов в CSV.', 'Ожидалось 2, получено 12'],
  ['orders-tool', 'Сверить структуру выгрузки заказов со схемой CSV.', 'Не найдена команда или файл'],
  ['orders-access', 'Собрать отчёт по выполненным заказам за неделю.', 'Недостаточно прав'],
]) {
  test('Simple Mode — диагностика ' + flow, async ({ request, page }) => {
    test.setTimeout(60000);
    const world = new World(request);
    await world.withProject({ alias: 'orders-web' });
    await world.publishFlow(flow);
    await world.launchRun({ debugMode: false, featureRequest: requestText });
    await world.waitForStatus('failed', 30000);
    await page.goto('/#/run-console?runId=' + world.runId + '&view=simple');
    const cause = page.getByTestId('simple-error');
    await expect(cause).toContainText(reason, { timeout: 10000 });
    await expect(cause.locator('pre')).toHaveCSS('background-color', lightCodeBackground);
    await expect(cause.getByText('stderr', { exact: true })).toBeVisible();
    const assistant = new AssistantConsole(page);
    await assistant.open();
    await expect(page.getByTestId(TESTIDS.assistant.input)).toBeVisible();
    if (flow === 'orders-access') {
      await page.setViewportSize({ width: 540, height: 800 });
      await expect(page.getByTestId(TESTIDS.assistant.divider)).toHaveCount(0);
      await expect(page.getByTestId(TESTIDS.assistant.input)).toBeInViewport();
      await expect(page.getByTestId(TESTIDS.assistant.send)).toBeInViewport();
      await assistant.close();
      await expect(cause).toBeInViewport();
      await expect(page.getByTestId('simple-request')).toBeInViewport();
      expect(await page.getByTestId('simple-run').evaluate(el => el.scrollWidth <= el.clientWidth)).toBe(true);
      const modes = page.getByTestId('profile-menu');
      await expect(modes).toBeInViewport({ ratio: 1 });
      await expect(page.getByRole('button', { name: 'Действия с запуском' })).toBeInViewport({ ratio: 1 });
      await expect(new RunConsolePage(page).statusBadge()).toBeInViewport({ ratio: 1 });
      await new RunConsolePage(page).toggleMode();
      await expect(page.getByTestId('simple-run')).toBeHidden();
      await expect(page.getByTestId(TESTIDS.assistant.launcher)).toBeVisible();
      await new RunConsolePage(page).toggleMode();
      await expect(cause).toBeVisible();
      await expect(page.getByTestId(TESTIDS.assistant.launcher)).toBeVisible();
      // Enter directly on a small phone. The sidebar must not displace a scrolled diagnosis.
      await page.setViewportSize({ width: 390, height: 440 });
      await page.reload();
      await expect(cause).toContainText(reason);
      await expect(page.getByTestId(TESTIDS.assistant.launcher)).toBeVisible();
      await expect(assistant.panel()).toBeHidden();
      const feed = page.getByTestId('simple-feed');
      await feed.evaluate(el => { el.scrollTop = 30; });
      await expect.poll(() => feed.evaluate(el => el.scrollTop)).toBe(30);
      await assistant.open();
      await expect(page.getByTestId(TESTIDS.assistant.input)).toBeInViewport();
      await assistant.close();
      expect(await feed.evaluate(el => el.scrollTop)).toBe(30);
    }
    if (flow === 'orders-count') {
      const events = await failureEvents(world, request, 'prepare', 'COMMAND_EXECUTION_FAILED');
      expect(events.map(event => event.event_type)).toContain('command_invocation_started');
      expect(events.find(event => event.event_type === 'node_execution_failed')?.payload)
        .toMatchObject({ exit_code: 1, stderr: expect.stringContaining('В CSV попали 12 заказов вместо 2') });
      await expect(cause).toContainText('Проверить количество заказов в выгрузке');
      await expect(cause).toContainText('Попытка 1');
      await expect(cause).toContainText('COMMAND_EXECUTION_FAILED');
      await expect(cause.locator('pre')).toContainText('Expected length: 2');
      await expect(cause.getByRole('heading', { name: /Ожидалось 2, получено 12/ })).toBeInViewport();
      await cause.getByText('Показать контекст').click();
      await expect(cause).toContainText('В CSV попали 12 заказов вместо 2');
      await cause.getByRole('button', { name: 'Копировать фрагмент' }).click();
      await expect.poll(() => page.evaluate(() => sessionStorage.getItem('test-log'))).toContain('Проверка экспорта');
    }
  });
}

test('Simple Mode — ошибка подготовки до первой попытки, тёмная тема', async ({ request, page }) => {
  test.setTimeout(60_000);
  await page.addInitScript(() => localStorage.setItem('hg-theme-mode', 'dark'));
  const world = new World(request);
  await world.withProject({ alias: 'orders-web', branch: 'missing-release' });
  await world.publishFlow('orders-csv');
  await world.launchRun({ debugMode: false, featureRequest: 'Добавить экспорт заказов в ветку релиза.' });
  await world.waitForStatus('failed', 30_000);
  await page.goto('/#/run-console?runId=' + world.runId + '&view=simple');
  const attempts = await request.get('/api/runs/' + world.runId + '/nodes', { headers: world.authHeaders() });
  expect(attempts.ok()).toBe(true);
  expect((await attempts.json()).data).toEqual([]);
  const error = page.getByTestId('simple-error');
  await expect(error).toContainText('CHECKOUT_FAILED');
  await expect(error).toContainText('До первого шага');
  await expect(error).toContainText('Не удалось подготовить рабочую ветку');
  await expect(error).toContainText('missing-release');
  await expect(error).not.toContainText('Попытка');
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark');
  await expectPlainStatus(page, 'simple-error');
  await expect(error.locator('pre')).toHaveCSS('background-color', 'rgb(32, 39, 53)');
  await new AssistantConsole(page).open();
  await expect(page.getByTestId(TESTIDS.assistant.input)).toBeVisible();
});

test('Simple Mode — обязательный вход отсутствует до старта команды', async ({ request, page }) => {
  test.setTimeout(60_000);
  const world = new World(request);
  await world.withProject({ alias: 'orders-web' });
  await world.publishFlow('orders-missing-input');
  await world.launchRun({ debugMode: false, featureRequest: 'Проверить выгрузку заказов по обязательной схеме.' });
  await page.goto('/#/run-console?runId=' + world.runId + '&view=simple');
  await expect(page.getByTestId('simple-log')).toContainText('Готовим набор заказов', { timeout: 15_000 });
  await world.waitForStatus('failed', 30_000);
  const events = await failureEvents(world, request, 'verify', 'MISSING_EXECUTION_CONTEXT');
  expect(events.map(event => event.event_type)).toContain('node_execution_started');
  expect(events.map(event => event.event_type)).not.toContain('command_invocation_started');
  const cause = page.getByTestId('simple-error');
  await expect(cause).toContainText('Узлу не хватает входных данных', { timeout: 10_000 });
  await expect(cause).toContainText('Сверить выгрузку со схемой');
  await expect(cause).toContainText('Попытка 1');
  await expect(cause).toContainText('MISSING_EXECUTION_CONTEXT');
  await expect(cause).toContainText('implement');
  await expect(cause).toContainText('export-schema.json');
  await expect(cause.getByRole('heading', { name: 'Узлу не хватает входных данных' })).toBeInViewport();
  await expect(cause.locator('pre')).toBeInViewport();
  await expect(cause).not.toContainText('Unexpected command execution');
  await expect(page.getByTestId('simple-log')).toHaveCount(0);
});

test('Simple Mode — последние пять чекпоинтов и раскрытие истории', async ({ request, page }) => {
  const world = new World(request);
  await world.withProject();
  await world.publishFlow('run-checkpoints');
  await world.launchRun({ debugMode: false });
  await world.waitForGate('human_approval');
  await page.goto('/#/run-console?runId=' + world.runId + '&view=simple');
  const summary = page.getByTestId('simple-summary');
  const steps = summary.getByTestId('simple-done').getByRole('listitem');
  const toggle = summary.getByTestId('simple-toggle-steps');
  const labels = ['Шаг 1', 'Шаг 2', 'Шаг 3', 'Шаг 4', 'Шаг 5', 'Шаг 6'];
  await expect(steps).toHaveText(labels.slice(-5));
  await expect(toggle).toHaveAccessibleName('Показать предыдущие шаги (1)');
  await toggle.click();
  await expect(steps).toHaveText(labels);
  await expect(toggle).toHaveAttribute('aria-expanded', 'true');
  await expect(summary.getByTestId('simple-toggle-gate')).toBeInViewport();
  await world.approve('Порядок проверен');
  await world.waitForStatus('completed');
  await expect(steps).toHaveText([...labels, 'Проверить результат']);
  await toggle.click();
  await expect(steps).toHaveText([...labels.slice(-4), 'Проверить результат']);
  await expect(toggle).toHaveAccessibleName('Показать предыдущие шаги (2)');
  await expect(summary.getByRole('heading', { name: 'Завершено без публикации' })).toBeVisible();
});

test('Simple Mode — сохраняет позицию ленты при смене ноды, загрузке лога и публикации', async ({ request, page }) => {
  test.setTimeout(60_000);
  await page.setViewportSize({ width: 1100, height: 500 });
  const world = new World(request);
  // Hold the push in this test's local bare repository until the UI has rendered waiting_publish.
  const repo = world.makeRepo();
  const hooks = join(fileURLToPath(repo), 'hooks');
  writeFileSync(join(hooks, 'pre-receive'), `#!/bin/sh
cat >/dev/null
for i in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15; do
  test -f hooks/allow-push && exit 0
  sleep 1
done
exit 1
`, { mode: 0o755 });
  await world.withProject({ repo });
  await world.publishFlow('run-scroll');
  // The flow only advances after the browser has checked the current step.
  const advance = (stage: 'first' | 'second') => writeFileSync(join(hooks, 'allow-' + stage), '');
  await world.launchRun({ debugMode: false, publishMode: 'branch', env: { SCROLL_SYNC: hooks } });
  try {
    await page.goto('/#/run-console?runId=' + world.runId + '&view=simple');
    await new AssistantConsole(page).open();
    await expect(page.getByTestId(TESTIDS.assistant.input)).toBeVisible();
    const feed = page.getByTestId('simple-feed');
    const log = page.getByTestId('simple-log');
    const offset = () => feed.evaluate(el => el.scrollTop);
    await expect(log).toContainText('first-8', { timeout: 12_000 });
    const positions = await feed.evaluateHandle(el => {
      const seen: number[] = [];
      el.addEventListener('scroll', () => seen.push(el.scrollTop));
      el.scrollTop = 42;
      return seen;
    });
    await expect.poll(offset).toBe(42);

    // Delay only the new attempt's real response to expose the intermediate layout.
    const first = await request.get('/api/runs/' + world.runId + '/nodes', { headers: world.authHeaders() });
    expect(first.ok()).toBe(true);
    const firstId = (await first.json()).data.find((row: { node_id: string }) => row.node_id === 'first').node_execution_id;
    let release!: () => void;
    const ready = new Promise<void>(resolve => { release = resolve; });
    await page.route('**/nodes/*/log-snapshot?*', async route => {
      if (!route.request().url().includes(firstId)) await ready;
      await route.continue();
    });
    try {
      advance('first');
      await expect(feed.getByRole('heading', { name: 'Второй шаг' })).toBeVisible({ timeout: 18_000 });
      await expect(log).toContainText('Загрузка');
      await expect(log).not.toContainText('first-8');
      expect(await offset()).toBe(42);
    } finally {
      release();
    }
    await expect(log).toContainText('second-8');
    expect(await offset()).toBe(42);
    await feed.evaluate(el => { el.scrollTop = 24; });
    await expect.poll(offset).toBe(24);
    // Opening the Gate briefly renders the chat loading indicator without any messages.
    // Keep that intermediate state visible long enough to check the scroll range.
    let showHistory!: () => void;
    const historyReady = new Promise<void>(resolve => { showHistory = resolve; });
    await page.route('**/api/gates/*/chat', async route => {
      await historyReady;
      await route.continue();
    });
    try {
      advance('second');
      await expect(page.getByTestId('simple-toggle-gate')).toBeVisible({ timeout: 17_000 });
      await expect(page.getByTestId(TESTIDS.assistant.typing)).toBeVisible();
      expect(await offset()).toBe(24);
    } finally {
      showHistory();
    }
    await expect(page.getByTestId(TESTIDS.assistant.typing)).toBeHidden();
    expect(await offset()).toBe(24);
    expect(await positions.jsonValue()).toEqual([42, 24]);
    await world.approve('Проверено');
    const summary = page.getByTestId('simple-summary');
    const checkStage = async (name: string) => {
      const heading = summary.getByRole('heading', { name });
      await expect(heading).toBeVisible({ timeout: 12_000 });
      const lastStep = summary.getByRole('listitem').filter({ hasText: 'Проверить результат' });
      await expect(lastStep).toBeVisible();
      expect((await lastStep.boundingBox())!.y).toBeLessThan((await heading.boundingBox())!.y);
      expect(await offset()).toBe(24);
    };
    try {
      await checkStage('Публикация изменений');
      expect((await world.getRun()).status).toBe('waiting_publish');
    } finally {
      writeFileSync(join(hooks, 'allow-push'), '');
    }
    await world.waitForStatus('completed');
    await checkStage('Задача выполнена');
    await expect(page.getByTestId('simple-publication')).toContainText('Изменения отправлены в Git');
    expect(await positions.jsonValue()).toEqual([42, 24]);
  } finally {
    advance('first');
    advance('second');
  }
});
