import { expect, type APIRequestContext, type Page } from '@playwright/test';
import { test } from '../../fixtures/assistant-test';
import { World } from '../../fixtures/api-world';
import { AssistantConsole } from '../../pages/AssistantConsole';
import { TESTIDS } from '../../../../frontend/src/shared/testids/testids';

const ids = TESTIDS.assistant;
const desktop = { width: 1440, height: 900 };
const unsavedTask = 'Проверить сборку перед запуском';
const draft = 'Как проверить параметры будущего запуска?';

async function openForm(page: Page, request: APIRequestContext, theme: 'dark' | 'light') {
  const world = new World(request);
  await world.withProject();
  await page.addInitScript(mode => {
    localStorage.setItem('hg-i18n-lang', 'ru');
    localStorage.setItem('hg-theme-mode', mode);
  }, theme);
  await page.setViewportSize(desktop);
  await page.goto(`/#/run-launch?projectId=${world.projectId}`);
  await expect(page.locator('html')).toHaveAttribute('data-theme', theme);
  const task = page.locator('#run-launch-feature-request');
  await task.fill(unsavedTask);
  const assistant = new AssistantConsole(page);
  const panel = page.getByTestId(ids.window);
  return { assistant, panel, task, input: panel.getByTestId(ids.input) };
}

test('Повторная загрузка панели после ошибки сохраняет несохранённые данные формы', async ({ request, page }) => {
  await page.route('**/assets/AssistantWindow-*.js', route => route.abort(), { times: 1 });
  const { assistant, panel, task, input } = await openForm(page, request, 'light');
  await assistant.open();
  await expect(panel.getByRole('alert')).toContainText('Не удалось загрузить ассистента');
  await expect(input).toHaveCount(0);
  await assistant.close();
  await expect(task).toBeEditable();
  await expect(task).toHaveValue(unsavedTask);
  await assistant.open();
  await panel.getByRole('button', { name: 'Повторить' }).click();
  await expect(input).toBeEnabled();
  await expect(task).toHaveValue(unsavedTask);
});

test('Предпросмотр открывается внутри чата, сохраняет форму и черновик и не отправляет вопрос', async ({ request, page }) => {
  const { assistant, panel, task, input } = await openForm(page, request, 'dark');
  const url = page.url();
  const mutations: string[] = [];
  page.on('load', () => mutations.push('reload'));
  page.context().on('page', () => mutations.push('new tab'));
  page.on('request', req => {
    const path = new URL(req.url()).pathname;
    if (req.method() !== 'GET' && path !== '/api/assistant/context/preview'
      && (path === '/api/runs' || path.startsWith('/api/assistant/'))) mutations.push(path);
  });
  await assistant.open();
  await expect(input).toBeEnabled();
  await expect(panel.getByTestId(ids.empty)).toBeVisible();
  await expect(panel.getByTestId(ids.clear)).toBeDisabled();
  await input.fill(draft);
  const preview = page.waitForRequest(req =>
    req.method() === 'POST' && new URL(req.url()).pathname === '/api/assistant/context/preview');
  await panel.getByTestId(ids.context).click();
  expect((await preview).postDataJSON()).toMatchObject({ message: draft, ui: { screen: 'RUN_LAUNCH' } });
  await expect(panel.getByTestId(ids.contextPreview)).toContainText(draft);
  await expect(panel).toHaveCount(1);
  await expect(panel.getByTestId(ids.contextPanel)).toHaveCount(1);
  await panel.getByTestId(ids.contextBack).click();
  await expect(input).toHaveValue(draft);
  await assistant.close();
  await expect(page.getByTestId(ids.launcher)).toBeFocused();
  await expect(task).toHaveValue(unsavedTask);
  await assistant.open();
  await expect(input).toHaveValue(draft);
  await expect(panel.getByTestId(ids.contextPanel)).toHaveCount(0);
  await expect(page).toHaveURL(url);
  expect(mutations).toEqual([]);
});

test('Ширина панели управляется мышью и клавиатурой, сохраняется после перехода на узкий экран', async ({ request, page }) => {
  const { assistant, panel, task, input } = await openForm(page, request, 'light');
  const divider = page.getByTestId(ids.divider);
  const header = page.locator('.hg-header');
  const content = page.locator('.hg-content');
  const contentWidth = () => content.evaluate(el => el.getBoundingClientRect().width);
  const width = () => panel.evaluate(el => el.getBoundingClientRect().width);
  const before = await contentWidth();
  const navbar = (await header.boundingBox())!;
  await assistant.open();
  await expect(input).toBeEnabled();
  await expect(divider).toHaveRole('separator');
  await expect(divider).toHaveAccessibleName(/\S/);
  await expect(divider).toHaveAttribute('aria-orientation', 'vertical');
  await expect(divider).toHaveAttribute('aria-valuenow', '70');
  const handle = (await divider.boundingBox())!;
  const initial = await width();
  expect(Math.abs(initial - (desktop.width - handle.width) * 0.3)).toBeLessThanOrEqual(1);
  const inset = await content.evaluate(el => parseFloat(getComputedStyle(el).paddingTop));
  expect(await panel.boundingBox()).toEqual({
    x: desktop.width - inset - initial, y: navbar.y + navbar.height + inset,
    width: initial, height: desktop.height - navbar.y - navbar.height - 2 * inset,
  });
  await expect.poll(contentWidth).toBe(before - handle.width - initial - inset);
  await input.fill(draft);
  const x = handle.x + handle.width / 2;
  const y = handle.y + handle.height / 2;
  await page.mouse.move(x, y);
  await page.mouse.down();
  await page.mouse.move(x - 80, y, { steps: 6 });
  await page.mouse.up();
  await expect.poll(width).toBe(initial + 80);
  await divider.press('ArrowRight');
  const saved = initial + 56;
  await expect.poll(width).toBe(saved);
  expect(await header.boundingBox()).toEqual(navbar);
  await assistant.close();
  await expect.poll(contentWidth).toBe(before);
  await expect(task).toHaveValue(unsavedTask);
  await assistant.open();
  await expect(input).toHaveValue(draft);
  await expect.poll(width).toBe(saved);

  await page.setViewportSize({ width: 960, height: 900 });
  await expect(divider).toBeVisible();
  await expect.poll(width).toBeGreaterThanOrEqual(320);
  await page.setViewportSize({ width: 959, height: 900 });
  await expect(divider).toHaveCount(0);
  await expect(panel).toHaveClass(/is-overlay/);
  await page.setViewportSize({ width: 390, height: 844 });
  await expect(panel).toBeInViewport({ ratio: 1 });
  const mobileHeader = (await header.boundingBox())!;
  expect((await panel.boundingBox())!.y).toBe(mobileHeader.y + mobileHeader.height);
  await expect(input).toBeInViewport({ ratio: 1 });
  await expect(panel.getByTestId(ids.close)).toBeInViewport({ ratio: 1 });
  await assistant.close();
  await assistant.open();
  await expect(input).toHaveValue(draft);
  await page.setViewportSize(desktop);
  await expect.poll(width).toBe(saved);
  await expect(task).toHaveValue(unsavedTask);
  await assistant.close();
  await page.reload();
  await assistant.open();
  await expect.poll(width).toBe(saved);
  await divider.press('Home');
  await expect(divider).toHaveAttribute('aria-valuenow', (await divider.getAttribute('aria-valuemin'))!);
  await divider.press('End');
  await expect(divider).toHaveAttribute('aria-valuenow', (await divider.getAttribute('aria-valuemax'))!);
  await divider.press('Enter');
  await expect.poll(width).toBe(initial);
});
