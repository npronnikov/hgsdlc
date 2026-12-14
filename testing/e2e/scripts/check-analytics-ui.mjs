// Standalone visual smoke test. API fixtures are test data, never application fallback data.
// Run against a Vite server: node testing/e2e/scripts/check-analytics-ui.mjs
import { chromium } from 'playwright';
import assert from 'node:assert/strict';
import { mkdir } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';

const baseURL = process.env.ANALYTICS_UI_URL || 'http://127.0.0.1:15173';
const output = fileURLToPath(new URL('../../../docs/screenshots/', import.meta.url));
await mkdir(output, { recursive: true });
const browser = await chromium.launch({ headless: true });
const context = await browser.newContext({ viewport: { width: 1536, height: 1000 }, locale: 'ru-RU' });
await context.addInitScript(() => {
  localStorage.setItem('authToken', 'analytics-ui-fixture');
  localStorage.setItem('hg-i18n-lang', 'ru');
});
const metrics = (successful, failed, cancelled = 0) => ({ successful, failed, cancelled,
  previous_successful: Math.max(0, successful - 2), success_rate: successful + failed + cancelled ? Math.round(successful * 1000 / (successful + failed + cancelled)) / 10 : null,
  p90_average_human_wait_minutes: successful ? 24 : null, previous_success_rate: 80, median_duration_minutes: successful ? 24 : null,
  rework_count: successful ? 2 : 0, completed_takeover_count: successful ? 1 : 0,
  application_errors: failed, human_errors: 0, ai_node_count: successful + failed + cancelled, human_gate_count: successful + failed + cancelled,
  input_tokens: { value: successful * 30000, coverage: successful }, output_tokens: { value: successful * 20000, coverage: successful }, cache_hit_tokens: { value: successful * 1000, coverage: successful },
  known_tokens: successful ? successful * 50000 : null, token_coverage: successful,
  active_members: successful ? 1 : 0, current_members: 1,
  average_ai_execution_minutes: successful + failed + cancelled ? 18 : null,
  ai_timing_coverage: successful + failed + cancelled,
  average_human_wait_minutes: successful + failed + cancelled ? 7.5 : null,
  human_wait_timing_coverage: successful + failed + cancelled });
const period = { current_from: '2026-08-09T00:00:00Z', current_to: '2026-09-08T00:00:00Z',
  previous_from: '2026-07-10T00:00:00Z', previous_to: '2026-08-09T00:00:00Z' };
const teams = [
  { id: 't1', name: 'Платформа', automation: { ...metrics(3, 0), active_members: 0, current_members: 0 }, metrics: { ...metrics(42, 6), active_members: 3, current_members: 4 }, members: [
    { username: 'anna', display_name: 'Анна Иванова', current_member: true, metrics: metrics(18, 2) },
    { username: 'boris', display_name: 'Борис Петров', current_member: true, metrics: metrics(12, 3) },
    { username: 'vera', display_name: 'Вера Смирнова', current_member: true, metrics: metrics(9, 1) },
    { username: 'gleb', display_name: 'Глеб Орлов', current_member: true, metrics: metrics(0, 0) },
  ] },
  { id: 't2', name: 'Клиентские сервисы', metrics: { ...metrics(24, 1), active_members: 2, current_members: 2 }, members: [
    { username: 'denis', display_name: 'Денис Волков', current_member: true, metrics: metrics(14, 1) },
    { username: 'elena', display_name: 'Елена Соколова', current_member: true, metrics: metrics(10, 0) },
  ] },
];
let role = 'TEAM_MEMBER';
const requests = [];
await context.route('**/api/**', async route => {
  const url = new URL(route.request().url());
  if (!url.pathname.startsWith('/api/')) return route.continue();
  requests.push(url.pathname + url.search);
  let data = {};
  if (url.pathname === '/api/auth/me') data = { username: 'Участник', roles: [role], teamId: 't3', teamName: 'Команда участника' };
  else if (url.pathname === '/api/projects') data = [{ id: 'p1', name: 'API платформы', status: 'active', team_id: 't3', repositories: [] }];
  else if (url.pathname === '/api/teams') data = [{ id: 't3', name: 'Команда участника', status: 'active' }];
  else if (url.pathname === '/api/settings/scm-providers') data = [];
  else if (url.pathname === '/api/analytics/options') data = { teams: [...teams.map(({ id, name }) => ({ id, name })), { id: 't3', name: 'Команда участника' }],
    projects: [{ id: 'p1', name: 'API платформы', team_id: 't1' }, { id: 'p2', name: 'Клиентское приложение', team_id: 't2' }] };
  else if (url.pathname === '/api/analytics/teams') data = { period, summary: { ...metrics(66, 7), active_members: 5, current_members: 6 }, teams };
  else if (url.pathname === '/api/analytics/members/runs') data = { runs: [
    { id: '10420000-0000-0000-0000-000000000001', project_id: 'p1', project_name: 'API платформы', flow: 'Разработка @ 1.0',
      status: 'COMPLETED', finished_at: '2026-09-07T12:30:00Z', duration_minutes: 24,
      ai_execution_minutes: 18, ai_execution_complete: true, human_wait_minutes: 6, human_wait_complete: true,
      average_ai_execution_minutes: 9, rework_count: 2, completed_takeover_count: 1, known_tokens: 50000, error_code: null },
    { id: '10380000-0000-0000-0000-000000000001', project_id: 'p1', project_name: 'API платформы', flow: 'Разработка @ 1.0',
      status: 'CRASHED', finished_at: '2026-09-06T10:20:00Z', duration_minutes: 12,
      ai_execution_minutes: 8, ai_execution_complete: false, human_wait_minutes: 2, human_wait_complete: true,
      average_ai_execution_minutes: 4, rework_count: 1, completed_takeover_count: 0, known_tokens: null, error_code: 'PROVIDER_TIMEOUT' },
  ] };
  else if (url.pathname === '/api/analytics/projects/p1/autonomy') data = { period, flows: [] };
  else if (url.pathname.includes('conversations')) data = [];
  await route.fulfill({ json: { status: 'ok', data } });
});
const page = await context.newPage();
const errors = [];
page.on('pageerror', error => errors.push(error.message));
try {
  await page.goto(`${baseURL}/#/analytics?tab=teams`);
  await page.getByText('Команда участника', { exact: true }).waitFor();
  assert.ok(requests.includes('/api/analytics/teams?period=30d&team_id=t3'));
  // Explicitly select another team to exercise cross-team access regardless of the user's default.
  await page.goto(`${baseURL}/#/analytics?team_id=t1`);
  await page.getByRole('button', { name: 'Анна Иванова', exact: true }).waitFor();
  assert.match(page.url(), /#\/analytics/);
  await page.getByText('Автоматизация', { exact: true }).waitFor();
  assert.equal(await page.getByRole('button', { name: 'Автоматизация', exact: true }).count(), 0);
  assert.equal(await page.getByRole('menuitem').filter({ hasText: 'Аналитика' }).count(), 1);
  await page.screenshot({ path: `${output}analytics-team-results.png`, fullPage: true, animations: 'disabled' });
  await page.getByRole('button', { name: 'Анна Иванова', exact: true }).click();
  await page.getByText('PROVIDER_TIMEOUT').waitFor();
  assert.equal(await page.getByRole('link', { name: '10420000' }).count(), 0);
  await page.screenshot({ path: `${output}analytics-member-results.png`, fullPage: true, animations: 'disabled' });
  await page.keyboard.press('Escape');
  const autonomyResponse = page.waitForResponse(response => {
    const url = new URL(response.url());
    return url.pathname === '/api/analytics/projects/p1/autonomy' && url.searchParams.get('period') === '7d';
  });
  await page.goto(`${baseURL}/#/analytics?tab=autonomy&project_id=p1&period=7d`);
  await autonomyResponse;
  await page.waitForURL(url => url.hash.startsWith('#/analytics?') &&
    new URLSearchParams(url.hash.split('?')[1]).get('project_id') === 'p1');
  await page.getByRole('tab', { name: 'Автономность', exact: true }).waitFor();
  await page.getByText(/2026-08-09/).waitFor();
  assert.match(page.url(), /project_id=p1/);
  assert.match(page.url(), /period=7d/);
  assert.ok(requests.includes('/api/analytics/projects/p1/autonomy?period=7d'));
  await page.getByRole('tab', { name: 'Результаты команд', exact: true }).click();
  assert.match(page.url(), /project_id=p1/);
  await page.getByRole('button', { name: 'Анна Иванова', exact: true }).waitFor();
  await page.setViewportSize({ width: 390, height: 1000 });
  const toggle = page.locator('.header-drawer-toggle');
  if (await page.locator('.hg-sider:not(.ant-layout-sider-collapsed)').count()) await toggle.click();
  await page.screenshot({ path: `${output}analytics-mobile.png`, fullPage: true, animations: 'disabled' });
  const geometry = await page.evaluate(() => ({ width: innerWidth, scroll: document.documentElement.scrollWidth }));
  assert.ok(geometry.scroll <= geometry.width + 1, `Page overflows viewport: ${JSON.stringify(geometry)}`);
  for (role of ['ADMIN', 'FLOW_CONFIGURATOR', 'PRODUCT_OWNER', 'TEAM_MEMBER']) {
    await page.goto(`${baseURL}/#/analytics?tab=teams&project_id=p1`);
    await page.reload();
    await page.getByRole('button', { name: 'Анна Иванова', exact: true }).waitFor();
    assert.equal(await page.getByRole('tab', { name: 'Результаты команд', exact: true }).count(), 1);
    assert.equal(await page.getByRole('tab', { name: 'Автономность', exact: true }).count(), 1);
    await page.getByRole('tab', { name: 'Автономность', exact: true }).click();
    await page.getByText(/2026-08-09/).waitFor();
  }
  await page.setViewportSize({ width: 1536, height: 1000 });
  await page.goto(`${baseURL}/#/projects`);
  const projectCard = page.getByTestId('project-card').filter({ hasText: 'API платформы' });
  await projectCard.waitFor();
  await projectCard.getByText('API платформы', { exact: true }).click();
  assert.match(page.url(), /#\/projects$/);
  await page.screenshot({ path: `${output}projects-without-autonomy-link.png`, fullPage: true, animations: 'disabled' });
  assert.deepEqual(errors, []);
  console.log('Analytics browser smoke passed: all-role analytics, drawer, autonomy route, filter preservation, mobile layout.');
  console.log(`Screenshots: ${output}`);
} catch (error) {
  console.error({ url: page.url(), errors, requests, body: (await page.locator('body').innerText()).slice(0, 4000) });
  await page.screenshot({ path: `${output}analytics-browser-failure.png`, fullPage: true, animations: 'disabled' });
  throw error;
} finally {
  await browser.close();
}
