import { randomUUID } from 'node:crypto';
import { once } from 'node:events';
import type { Server } from 'node:http';
import type { AddressInfo } from 'node:net';
import { fileURLToPath } from 'node:url';
import { expect, test } from '@playwright/test';
import { World } from '../fixtures/api-world';

const claudeBridge = fileURLToPath(new URL('../node_modules/.bin/claude-agent-acp', import.meta.url));
const mcpCommand = fileURLToPath(new URL('../../tools/mcp-server/mcp-server.sh', import.meta.url));
const expectDiagnostic = expect.configure({ timeout: 25_000 });
let previousCommand: string;

test.beforeAll(async ({ request }) => {
  const headers = new World(request).authHeaders();
  const current = await request.get('/api/settings/runtime', { headers });
  expect(current.ok()).toBe(true);
  const settings = (await current.json()).data;
  expect(settings.coding_agent).toBe('claude');
  previousCommand = settings.agent_launch_command;
  const updated = await request.put('/api/settings/runtime', {
    headers, data: { coding_agent: 'claude', agent_launch_command: JSON.stringify(claudeBridge) },
  });
  expect(updated.ok()).toBe(true);
});

test.afterAll(async ({ request }) => {
  if (previousCommand) {
    const restored = await request.put('/api/settings/runtime', {
      headers: new World(request).authHeaders(), data: { coding_agent: 'claude', agent_launch_command: previousCommand },
    });
    expect(restored.ok()).toBe(true);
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
  await expectDiagnostic(result()).toContainText('claude');
  await expectDiagnostic(result()).toContainText('Tools returned: 2');
  await result().locator('summary').click();
  await expect(result().locator('pre')).toContainText('get_ticket');
  const list = await request.get('/api/settings/mcp-servers', { headers: world.authHeaders() });
  expect((await list.json()).data.some((s: { canonical_name: string }) => s.canonical_name === name)).toBe(false);

  await dialog.getByLabel('Command', { exact: true }).fill('missing-diagnostic-command');
  await expect(result()).toHaveCount(0);
  await check();
  await expectDiagnostic(result()).toContainText('Claude MCP status failed');
  await dialog.getByLabel('Command', { exact: true }).fill(mcpCommand);
  await dialog.getByRole('button', { name: 'Add', exact: true }).click();
  await expect(dialog).toHaveCount(0);
  await page.getByRole('row').filter({ has: page.getByText(name, { exact: true }) }).getByRole('button', { name: 'Edit', exact: true }).click();
  dialog = page.getByRole('dialog');
  await check();
  await expectDiagnostic(result()).toContainText('Tools returned: 2');
});

test('project HTTP diagnostics supply the rendered bearer credential to the selected agent', async ({ request }) => {
  test.slow();
  const world = new World(request);
  await world.withProject();
  const { createMcpHttpServer } = await import(new URL('../../tools/mcp-server/http-server.js', import.meta.url).href);
  const token = randomUUID();
  const server: Server = createMcpHttpServer({ bearerToken: token });
  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  const url = `http://127.0.0.1:${(server.address() as AddressInfo).port}/mcp`;
  const check = async (value: string) => {
    const response = await request.post(`/api/projects/${world.projectId}/mcp-servers/diagnose`, {
      headers: world.authHeaders(), data: { canonical_name: 'http-draft', config: {
        connection: { type: 'REMOTE_ENDPOINT', url,
          auth: { type: 'BEARER', token: { kind: 'SECRET', value } } },
      } },
    });
    expect(response.ok()).toBe(true);
    return (await response.json()).data;
  };
  try {
    expect(await check(token)).toMatchObject({ success: true, agent: 'claude', tool_count: 2 });
    expect(await check('incorrect')).toMatchObject({
      success: false, agent: 'claude', stage: 'AGENT_STATUS', error: expect.stringMatching(/^Claude MCP status (needs-auth|failed)/),
    });
  } finally {
    await server[Symbol.asyncDispose]();
  }
});
