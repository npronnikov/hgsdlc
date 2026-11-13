import { expect, test } from '@playwright/test';
import { FakeJenkins } from '../fixtures/fake-jenkins';
import { World } from '../fixtures/api-world';

const config = (url: string, parameters: Array<{ name: string; value: string; in: string }>) =>
  JSON.stringify({ connection: { baseUrl: url, username: 'svc-e2e' },
    job: { path: 'e2e/gate-job', parameters: { LEGACY: '${env.LITERAL}' } }, request: { parameters } });

async function adapter(world: World, configYaml: string) {
  const response = await world.request.post(`/api/projects/${world.projectId}/external-gates/adapters`, {
    headers: world.authHeaders(), data: {
      providerType: 'jenkins', displayName: 'Request parameters CI', configYaml,
      secretInput: 'fake-token', activate: true, completion_mode: 'polling',
      completion_timeout_seconds: 300, poll_interval_seconds: 5,
    },
  });
  expect(response.ok(), await response.text()).toBeTruthy();
  return ((await response.json()) as { data: { id: string } }).data.id;
}

test('sends resolved body/header/query, keeps binding configuration and redacts journal', async ({ request }) => {
  test.setTimeout(240_000);
  const jenkins = await FakeJenkins.start({ resultForAttempt: () => 'SUCCESS' });
  const world = new World(request);
  try {
    await world.withProject();
    await world.importFlow('gate-then-external');
    const yaml = config(jenkins.url, [
      { name: 'arbitrary-name', value: '${env.TEXT}', in: 'body' },
      { name: 'LIST', value: '${env.LIST}', in: 'body' },
      { name: 'REPOSITORIES', value: '${repositories}', in: 'body' },
      { name: 'BRANCH', value: '${repositories[0].work_branch}', in: 'body' },
      { name: 'run_label', value: 'build-${run.id}', in: 'query' },
      { name: 'query_text', value: '${env.TEXT}', in: 'query' },
      { name: 'X-Environment', value: '${env.HEADER}', in: 'header' },
      { name: 'fallback', value: '${env.OPTIONAL!"default"}', in: 'body' },
    ]);
    const id = await adapter(world, yaml);
    const preflight = await request.get(`/api/runs/external-gate-preflight?project_id=${world.projectId}`
      + `&flow_canonical_name=${encodeURIComponent(world.flowCanonicalName!)}&debug_mode=true`, { headers: world.authHeaders() });
    expect(preflight.ok(), await preflight.text()).toBeTruthy();
    const choices = ((await preflight.json()) as { data: Array<{ active_adapters: Array<{
      referenced_env_keys: string[]; parameter_locations: string[];
    }> }> }).data[0]!.active_adapters;
    expect(choices[0]!.referenced_env_keys).toEqual(['HEADER', 'LIST', 'OPTIONAL', 'TEXT']);
    expect(choices[0]!.parameter_locations).toEqual(['body', 'header', 'query']);

    const text = 'private & value=+% "привет"\n';
    const list = [{ name: 'alpha' }, { name: 'beta' }];
    await world.launchRun({ externalGateBindings: { 'e2e-gate': id }, env: {
      TEXT: text, LIST: list, HEADER: 'private-header-value',
    } });
    await world.waitForGate('human_approval');
    // The pending Run must keep its binding YAML even when the live adapter changes.
    const updated = await request.put(`/api/projects/${world.projectId}/external-gates/adapters/${id}`, {
      headers: world.authHeaders(), data: { configYaml: config(jenkins.url, [
        { name: 'NEW_CONFIG', value: 'changed', in: 'body' },
      ]) },
    });
    expect(updated.ok(), await updated.text()).toBeTruthy();
    await world.approve('check saved request parameters');
    await world.waitForStatus('completed', 90_000);
    const trigger = jenkins.recordedRequests().find(r => r.method === 'POST');
    expect(trigger).toBeTruthy();
    const body = new URLSearchParams(trigger!.body);
    const query = new URL(trigger!.url, jenkins.url).searchParams;
    expect(body.get('arbitrary-name')).toBe(text);
    expect(JSON.parse(body.get('LIST')!)).toEqual(list);
    const repositories = JSON.parse(body.get('REPOSITORIES')!) as Array<{ repo_url: string; work_branch: string }>;
    expect(repositories).toHaveLength(1);
    expect(Object.keys(repositories[0]!).sort()).toEqual(['repo_url', 'work_branch']);
    expect(repositories[0]!.repo_url).toBeTruthy();
    expect(repositories[0]!.work_branch).toBe(`debug/${world.runId}`);
    expect(body.get('BRANCH')).toBe(repositories[0]!.work_branch);
    expect([...body.keys()].filter(name => name.startsWith('HGSDLC_'))).toEqual([]);
    expect(body.get('LEGACY')).toBe('${env.LITERAL}');
    expect(body.get('fallback')).toBe('default');
    expect(body.has('NEW_CONFIG')).toBe(false);
    expect(query.get('query_text')).toBe(text);
    expect(query.get('run_label')).toBe(`build-${world.runId}`);
    expect(trigger!.headers['x-environment']).toBe('private-header-value');
    expect(trigger!.headers['content-type']).toContain('application/x-www-form-urlencoded');
    expect(jenkins.recordedRequests().filter(r => r.method === 'POST')).toHaveLength(1);
    expect(jenkins.recordedRequests().filter(r => r.method === 'GET').every(r => !r.headers['x-environment'])).toBe(true);

    const gates = await request.get(`/api/runs/${world.runId}/external-gates`, { headers: world.authHeaders() });
    const gateId = ((await gates.json()) as { data: Array<{ id: string }> }).data[0]!.id;
    const exchanges = await request.get(`/api/external-gates/executions/${gateId}/exchanges`, { headers: world.authHeaders() });
    const journal = await exchanges.text();
    expect(journal).toContain('<redacted>');
    expect(journal).not.toContain('private-header-value');
    expect(journal).not.toContain('private+%26');
    expect(journal).not.toContain(`build-${world.runId}`);
  } finally { await jenkins.stop(); }
});

for (const input of [
  { name: 'missing', env: {} },
  { name: 'null', env: { MISSING: null } },
]) {
  test(`rejects ${input.name} required adapter env before creating a Run or contacting Jenkins`, async ({ request }) => {
    const jenkins = await FakeJenkins.start({ resultForAttempt: () => 'SUCCESS' });
    const world = new World(request);
    try {
      await world.withProject();
      await world.importFlow('external-gate');
      const id = await adapter(world, config(jenkins.url, [
        { name: 'CUSTOM', value: 'private-${env.MISSING}', in: 'body' },
      ]));
      const response = await request.post(`/api/projects/${world.projectId}/runs`, {
        headers: world.authHeaders(world.adminToken, world.idempotent()),
        data: {
          flow_canonical_name: world.flowCanonicalName, feature_request: 'missing parameter',
          debug_mode: true, publish_mode: 'local', ai_session_mode: 'isolated_attempt_sessions',
          external_gate_bindings: { 'e2e-gate': id }, env: input.env,
        },
      });
      const error = await response.text();
      expect(response.status(), error).toBe(400);
      expect(await response.json()).toMatchObject({ status: 'error', error: { code: 'validation_error' } });
      expect(error).toContain('TEMPLATE_VAR_UNRESOLVED');
      expect(error).toContain('CUSTOM');
      expect(error).not.toContain('private-');
      const runs = await request.get(`/api/runs?project_id=${world.projectId}&debug_mode=true`, {
        headers: world.authHeaders(),
      });
      expect(runs.ok(), await runs.text()).toBeTruthy();
      expect(((await runs.json()) as { data: unknown[] }).data).toEqual([]);
      expect(jenkins.recordedRequests()).toHaveLength(0);
    } finally { await jenkins.stop(); }
  });
}

test('preserves explicitly empty adapter env and resolves optional fallbacks', async ({ request }) => {
  test.setTimeout(120_000);
  const jenkins = await FakeJenkins.start({ resultForAttempt: () => 'SUCCESS' });
  const world = new World(request);
  try {
    await world.withProject();
    await world.importFlow('external-gate');
    const id = await adapter(world, config(jenkins.url, [
      { name: 'CUSTOM', value: 'private-${env.VALUE}', in: 'body' },
      { name: 'EMPTY', value: '${env.VALUE}', in: 'body' },
      { name: 'EMPTY_FALLBACK', value: '${env["VALUE"]!"default"}', in: 'body' },
      { name: 'FALLBACK', value: '${env["OPTIONAL"]!"default"}', in: 'body' },
    ]));
    await world.launchRun({ externalGateBindings: { 'e2e-gate': id }, env: { VALUE: '' } });
    await world.waitForStatus('completed', 90_000);
    const triggers = jenkins.recordedRequests().filter(r => r.method === 'POST');
    expect(triggers).toHaveLength(1);
    const body = new URLSearchParams(triggers[0]!.body);
    expect(body.get('CUSTOM')).toBe('private-');
    expect(body.get('EMPTY')).toBe('');
    expect(body.get('EMPTY_FALLBACK')).toBe('');
    expect(body.get('FALLBACK')).toBe('default');
  } finally { await jenkins.stop(); }
});

for (const locale of ['en', 'ru']) {
test(`adapter YAML edits parameters and shows examples with existing run/env (${locale})`, async ({ page, request }, testInfo) => {
  await page.addInitScript(language => window.localStorage.setItem('hg-i18n-lang', language), locale);
  const world = new World(request);
  await world.withProject();
  const adapterId = await adapter(world, config('http://127.0.0.1:9999', [
    { name: 'ENVIRONMENT', value: '${env.ENVIRONMENT}', in: 'body' },
    { name: 'X-Run', value: '${run.id}', in: 'header' },
    { name: 'label', value: 'build-${run.id}', in: 'query' },
  ]));
  await page.goto(`/#/projects/${world.projectId}/settings`);
  await page.locator('.settings-subnav').getByText(/^(External Gates|Внешние гейты)$/i).click();
  await page.getByTestId('external-gates-table').getByRole('button', { name: /Edit|Изменить|Редактировать/ }).click();
  await expect(page.getByTestId('external-adapter-yaml-editor').locator('.monaco-editor')).toBeVisible();
  await expect(page.getByRole('dialog')).not.toHaveClass(/zoom/);
  const parameterHelp = page.getByRole('button', { name: /Outbound request parameters|Параметры исходящего запроса/ });
  await parameterHelp.hover();
  const tooltip = page.getByRole('tooltip');
  await expect(tooltip).toContainText(/No parameters are sent automatically|Автоматической передачи параметров нет/);
  await expect(tooltip).toContainText('repositories');
  await expect(page.locator('.ant-tooltip')).not.toHaveClass(/zoom/);
  await page.screenshot({ path: testInfo.outputPath(`request-parameters-tooltip-${locale}.png`), animations: 'disabled' });
  await page.mouse.move(5, 5);
  await expect(tooltip).not.toBeVisible();
  const help = page.getByTestId('external-gate-parameters-help');
  await expect(help).toBeVisible();
  await expect(page.getByTestId('jenkins-request-parameters')).toHaveCount(0);
  await expect(help.locator('pre').first()).not.toBeVisible();
  await help.locator('summary').click();
  await expect(help.locator('pre').first()).toBeVisible();
  await expect(help).toContainText('request:');
  await expect(help).toContainText('in: body');
  await expect(help).toContainText('in: header');
  await expect(help).toContainText('in: query');
  await expect(help.locator('details')).toContainText('${run.created_by}');
  await expect(help.locator('details')).toContainText('${env.NAME}');
  await expect(help).not.toContainText('run.repositories');
  await page.getByRole('dialog').screenshot({ path: testInfo.outputPath(`jenkins-parameters-${locale}.png`) });
  const yaml = config('http://127.0.0.1:9999', [
    { name: 'MY_OWN_NAME', value: 'release-${run.id}-${env.ENVIRONMENT!"dev"}', in: 'body' },
    { name: 'X-Run', value: '${run.id}', in: 'header' },
    { name: 'label', value: 'build-${run.id}', in: 'query' },
  ]);
  const editor = page.getByTestId('external-adapter-yaml-editor').locator('.monaco-editor');
  // Use Monaco's paste command: synthetic typing applies auto-closing quotes/brackets,
  // and host select-all shortcuts can disagree with the configured browser platform.
  const editedYaml = await editor.evaluate((element, text) => {
    const instance = (window as any).monaco.editor.getEditors().find((candidate: any) => candidate.getDomNode() === element);
    instance.focus();
    instance.setSelection(instance.getModel().getFullModelRange());
    instance.trigger('keyboard', 'paste', { text });
    return instance.getModel().getValue();
  }, yaml);
  expect(editedYaml).toBe(yaml);
  const [saveResponse] = await Promise.all([
    page.waitForResponse(response => response.request().method() === 'PUT'
      && response.url().endsWith(`/external-gates/adapters/${encodeURIComponent(adapterId)}`)),
    page.getByRole('dialog').getByRole('button', { name: /^(Save|Сохранить)$/ }).click(),
  ]);
  expect(saveResponse.request().postDataJSON().configYaml).toBe(yaml);
  expect(saveResponse.ok(), await saveResponse.text()).toBeTruthy();
  await expect(page.getByRole('dialog')).not.toBeVisible();
  const response = await request.get(`/api/projects/${world.projectId}/external-gates/adapters`, {
    headers: world.authHeaders(),
  });
  expect(response.ok(), await response.text()).toBeTruthy();
  const saved = (await response.json()).data as Array<{ config_yaml: string }>;
  expect(saved).toHaveLength(1);
  expect(saved[0].config_yaml).toBe(yaml);
});
}
