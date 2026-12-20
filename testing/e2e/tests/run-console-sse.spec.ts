import { randomUUID } from 'node:crypto';
import { expect, test, type APIResponse, type Page } from '@playwright/test';
import { World } from '../fixtures/api-world';
import { GateConsole } from '../pages/GateConsole';
import { RunConsolePage } from '../pages/RunConsolePage';

const sseEnabled = (process.env.HGSDLC_E2E_RUN_EVENTS ?? 'true') === 'true';

async function data<T>(response: APIResponse): Promise<T> {
  expect(response.ok(), `HTTP ${response.status()}: ${await response.text()}`).toBeTruthy();
  const payload = await response.json() as { data?: T } & T;
  return payload.data ?? payload;
}

function observeRequests(page: Page) {
  const requests: URL[] = [];
  const statuses: { url: URL; status: number }[] = [];
  page.on('request', request => {
    if (request.method() === 'GET') requests.push(new URL(request.url()));
  });
  page.on('response', response => {
    if (response.request().method() === 'GET') {
      statuses.push({ url: new URL(response.url()), status: response.status() });
    }
  });
  return {
    count: (path: string) => requests.filter(url => url.pathname === path).length,
    streamCount: (runId: string) => requests.filter(url =>
      url.pathname === '/api/events/runs' && url.searchParams.get('runId') === runId).length,
    streamStatus: (runId: string) => statuses.find(({ url }) =>
      url.pathname === '/api/events/runs' && url.searchParams.get('runId') === runId)?.status,
    terminalListStreamStatus: () => statuses.find(({ url }) =>
      url.pathname === '/api/events/runs' && url.searchParams.get('status') === 'completed')?.status,
  };
}

test('run console refreshes the open gate discussion and terminal list in the configured transport', async ({ page, request }) => {
  test.setTimeout(90_000);
  const world = new World(request);
  await world.withProject();
  await world.publishFlow('artifact-comments-approval');
  await world.launchRun({ debugMode: false });
  const gateId = await world.waitForGate('human_approval');
  const runId = world.runId!;
  const commentsPath = `/api/runtime/gates/${gateId}/review-comments`;
  const reviewPath = `/api/runtime/gates/${gateId}/review`;
  const changesPath = `/api/gates/${gateId}/changes`;
  const sourcePath = '.hgsdlc/nodes/produce/attempt-1/report.md';
  const source = await data<{ artifact_context: { workspace_path: string; content_sha256: string } }>(
    await request.get(`/api/gates/${gateId}/diff`, { headers: world.authHeaders(), params: { path: sourcePath } }),
  );
  const selection = {
    artifact_context: {
      workspace_path: source.artifact_context.workspace_path,
      content_sha256: source.artifact_context.content_sha256,
    },
    range: { start_line: 1, start_column: 1, end_line: 1, end_column: 18 },
    selected_text: 'original document',
  };
  await page.addInitScript(() => localStorage.setItem('hg-i18n-lang', 'en'));
  await page.setViewportSize({ width: 1440, height: 1000 });
  const network = observeRequests(page);
  await new RunConsolePage(page).openAtGate(runId);
  await expect.poll(() => network.streamStatus(runId)).toBe(sseEnabled ? 200 : 204);
  await expect.poll(() => network.count(commentsPath)).toBeGreaterThan(0);
  await expect.poll(() => network.count(reviewPath)).toBeGreaterThan(0);
  await expect.poll(() => network.count(changesPath)).toBeGreaterThan(0);
  // Allow the initial snapshot and the REST baseline to settle before the idle window.
  await page.waitForTimeout(1000);
  const commentsBefore = network.count(commentsPath);
  const reviewBefore = network.count(reviewPath);
  const changesBefore = network.count(changesPath);
  await page.waitForTimeout(11_000); // Longer than two gate polling intervals.
  if (sseEnabled) {
    expect(network.streamCount(runId)).toBe(1);
    expect(network.count(commentsPath)).toBe(commentsBefore);
    expect(network.count(reviewPath)).toBe(reviewBefore);
    expect(network.count(changesPath)).toBe(changesBefore);
  } else {
    expect(network.count(commentsPath)).toBeGreaterThan(commentsBefore);
    expect(network.count(reviewPath)).toBeGreaterThan(reviewBefore);
  }
  const commentsBeforeMutation = network.count(commentsPath);
  const changesBeforeMutation = network.count(changesPath);
  const { context_signature } = await data<{ context_signature: string }>(
    await request.post(`${commentsPath}/context`, { headers: world.authHeaders(), data: selection }),
  );
  const body = 'Discussion written by another client';
  await data(await request.post(commentsPath, {
    headers: world.authHeaders(), data: {
      ...selection, context_signature, body, client_request_id: randomUUID(),
    },
  }));
  await expect.poll(() => network.count(commentsPath), { timeout: 15_000 }).toBeGreaterThan(commentsBeforeMutation);
  if (sseEnabled) expect(network.count(changesPath)).toBe(changesBeforeMutation);
  // Opening the drawer only after the background read proves the new discussion reached the mounted Gate.
  const gate = new GateConsole(page);
  const drawer = await gate.openRework();
  await expect(drawer.getByRole('checkbox', { name: new RegExp(body) })).toBeVisible();

  // Approve through the existing Gate UI on a standalone page, then check the terminal-only list.
  await gate.open(runId, gateId, 'human_approval');
  await gate.approve();
  await world.waitForStatus('completed');
  await page.goto(`/#/run-console?status=completed&search=${runId}`);
  await expect(page.getByTestId('run-list-row-link')).toHaveCount(1);
  await expect.poll(network.terminalListStreamStatus).toBe(sseEnabled ? 200 : 204);
  await page.waitForTimeout(1000);
  const listBefore = network.count('/api/runs');
  const countBefore = network.count('/api/runs/count');
  await page.waitForTimeout(11_000); // Longer than the run list polling interval.
  if (sseEnabled) {
    expect(network.count('/api/runs')).toBe(listBefore);
    expect(network.count('/api/runs/count')).toBe(countBefore);
  } else {
    expect(network.count('/api/runs')).toBeGreaterThan(listBefore);
    expect(network.count('/api/runs/count')).toBeGreaterThan(countBefore);
  }
});

test('run console polls the log only while the running attempt viewer is visible', async ({ page, request }) => {
  test.setTimeout(60_000);
  const world = new World(request);
  await world.withProject();
  await world.importFlow('run-console-sse-log');
  await world.launchRun();
  const runId = world.runId!;
  try {
    await world.waitForStatus('running');
    const nodesPath = `/api/runs/${runId}/nodes`;
    await expect.poll(async () => (await data<{ node_execution_id: string; status: string }[]>(
      await request.get(nodesPath, { headers: world.authHeaders() }),
    )).some(node => node.status === 'running')).toBe(true);
    const nodes = await data<{ node_execution_id: string; status: string }[]>(
      await request.get(nodesPath, { headers: world.authHeaders() }),
    );
    const logPath = `${nodesPath}/${nodes.find(node => node.status === 'running')!.node_execution_id}/log`;
    const network = observeRequests(page);
    await page.addInitScript(() => localStorage.setItem('hg-i18n-lang', 'en'));
    await page.setViewportSize({ width: 1440, height: 1000 });
    await new RunConsolePage(page).open(runId);
    await page.locator('.run-console-debug-exec-item').filter({ hasText: 'logger' }).click();
    await expect.poll(() => network.count(logPath)).toBeGreaterThan(0);
    const visibleBefore = network.count(logPath);
    await expect.poll(() => network.count(logPath), { timeout: 8000 }).toBeGreaterThan(visibleBefore);
    const info = page.getByTestId('run-panel-bottom');
    await info.getByRole('button', { name: 'Collapse Information panel', exact: true }).click();
    await expect(info.getByRole('button', { name: 'Expand Information panel', exact: true })).toBeVisible();
    const hiddenBefore = network.count(logPath);
    await page.waitForTimeout(6000);
    expect(network.count(logPath)).toBe(hiddenBefore);
    await info.getByRole('button', { name: 'Expand Information panel', exact: true }).click();
    await expect.poll(() => network.count(logPath), { timeout: 8000 }).toBeGreaterThan(hiddenBefore);
  } finally {
    if ((await world.getRun()).status === 'running') await world.cancelRun();
  }
});
