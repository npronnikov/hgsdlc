import { readFileSync } from 'node:fs';
import { expect, test } from '@playwright/test';
import type { editor } from '../../../frontend/node_modules/monaco-editor/esm/vs/editor/editor.api';
import { PERMISSION_KEYS } from '../../../frontend/src/shared/auth/types';
import { chooseAntSelectOption } from '../lib/antd';

const project = { id: 'benchmark-project', name: 'Benchmark project', status: 'active',
  repositories: [{ alias: 'code', enabled: true }] };
const otherProject = { ...project, id: 'other-project', name: 'Other project' };
const flow = { flow_id: 'external-gate', canonical_name: 'external-gate@1', version: '1',
  title: 'External gate', status: 'published', coding_agent: 'qwen',
  flow_yaml: 'nodes:\n  - id: implement\n    type: ai\n    instruction: Use ${env.branch}\n    mcp_refs: [docs]\n  - id: ci\n    type: external_gate\n    adapter_type: jenkins\n' };
const basket = { id: 'basket', projectId: project.id, referenceFlow: flow.canonical_name,
  aliases: ['code'], resourceVersion: 0, cases: [{ id: 'case', sourceRunId: 'source',
    featureRequest: 'Add checkout E2E tests', healthStatus: 'HEALTHY', healthReason: null,
    checkedAt: '2026-11-11T09:00:00Z' }] };
const baseInstruction = readFileSync(new URL('../../../backend/modules/evaluation/src/main/resources/benchmark/judge-instruction.ru.md', import.meta.url), 'utf8');
const judgeDefaults = readFileSync(new URL('../../../backend/modules/evaluation/src/main/java/ru/hgd/sdlc/application/benchmark/BenchmarkJudgeDefaults.java', import.meta.url), 'utf8');
const baseSchema = JSON.stringify(JSON.parse(judgeDefaults.match(/CORE_SCHEMA = """([\s\S]*?)"""/)![1]!));

test('creates a benchmark with project-scoped adapters and editable judge additions', async ({ page }) => {
  let submitted: Record<string, unknown> | undefined;
  const preflights: string[] = [];
  const mcpPreflights: string[] = [];
  await page.addInitScript(() => {
    localStorage.setItem('authToken', 'benchmark-ui-test');
    localStorage.setItem('hg-i18n-lang', 'ru');
  });
  await page.route(/^http:\/\/127\.0\.0\.1:15173\/api\//, async route => {
    const url = new URL(route.request().url());
    const endpoint = url.pathname.replace('/api', '');
    let data: unknown = [];
    if (endpoint === '/auth/me') data = { username: 'ui-test', roles: ['ADMIN'],
      permissions: Object.fromEntries(PERMISSION_KEYS.map(key => [key, true])) };
    else if (endpoint === '/projects') data = [project, otherProject];
    else if (endpoint === '/flows' || endpoint === '/flows/external-gate/versions') data = [flow];
    else if (endpoint === '/flows/external-gate/versions/1') data = flow;
    else if (endpoint === '/runs/external-gate-preflight') {
      preflights.push(url.searchParams.get('project_id')!);
      data = [{ node_id: 'ci', adapter_type: 'jenkins', status: 'choice_required', active_adapters:
        url.searchParams.get('project_id') === project.id ? [
          { id: 'jenkins-a', display_name: 'Jenkins · Development', referenced_env_keys: ['branch', 'ADAPTER_ONLY'] },
          { id: 'jenkins-b', display_name: 'Jenkins · E2E', referenced_env_keys: ['branch', 'ADAPTER_ONLY'] },
        ] : [{ id: 'other-a', display_name: 'Other Jenkins A' }, { id: 'other-b', display_name: 'Other Jenkins B' }] }];
    } else if (endpoint === '/runs/mcp-preflight') {
      mcpPreflights.push(route.request().postDataJSON().project_id);
      data = [];
    } else if (endpoint === '/runs/model-preflight') data = { available_models: [{ model_id: 'model', name: 'Default model' }, { model_id: 'candidate-model', name: 'Candidate model' }],
      selected_model: 'model', defaulted_node_ids: [], unavailable_model_nodes: [] };
    else if (endpoint === '/benchmark/judge-defaults') data = {
      language: 'ru', instruction: baseInstruction, schemaJson: baseSchema,
    };
    else if (endpoint.endsWith('/sources')) data = [{ runId: 'source', featureRequest: 'Add checkout E2E tests',
      finishedAt: '2026-11-11T09:00:00Z', flow: flow.canonical_name, aliases: ['code'], protectedRun: true }];
    else if (endpoint === '/benchmark/baskets') data = { ...basket, cases: [] };
    else if (endpoint === '/benchmark/baskets/basket/cases') data = basket;
    else if (endpoint === '/benchmark/benchmarks' && route.request().method() === 'POST') {
      submitted = route.request().postDataJSON();
      data = { id: 'saved', resourceVersion: 0 };
    } else if (endpoint === '/benchmark/benchmarks/saved') data = {
      id: 'saved', projectId: project.id, basket, config: submitted, resourceVersion: 0, runs: [], envKeys: ['branch'],
    };
    await route.fulfill({ json: { status: 'ok', data } });
  });
  const select = (name: string) => page.locator('.ant-select').filter({ has: page.getByRole('combobox', { name, exact: true }) });
  await page.goto('/#/benchmark/new');
  await chooseAntSelectOption(page, select('Проект'), project.name);
  await chooseAntSelectOption(page, select('Сценарий 1 · эталон'), 'External gate');
  await expect(page.locator('.bm-candidate-launch')).toHaveCount(0);
  expect(preflights).toEqual([]);
  expect(mcpPreflights).toEqual([]);
  const repositoryBox = await select('Репозитории').boundingBox();
  const referenceBox = await select('Сценарий 1 · эталон').boundingBox();
  const projectBox = await select('Проект').boundingBox();
  expect(repositoryBox!.y).toBe(projectBox!.y);
  expect(repositoryBox!.x).toBeGreaterThan(projectBox!.x + projectBox!.width);
  expect(repositoryBox!.y + repositoryBox!.height).toBeLessThan(referenceBox!.y);
  await chooseAntSelectOption(page, select('Сценарий 2 · кандидат'), 'External gate');
  const candidateSettings = page.getByRole('region', { name: 'Параметры запуска сценария 2 · кандидат', exact: true });
  await expect(candidateSettings).toBeVisible();
  await expect(candidateSettings.getByRole('button')).toHaveCount(0);
  await expect(candidateSettings.getByRole('heading', { name: 'MCP-ссылки' })).toBeVisible();
  await expect(candidateSettings.getByText('docs', { exact: true })).toBeVisible();
  await expect(page.getByRole('region', { name: 'Внешние гейты', exact: true }).locator('.bm-gate-table')).toContainText('ci');
  const next = page.getByRole('button', { name: 'Продолжить', exact: true });
  await expect(next).toBeDisabled();
  await chooseAntSelectOption(page, page.locator('.bm-gate-table .ant-select'), 'Jenkins · E2E');
  // Flow instructions define launch inputs; adapter references must not add their own.
  await expect(page.getByLabel('env.ADAPTER_ONLY', { exact: true })).toHaveCount(0);
  await expect(next).toBeDisabled();
  await page.getByLabel('env.branch', { exact: true }).fill('main');
  await expect(next).toBeEnabled();

  // Switching project must not reuse the prior project's adapter or environment.
  await chooseAntSelectOption(page, select('Проект'), otherProject.name);
  await expect(next).toBeDisabled();
  await expect(page.getByRole('region', { name: 'Внешние гейты', exact: true }).locator('.bm-gate-table')).not.toContainText('Jenkins · E2E');
  await chooseAntSelectOption(page, select('Проект'), project.name);
  await expect(next).toBeDisabled();
  await chooseAntSelectOption(page, page.locator('.bm-gate-table .ant-select'), 'Jenkins · E2E');
  await expect(page.getByLabel('env.branch', { exact: true })).toHaveValue('');
  await page.getByLabel('env.branch', { exact: true }).fill('main');
  await expect(page.locator('.ant-select-dropdown:not(.ant-select-dropdown-hidden)')).toHaveCount(0);
  await chooseAntSelectOption(page, select('Модель кандидата'), 'Candidate model');
  await page.setViewportSize({ width: 1440, height: 1200 });
  await page.locator('.bm-main .ant-card-head').scrollIntoViewIfNeeded();
  await page.screenshot({ path: test.info().outputPath('benchmark-adapters.png'), fullPage: true, animations: 'disabled' });
  await page.setViewportSize({ width: 1440, height: 1000 });
  await next.click();
  await page.getByRole('checkbox').click();
  await expect(page.getByRole('checkbox')).toBeChecked();
  await next.click();
  await next.click();
  await expect(page.getByRole('tab', { name: 'Базовые настройки', exact: true })).toHaveAttribute('aria-selected', 'true');
  await expect(page.getByLabel('Базовая инструкция', { exact: true })).not.toBeEditable();
  await expect(page.getByLabel('Базовая JSON-схема', { exact: true })).not.toBeEditable();
  const instructionBox = await page.getByLabel('Базовая инструкция', { exact: true }).boundingBox();
  const schemaBox = await page.getByLabel('Базовая JSON-схема', { exact: true }).boundingBox();
  expect(schemaBox!.x).toBeGreaterThan(instructionBox!.x + instructionBox!.width);
  expect(schemaBox!.y).toBe(instructionBox!.y);
  await expect(page.locator('.bm-judge-fields')).toContainText('Default model (model)');
  await page.screenshot({ path: test.info().outputPath('benchmark-judge-base.png'), fullPage: true, animations: 'disabled' });
  await page.getByRole('tab', { name: 'Дополнительные настройки', exact: true }).click();
  await expect(page.getByRole('tab', { name: 'Дополнительные настройки', exact: true })).toHaveAttribute('aria-selected', 'true');
  const instruction = page.getByRole('group', { name: 'Дополнительная инструкция', exact: true });
  const schema = page.getByRole('group', { name: 'Дополнительная JSON-схема', exact: true });
  await expect(instruction.locator('.monaco-editor')).toBeVisible();
  await expect(schema.locator('.monaco-editor')).toBeVisible();
  const options = await page.evaluate(() => {
    const monaco = (window as unknown as { monaco: { editor: { getEditors(): editor.IStandaloneCodeEditor[] } } }).monaco;
    return monaco.editor.getEditors().filter(e => e.getDomNode()?.closest('.bm-judge-editor')).map(e => ({
      language: e.getModel()!.getLanguageId(), placeholder: e.getRawOptions().placeholder!, readOnly: e.getRawOptions().readOnly,
    }));
  });
  expect(options.map(o => o.language).sort()).toEqual(['json', 'plaintext']);
  expect(options.every(o => !o.readOnly)).toBe(true);
  const promptExample = options.find(o => o.language === 'plaintext')!.placeholder;
  const schemaExample = options.find(o => o.language === 'json')!.placeholder;
  expect(promptExample).toContain('e2e_test_coverage');
  expect(JSON.parse(schemaExample).properties.e2e_test_coverage).toMatchObject({ type: 'integer', minimum: 0, maximum: 100 });
  await instruction.locator('.monaco-editor').click({ position: { x: 100, y: 30 } });
  await page.keyboard.insertText(promptExample);
  await schema.locator('.monaco-editor').click({ position: { x: 100, y: 30 } });
  await page.evaluate(text => {
    const monaco = (window as unknown as { monaco: { editor: { getEditors(): editor.IStandaloneCodeEditor[] } } }).monaco;
    const instance = monaco.editor.getEditors().find(e => e.getDomNode()?.closest('.bm-judge-editor')
      && e.getModel()?.getLanguageId() === 'json')!;
    instance.trigger('test', 'paste', { text });
  }, schemaExample);
  await expect(schema.locator('.view-lines')).toContainText('e2e_test_coverage');
  // Switching tabs must preserve both editor models and the draft values.
  await page.getByRole('tab', { name: 'Базовые настройки', exact: true }).click();
  await page.getByRole('tab', { name: 'Дополнительные настройки', exact: true }).click();
  await expect(instruction.locator('.view-lines')).toContainText('e2e_test_coverage');
  await page.screenshot({ path: test.info().outputPath('benchmark-judge-additional.png'), fullPage: true, animations: 'disabled' });
  await next.click();
  await expect(page.locator('.bm-review-grid')).toContainText('ci: Jenkins · E2E');
  await next.click();
  await page.getByRole('button', { name: 'Сохранить', exact: true }).click();
  await expect.poll(() => submitted).toMatchObject({ externalGateBindings: { ci: 'jenkins-b' }, env: { branch: 'main' },
    additionalInstruction: promptExample, runModel: 'candidate-model', judgeModel: 'model' });
  expect(JSON.parse(submitted!.additionalSchemaJson as string)).toEqual(JSON.parse(schemaExample));
  expect(preflights).toEqual([project.id, otherProject.id, project.id]);
  expect(mcpPreflights).toEqual([project.id, otherProject.id, project.id]);
});
