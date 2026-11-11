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

test('rejects missing env before creating a Run or contacting Jenkins', async ({ request }) => {
  const jenkins = await FakeJenkins.start({ resultForAttempt: () => 'SUCCESS' });
  const world = new World(request);
  try {
    await world.withProject();
    await world.importFlow('external-gate');
    const id = await adapter(world, config(jenkins.url, [{ name: 'CUSTOM', value: 'private-${env.MISSING}', in: 'body' }]));
    const response = await request.post(`/api/projects/${world.projectId}/runs`, {
      headers: world.authHeaders(world.adminToken, world.idempotent()), data: {
        flow_canonical_name: world.flowCanonicalName, feature_request: 'missing parameter',
        debug_mode: true, publish_mode: 'local', ai_session_mode: 'isolated_attempt_sessions',
        external_gate_bindings: { 'e2e-gate': id },
      },
    });
    expect(response.status(), await response.text()).toBe(400);
    const error = await response.text();
    expect(error).toContain('TEMPLATE_VAR_UNRESOLVED');
    expect(error).toContain('CUSTOM');
    expect(error).not.toContain('private-');
    expect(error).not.toContain('run_id');
    const runs = await request.get(`/api/runs?project_id=${world.projectId}&debug_mode=true`, { headers: world.authHeaders() });
    expect(runs.ok(), await runs.text()).toBeTruthy();
    expect(((await runs.json()) as { data: unknown[] }).data).toEqual([]);
    expect(jenkins.recordedRequests()).toHaveLength(0);
  } finally { await jenkins.stop(); }
});

for (const locale of ['en', 'ru']) {
test(`adapter form edits arbitrary names and shows existing run/env below values (${locale})`, async ({ page, request }, testInfo) => {
  await page.addInitScript(language => window.localStorage.setItem('hg-i18n-lang', language), locale);
  const world = new World(request);
  await world.withProject();
  await adapter(world, config('http://127.0.0.1:9999', [
    { name: 'ENVIRONMENT', value: '${env.ENVIRONMENT}', in: 'body' },
    { name: 'X-Run', value: '${run.id}', in: 'header' },
    { name: 'label', value: 'build-${run.id}', in: 'query' },
  ]));
  await page.goto(`/#/projects/${world.projectId}/settings`);
  await page.locator('.settings-subnav').getByText(/^(External Gates|Внешние гейты)$/i).click();
  await page.getByTestId('external-gates-table').getByRole('button', { name: /Edit|Изменить|Редактировать/ }).click();
  const editor = page.getByTestId('jenkins-request-parameters');
  await expect(editor).toBeVisible();
  await editor.getByRole('textbox', { name: /(?:Parameter name|Имя параметра) 2$/ }).fill('MY_OWN_NAME');
  await editor.getByRole('textbox', { name: /(?:Value|Значение) 2$/ }).fill('release-${run.id}-${env.ENVIRONMENT!"dev"}');
  await editor.locator('summary').nth(1).click();
  await expect(editor.locator('details').nth(1)).toContainText('${run.created_by}');
  await expect(editor.locator('details').nth(1)).toContainText('${env.NAME}');
  await expect(editor).not.toContainText('run.repositories');
  await editor.screenshot({ path: testInfo.outputPath(`jenkins-parameters-${locale}.png`) });
  await page.getByRole('dialog').getByRole('button', { name: /^(Save|Сохранить)$/ }).click();
  await expect(page.getByRole('dialog')).not.toBeVisible();
  await page.getByTestId('external-gates-table').getByRole('button', { name: /Edit|Изменить|Редактировать/ }).click();
  await expect(editor.getByRole('textbox', { name: /(?:Parameter name|Имя параметра) 2$/ })).toHaveValue('MY_OWN_NAME');
  await expect(editor.getByRole('textbox', { name: /(?:Value|Значение) 1$/ })).toHaveValue('${env.LITERAL}');
  await expect(editor.getByRole('textbox', { name: /(?:Value|Значение) 2$/ })).toHaveValue('release-${run.id}-${env.ENVIRONMENT!"dev"}');
});
}
