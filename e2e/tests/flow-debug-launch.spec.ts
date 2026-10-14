import { test, expect, type APIRequestContext } from '@playwright/test';
import { World } from '../fixtures/api-world';
import { FlowDebugPage } from '../pages/FlowDebugPage';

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

test('flow-debug-launch: дебаг-ран запускается со страницы отладки флоу и доходит до гейта human_input', async ({ page, request }) => {
  const world = new World(request);
  const debugPage = new FlowDebugPage(page);
  const projectName = `e2e-v2-debug-${Date.now().toString(36)}`;
  let canonical = '';
  let existingRunIds = new Set<string>();

  try {
    await test.step('Дано: черновик smoke-flow, активный проект с одним репозиторием и зафиксирован список дебаг-ранов', async () => {
      await world.withProject({ name: projectName });
      await world.importFlow('smoke');
      const flowId = (world.flowCanonicalName ?? '').split('@')[0]!;
      const versions = (await apiGet(request, `/api/flows/${flowId}/versions`, world.authHeaders())) as VersionEntry[];
      const draft = versions.find((v) => String(v.status).toLowerCase() === 'draft');
      expect(draft, 'smoke-flow has a draft after importFlow').toBeTruthy();
      canonical = draft!.canonical_name ?? `${flowId}@${draft!.version}`;
      existingRunIds = new Set(await debugRunIds(request, canonical, world.adminToken));
    });

    await test.step('Когда: configurator открывает страницу отладки, в модалке выбирает проект и запускает Run Draft', async () => {
      await debugPage.open(canonical);
      await debugPage.clickRunDraft();
      await debugPage.chooseProject(projectName);
      await debugPage.fillFeatureRequest('flow-debug-launch e2e: запуск дебаг-рана smoke-flow');
      await debugPage.confirmRunDraft();
    });

    await test.step('Тогда: в списке дебаг-ранов появляется новый ран и он останавливается на гейте human_input', async () => {
      let newRunId = '';
      await expect.poll(async () => {
        const ids = await debugRunIds(request, canonical, world.adminToken);
        newRunId = ids.find((id) => !existingRunIds.has(id)) ?? '';
        return newRunId;
      }, { timeout: 15000, intervals: [1000] }).toBeTruthy();

      world.runId = newRunId;
      await expect.poll(async () => (await world.getRun())?.status, { timeout: 30000, intervals: [1000] }).toBe('waiting_gate');
      await expect.poll(async () => (await world.getRun())?.current_gate?.gate_kind, { timeout: 15000, intervals: [1000] }).toBe('human_input');
      await expect(debugPage.runRow(newRunId)).toBeVisible({ timeout: 15000 });
    });
  } finally {
    if (world.runId) await world.cancelRun();
  }
});
