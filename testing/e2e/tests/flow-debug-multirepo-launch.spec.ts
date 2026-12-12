import { test, expect, type APIRequestContext } from '@playwright/test';
import { World } from '../fixtures/api-world';
import { FlowDebugPage } from '../pages/FlowDebugPage';
import { TESTIDS } from '../../../frontend/src/shared/testids/testids';

type VersionEntry = { version: string; status?: string; canonical_name?: string };
type DebugRunEntry = { run_id?: string };

async function apiGet(request: APIRequestContext, url: string, headers: Record<string, string>): Promise<unknown> {
  const res = await request.get(url, { headers });
  expect(res.ok(), `GET ${url} failed: HTTP ${res.status()}`).toBeTruthy();
  const body = (await res.json()) as { data?: unknown };
  return body?.data ?? body;
}

async function debugRunIds(request: APIRequestContext, canonical: string, token: string): Promise<string[]> {
  const runs = (await apiGet(
    request,
    `/api/runs/debug?canonicalName=${encodeURIComponent(canonical)}`,
    { Authorization: `Bearer ${token}` },
  )) as DebugRunEntry[];
  return (Array.isArray(runs) ? runs : []).map((r) => String(r.run_id ?? '')).filter(Boolean);
}

test('flow-debug-multirepo-launch: дебаг-ран мультирепо-проекта идёт с обоими репозиториями', async ({ page, request }) => {
  const world = new World(request);
  const debugPage = new FlowDebugPage(page);
  const projectName = `e2e-v2-debug-mr-${Date.now().toString(36)}`;
  let canonical = '';
  let existingRunIds = new Set<string>();

  try {
    await test.step('Дано: черновик smoke-flow и активный проект с двумя репозиториями', async () => {
      await world.importFlow('smoke');
      await world.withProject({
        name: projectName,
        repositories: [
          { alias: 'main', repo_url: world.makeRepo(), default_branch: 'main' },
          { alias: 'secondary', repo_url: world.makeRepo(), default_branch: 'main' },
        ],
      });
      const flowId = (world.flowCanonicalName ?? '').split('@')[0]!;
      const versions = (await apiGet(request, `/api/flows/${flowId}/versions`, world.authHeaders())) as VersionEntry[];
      const draft = versions.find((v) => String(v.status).toLowerCase() === 'draft');
      expect(draft, 'smoke-flow has a draft after importFlow').toBeTruthy();
      canonical = draft!.canonical_name ?? `${flowId}@${draft!.version}`;
      existingRunIds = new Set(await debugRunIds(request, canonical, world.adminToken));
    });

    await test.step('Когда: configurator в модалке выбирает проект — просто выбор репозиториев, оба предвыбраны', async () => {
      await debugPage.open(canonical);
      await debugPage.clickRunDraft();
      await debugPage.chooseProject(projectName);
      const dialog = debugPage.dialog();
      // Репо-секция рендерится (мультирепо-проект), оба алиаса предвыбраны по умолчанию.
      const repoSelect = dialog.getByTestId(TESTIDS.flowDebug.runDraftRepoSelect);
      await expect(repoSelect).toBeVisible();
      await expect(repoSelect.getByText('main')).toBeVisible();
      await expect(repoSelect.getByText('secondary')).toBeVisible();
      // Single-repo драфт: единственный контроль — выбор репо; соответствие алиасов
      // вычисляется автоматически (identity), flow_repository_alias — скрытый автодефолт.
      await debugPage.fillFeatureRequest('flow-debug-multirepo e2e: дебаг-ран с двумя репозиториями');
      await debugPage.confirmRunDraft();
    });

    await test.step('Тогда: дебаг-ран создаётся с двумя репо-строками и доходит до гейта human_input', async () => {
      let newRunId = '';
      await expect.poll(async () => {
        const ids = await debugRunIds(request, canonical, world.adminToken);
        newRunId = ids.find((id) => !existingRunIds.has(id)) ?? '';
        return newRunId;
      }, { timeout: 15000, intervals: [1000] }).toBeTruthy();

      world.runId = newRunId;
      await expect.poll(async () => (await world.getRun())?.status, { timeout: 30000, intervals: [1000] }).toBe('waiting_gate');
      await expect.poll(async () => (await world.getRun())?.current_gate?.gate_kind, { timeout: 5000, intervals: [1000] }).toBe('human_input');
      const repositories = await world.runRepositories();
      expect(repositories.map((repository) => repository.alias).sort()).toEqual(['main', 'secondary']);
    });
  } finally {
    // Не оставляем waiting_gate-ран (воркспейс + склонированные репо) на общем стенде.
    // Best-effort: ран мог уже уйти с гейта — уборка не должна маскировать первопричину.
    if (world.runId) {
      try {
        await world.cancelRun();
      } catch {
        // ignore
      }
    }
  }
});
