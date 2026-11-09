import { expect, type APIRequestContext, type Page } from '@playwright/test';
import { World } from './api-world';
import { FlowDebugPage } from '../pages/FlowDebugPage';

export async function startDebugRun(page: Page, request: APIRequestContext, fixture: string): Promise<World> {
  const world = new World(request);
  const projectName = `debug-${fixture}-${Date.now().toString(36)}`;
  await world.withProject({ name: projectName });
  await world.importFlow(fixture);
  const debug = new FlowDebugPage(page);
  await debug.open(world.flowCanonicalName!);
  await debug.clickRunDraft();
  await debug.chooseProject(projectName);
  await debug.fillFeatureRequest(`Full debug journey for ${fixture}`);
  await debug.confirmRunDraft();
  let runId: string | null = null;
  await expect.poll(async () => {
    const response = await request.get(`/api/runs/debug?canonicalName=${encodeURIComponent(world.flowCanonicalName!)}`,
      { headers: world.authHeaders() });
    expect(response.ok(), await response.text()).toBeTruthy();
    const runs = ((await response.json()) as { data: Array<{ run_id: string }> }).data;
    runId = runs[0]?.run_id ?? null;
    return runId;
  }, { timeout: 20_000 }).not.toBeNull();
  world.runId = runId;
  return world;
}

export async function nodeAttempts(request: APIRequestContext, world: World, nodeId: string): Promise<number> {
  const response = await request.get(`/api/runs/${world.runId}/nodes`, { headers: world.authHeaders() });
  expect(response.ok(), await response.text()).toBeTruthy();
  const nodes = ((await response.json()) as { data: Array<{ node_id: string }> }).data;
  return nodes.filter(node => node.node_id === nodeId).length;
}
