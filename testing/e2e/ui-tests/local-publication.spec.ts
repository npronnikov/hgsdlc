import { expect, test, type Page } from '@playwright/test';
import { PERMISSION_KEYS } from '../../../frontend/src/shared/auth/types';
import { chooseAntSelectOption } from '../lib/antd';

// Real UI with deterministic API fixtures; this suite does not exercise external SCM.
const flow = {
  flow_id: 'local-flow', canonical_name: 'local-flow@1.0', title: 'Local analysis', status: 'published',
  flow_yaml: 'id: local-flow\nstart_node_id: analyze\nnodes:\n  - id: analyze\n    kind: command\n    command: echo analysis\n',
};
const project = {
  id: 'local-project', name: 'Local analysis project', status: 'active', scm_provider_id: 'local-provider',
  repositories: [{ alias: 'main', repo_url: 'https://example.com/analysis.git', default_branch: 'main', enabled: true }],
};
const repository = {
  alias: 'main', repo_url: 'https://example.com/analysis.git', target_branch: 'main', work_branch: 'run/local-run',
  publish_status: 'succeeded', push_status: 'pending', pr_status: 'pending',
  publish_commit_sha: 'abc1234567890abcdef1234567890abcdef12345678', pr_number: null, pr_url: null,
};
const completedRun = {
  run_id: 'local-run', project_id: project.id, flow_canonical_name: flow.canonical_name,
  feature_request: 'Analyze sources locally', status: 'completed', publish_mode: 'local', publish_status: 'succeeded',
  work_branch: repository.work_branch, target_branch: 'main',
  created_at: '2026-09-01T10:00:00Z', finished_at: '2026-09-01T10:01:00Z',
  repositories: [repository],
  flow_snapshot: { start_node_id: 'analyze', nodes: [{ id: 'analyze', kind: 'command', command: 'echo analysis' }], edges: [] },
};

async function prepare(page: Page, language: string) {
  let submitted: Record<string, unknown> | undefined;
  page.on('pageerror', error => console.error('pageerror:', error.message));
  await page.addInitScript((locale) => {
    localStorage.setItem('authToken', 'local-publication-ui-test');
    localStorage.setItem('hg-i18n-lang', locale);
  }, language);
  await page.route(/^http:\/\/127\.0\.0\.1:15173\/api\//, async route => {
    const endpoint = new URL(route.request().url()).pathname.replace('/api', '');
    let data: unknown = [];
    // AppShell блокирует раздел, если /auth/me не вернёт полный набор permissions.
    if (endpoint === '/auth/me') data = {
      username: 'ui-test', roles: ['ADMIN'],
      permissions: Object.fromEntries(PERMISSION_KEYS.map(key => [key, true])),
    };
    else if (endpoint === '/projects') data = [project];
    else if (endpoint === `/projects/${project.id}`) data = project;
    else if (endpoint === '/flows') data = [flow];
    else if (endpoint === `/flows/${flow.flow_id}`) data = flow;
    else if (endpoint === '/settings/runtime') data = { coding_agent: null };
    else if (endpoint === '/settings/publish-modes') data = { options: [
      { code: 'branch', label: 'Branch', enabled: true },
      { code: 'direct_push', label: 'Direct push', enabled: true },
      { code: 'pr', label: 'PR', enabled: false },
      { code: 'local', label: 'No publication', enabled: true },
    ] };
    else if (endpoint === '/runs/model-preflight') data = {
      available_models: [{ model_id: 'test-model', name: 'Test model' }],
      selected_model: 'test-model', unavailable_model_nodes: [], nodes: [],
    };
    else if (endpoint === '/runs' && route.request().method() === 'POST') {
      submitted = route.request().postDataJSON();
      data = { run_id: completedRun.run_id };
    } else if (endpoint === '/runs/local-run') data = completedRun;
    else if (endpoint === '/runs/local-run/repositories') data = [repository];
    else if (endpoint === '/runs/local-run/nodes') data = [{
      node_execution_id: 'local-attempt', node_id: 'analyze', node_kind: 'command', status: 'succeeded', attempt_no: 1,
    }];
    else if (endpoint.endsWith('/audit/count')) data = { count: 0 };
    else if (endpoint.endsWith('/audit/query')) data = { events: [] };
    await route.fulfill({ json: { status: 'ok', data } });
  });
  return () => submitted;
}

for (const locale of [
  { language: 'ru', mode: 'Без публикации', headline: 'Завершено без публикации', publish: 'Публикация', launch: 'Запустить', fullscreen: 'Развернуть панель Информация', technicalDetails: 'Технические подробности' },
  { language: 'en', mode: 'No publication', headline: 'Completed without publication', publish: 'Publish', launch: 'Launch', fullscreen: 'Fullscreen Information panel', technicalDetails: 'Technical details' },
]) {
  test(`selects and displays local publication in ${locale.language}`, async ({ page }) => {
    const snapshotRequests: string[] = [];
    page.on('request', request => {
      if (new URL(request.url()).pathname.includes('/failure-snapshots')) snapshotRequests.push(request.url());
    });
    const submitted = await prepare(page, locale.language);
    await page.goto('/#/run-launch');
    await page.getByTestId('launch-parameters').click();
    const modeItem = page.locator('.run-launch-publish-mode-item');
    await expect(modeItem.locator('.ant-select-selection-item')).toHaveText('Branch');
    await chooseAntSelectOption(page, page.locator('.run-launch-flow-item .ant-select'), 'local-flow@1.0');
    await page.locator('.run-launch-page textarea').first().fill('Analyze sources locally');
    await chooseAntSelectOption(page, modeItem.locator('.ant-select'), locale.mode);
    await expect(modeItem.locator('.ant-select-selection-item')).toHaveText(locale.mode);
    await page.screenshot({ path: test.info().outputPath(`launch-${locale.language}.png`), fullPage: true });
    const launchButton = page.locator('.page-header-controls').getByRole('button', { name: new RegExp(`${locale.launch}$`) });
    await expect(launchButton).toBeEnabled();
    await launchButton.click();
    await expect.poll(() => submitted()?.publish_mode).toBe('local');

    // View a persisted local Run as well as the newly submitted request.
    await page.goto('/#/run-console?runId=local-run&view=classic');
    await page.getByRole('tab', { name: locale.publish, exact: true }).click();
    await page.getByRole('button', { name: locale.fullscreen, exact: true }).click();
    await expect(page.getByRole('heading', { name: locale.headline, exact: true })).toBeVisible();
    await expect(page.locator('.publish-hero-tags')).toContainText(locale.mode);
    await expect(page.locator('.publish-hero-card')).toContainText(/PR\/MR/);
    await expect(page.locator('.publish-cube-value').first()).toContainText('abc123');
    await expect(page.locator('.publish-cube[href]')).toHaveCount(0);
    const publication = page.locator('.publish-tab-layout');
    await publication.getByRole('button', { name: locale.technicalDetails }).click();
    await expect(publication.locator('.ant-descriptions')).toContainText([completedRun.publish_mode, repository.publish_commit_sha]);
    await page.screenshot({ path: test.info().outputPath(`completed-${locale.language}.png`), fullPage: true });
    expect(snapshotRequests).toEqual([]);
    await test.info().attach('launch-payload', { body: JSON.stringify(submitted(), null, 2), contentType: 'application/json' });
  });
}
