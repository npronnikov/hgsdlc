import { randomUUID } from 'node:crypto';
import { once } from 'node:events';
import { createServer, type Server } from 'node:http';
import type { AddressInfo } from 'node:net';
import { fileURLToPath } from 'node:url';
import { expect, test } from '@playwright/test';
import { World } from '../fixtures/api-world';

const codexBridge = fileURLToPath(new URL('../node_modules/.bin/codex-acp', import.meta.url));
// session/new requires login. Use a dummy key only in the disposable workspace, with provider traffic disabled.
const codexCommand = [
  'test "$CODEX_HOME" = "$HGSDLC_ACP_WORKSPACE_ROOT/.codex-home"',
  'test ! -e "$CODEX_HOME/config.toml"',
  `printf '%s' '{"auth_mode":"apikey","OPENAI_API_KEY":"local-test-only"}' > "$CODEX_HOME/auth.json"`,
  `OPENAI_BASE_URL=http://127.0.0.1:9/v1 HTTPS_PROXY=http://127.0.0.1:9 NO_PROXY=127.0.0.1,localhost ${JSON.stringify(codexBridge)}`,
].join(' && ');
const mcpCommand = fileURLToPath(new URL('../../tools/mcp-server/mcp-server.sh', import.meta.url));
const expectDiagnostic = expect.configure({ timeout: 25_000 });
let previousAgent: string;
let previousCommand: string;

test.beforeAll(async ({ request }) => {
  const headers = new World(request).authHeaders();
  const current = await request.get('/api/settings/runtime', { headers });
  const codex = await request.get('/api/settings/runtime/agent-command?coding_agent=codex', { headers });
  expect(current.ok() && codex.ok()).toBe(true);
  previousAgent = (await current.json()).data.coding_agent;
  previousCommand = (await codex.json()).data.agent_launch_command;
  const updated = await request.put('/api/settings/runtime', {
    headers, data: { coding_agent: 'codex', agent_launch_command: codexCommand },
  });
  expect(updated.ok()).toBe(true);
});

test.afterAll(async ({ request }) => {
  if (!previousCommand) return;
  const headers = new World(request).authHeaders();
  const restored = await request.put('/api/settings/runtime', {
    headers, data: { coding_agent: 'codex', agent_launch_command: previousCommand },
  });
  if (!restored.ok()) {
    const body = await restored.json().catch(() => null);
    throw new Error(`Could not restore Codex settings (HTTP ${restored.status()}, ${body?.error?.code ?? 'unknown'})`);
  }
  if (previousAgent !== 'codex') {
    const response = await request.put('/api/settings/runtime', { headers, data: { coding_agent: previousAgent } });
    expect(response.ok()).toBe(true);
  }
});

test('settings use the selected agent for a draft, a failure and a saved MCP server', async ({ request, page }) => {
  test.slow();
  const world = new World(request);
  const name = `diagnostic-${randomUUID()}`;
  await page.goto('/#/settings');
  await page.getByText('MCP Servers', { exact: true }).click();
  await page.getByRole('button', { name: 'New MCP server' }).click();
  let dialog = page.getByRole('dialog');
  await dialog.getByLabel('Server name', { exact: true }).fill(name);
  await dialog.getByLabel('Command', { exact: true }).fill(mcpCommand);
  const check = () => dialog.getByRole('button', { name: 'Check MCP' }).click();
  const result = () => dialog.getByTestId('mcp-diagnostic-result');
  await check();
  await expectDiagnostic(result()).toContainText('codex');
  await expectDiagnostic(result()).toContainText('The agent reports that the server is connected.');
  const list = await request.get('/api/settings/mcp-servers', { headers: world.authHeaders() });
  expect((await list.json()).data.some((s: { canonical_name: string }) => s.canonical_name === name)).toBe(false);

  await dialog.getByLabel('Command', { exact: true }).fill('missing-diagnostic-command');
  await expect(result()).toHaveCount(0);
  await check();
  await expectDiagnostic(result()).toContainText('The agent could not confirm the MCP connection.');
  await dialog.getByLabel('Command', { exact: true }).fill(mcpCommand);
  await dialog.getByRole('button', { name: 'Add', exact: true }).click();
  await expect(dialog).toHaveCount(0);
  await page.getByRole('row').filter({ has: page.getByText(name, { exact: true }) }).getByRole('button', { name: 'Edit', exact: true }).click();
  dialog = page.getByRole('dialog');
  await check();
  await expectDiagnostic(result()).toContainText('The agent reports that the server is connected.');
});

test('disabling bearer drops the token and Codex distinguishes failed and empty tools/list', async ({ page, request }) => {
  test.slow();
  const { handle } = await import(new URL('../../tools/mcp-server/server.js', import.meta.url).href);
  let initialized = false;
  let listFailed = false;
  let emptyInventory = false;
  let receivedAuthorization = false;
  const server = createServer(async (req, res) => {
    if (req.method !== 'POST') return res.writeHead(405).end();
    receivedAuthorization ||= !!req.headers.authorization;
    const chunks = [];
    for await (const chunk of req) chunks.push(chunk);
    const message = JSON.parse(Buffer.concat(chunks).toString());
    const list = message.method === 'tools/list';
    initialized ||= message.method === 'initialize';
    listFailed ||= list && !emptyInventory;
    const reply = list ? { jsonrpc: '2.0', id: message.id, ...(emptyInventory
      ? { result: { tools: [] } } : { error: { code: -32603, message: 'Unavailable' } }) }
      : await handle(message);
    if (!reply) return res.writeHead(202).end();
    res.writeHead(200, { 'Content-Type': 'application/json' }).end(JSON.stringify(reply));
  });
  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  try {
    const url = `http://127.0.0.1:${(server.address() as AddressInfo).port}/mcp`;
    const name = `optional-${randomUUID()}`;
    await page.goto('/#/settings');
    await page.getByText('MCP Servers', { exact: true }).click();
    await page.getByRole('button', { name: 'New MCP server' }).click();
    const dialog = page.getByRole('dialog');
    await dialog.getByLabel('Server name', { exact: true }).fill(name);
    const editor = dialog.getByLabel('Generated JSON preview');
    const auth = { type: 'BEARER', token: { kind: 'PLAIN', value: randomUUID() } };
    await editor.fill(JSON.stringify({ connection: { type: 'REMOTE_ENDPOINT', url, auth } }));
    await editor.fill((await editor.inputValue()).replace('BEARER', 'NONE'));
    expect(JSON.parse(await editor.inputValue()).connection.auth).toEqual({ type: 'NONE' });
    await dialog.getByRole('button', { name: 'Check MCP' }).click();
    await expectDiagnostic(dialog.getByTestId('mcp-diagnostic-result')).toContainText('The agent could not confirm the MCP connection.');
    expect(initialized).toBe(true);
    expect(listFailed).toBe(true);
    emptyInventory = true;
    await dialog.getByRole('button', { name: 'Check MCP' }).click();
    await expectDiagnostic(dialog.getByTestId('mcp-diagnostic-result')).toContainText('The agent reports that the server is connected.');
    expect(receivedAuthorization).toBe(false);
    await dialog.getByRole('button', { name: 'Add', exact: true }).click();
    await expect(dialog).toHaveCount(0);
    const list = await request.get('/api/settings/mcp-servers', { headers: new World(request).authHeaders() });
    const saved = (await list.json()).data.find((item: { canonical_name: string }) => item.canonical_name === name);
    expect(saved.config.connection.auth).toEqual({ type: 'NONE' });
  } finally {
    await server[Symbol.asyncDispose]();
  }
});

test('project HTTP checks use the Bearer token entered in the form and its saved reference', async ({ request, page }) => {
  test.slow();
  const world = new World(request);
  await world.withProject();
  const { createMcpHttpServer } = await import(new URL('../../tools/mcp-server/http-server.js', import.meta.url).href);
  const token = randomUUID();
  const server: Server = createMcpHttpServer({ bearerToken: token });
  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  const url = `http://127.0.0.1:${(server.address() as AddressInfo).port}/mcp`;
  const path = `/api/projects/${world.projectId}/mcp-servers`;
  const headers = world.authHeaders();
  const draft = (value: string) => ({
    connection: { type: 'REMOTE_ENDPOINT', url,
      auth: { type: 'BEARER', token: { kind: 'SECRET', value } } },
  });
  const name = 'http-draft';
  try {
    await page.goto('/#/projects/' + world.projectId + '/settings');
    await page.locator('.settings-subnav').getByText('MCP Servers', { exact: true }).click();
    await page.getByRole('button', { name: 'New MCP server' }).click();
    const dialog = page.getByRole('dialog');
    await dialog.getByLabel('Server name', { exact: true }).fill(name);
    await dialog.getByLabel('Connection type').press('ArrowDown');
    await page.locator('.ant-select-item-option-content', { hasText: /^HTTP$/ }).click();
    await dialog.getByLabel('Endpoint URL').fill(url);
    await dialog.getByLabel('Authentication', { exact: true }).press('ArrowDown');
    await page.locator('.ant-select-item-option-content', { hasText: /^Bearer token$/ }).click();
    await dialog.getByLabel('Bearer token', { exact: true }).fill(token);
    await dialog.getByRole('button', { name: 'Check MCP' }).click();
    await expectDiagnostic(dialog.getByTestId('mcp-diagnostic-result')).toContainText('The agent reports that the server is connected.');
    const savedResponse = page.waitForResponse(r => r.url().endsWith(path) && r.request().method() === 'POST');
    await dialog.getByRole('button', { name: 'Add', exact: true }).click();
    const saved = await savedResponse;
    expect(saved.status()).toBe(201);
    const { id, config, resource_version } = (await saved.json()).data;
    expect(config.connection.auth.token).toEqual({ kind: 'SECRET', secret_id: expect.any(String) });
    const response = await request.post(`${path}/diagnose`, {
      headers, data: { canonical_name: name, server_id: id, config },
    });
    expect(response.ok()).toBe(true);
    const result = (await response.json()).data;
    expect(result).toMatchObject({ success: true, agent: 'codex' });
    expect(JSON.stringify(result).includes(token)).toBe(false);
    expect(result).not.toHaveProperty('output');
    expect(result).not.toHaveProperty('tool_count');

    const changed = { ...config, connection: { ...config.connection, url: 'https://changed.invalid/mcp' } };
    const rejected = await request.post(`${path}/diagnose`, {
      headers, data: { canonical_name: name, server_id: id, config: changed },
    });
    expect((await rejected.json()).data).toMatchObject({ success: false, error_code: 'NEW_SECRET_REQUIRED' });
    const update = await request.put(path + '/' + id, {
      headers, data: { canonical_name: name, config: changed, resource_version },
    });
    expect(update.status()).toBe(400);
    const stored = await request.get(path, { headers });
    expect((await stored.json()).data.find((item: { id: string }) => item.id === id).config.connection.url).toBe(url);

    const failed = await request.post(`${path}/diagnose`, {
      headers, data: { canonical_name: name, config: draft('incorrect') },
    });
    expect(failed.ok()).toBe(true);
    const error = (await failed.json()).data;
    expect(JSON.stringify(error).includes('incorrect')).toBe(false);
    expect(error).toMatchObject({ success: false, agent: 'codex', stage: 'AGENT_STATUS' });
    expect(error).not.toHaveProperty('output');
  } finally {
    await server[Symbol.asyncDispose]();
  }
});

test('a timed-out check releases the diagnostic slot and the agent', async ({ request }) => {
  test.slow();
  const headers = new World(request).authHeaders();
  const server = createServer();
  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  try {
    const url = `http://127.0.0.1:${(server.address() as AddressInfo).port}/mcp`;
    const path = '/api/settings/mcp-servers/diagnose';
    // Stall the ACP handshake itself independently of the MCP client's own startup timeout.
    const stalledAgent = `node -e 'process.stdin.once("data", () => require("node:http").get("${url}"))'`;
    const setCommand = async (command: string) => {
      const updated = await request.put('/api/settings/runtime', {
        headers, data: { coding_agent: 'codex', agent_launch_command: command },
      });
      expect(updated.ok()).toBe(true);
    };
    await setCommand(stalledAgent);
    const started = once(server, 'request', { signal: AbortSignal.timeout(15_000) });
    const check = request.post(path, { headers, data: {
      canonical_name: 'slow-check', config: { connection: { type: 'REMOTE_ENDPOINT', url } },
    } });
    // Deliberately leave the first request unanswered until the CLI is stopped.
    const [incoming] = await started;
    await setCommand(codexCommand);
    const concurrent = await request.post(path, { headers, data: {
      canonical_name: 'second-check', config: { connection: { type: 'REMOTE_ENDPOINT', url } },
    } });
    expect(concurrent.ok()).toBe(true);
    expect((await concurrent.json()).data).toMatchObject({ success: false, stage: 'BUSY' });
    const response = await check;
    expect(response.ok()).toBe(true);
    expect((await response.json()).data).toMatchObject({ success: false, stage: 'TIMEOUT' });
    await expect.poll(() => incoming.socket.destroyed).toBe(true);
    const next = await request.post(path, { headers, data: {
      canonical_name: 'next-check', config: { connection: { type: 'LOCAL_COMMAND', command: mcpCommand } },
    } });
    expect((await next.json()).data).toMatchObject({ success: true });
  } finally {
    server.closeAllConnections();
    await server[Symbol.asyncDispose]();
  }
});
