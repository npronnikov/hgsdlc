import { spawn, type ChildProcessWithoutNullStreams } from 'node:child_process';
import { once } from 'node:events';
import { randomUUID } from 'node:crypto';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { expect, test } from '@playwright/test';
import { World } from '../fixtures/api-world';

const here = dirname(fileURLToPath(import.meta.url));

async function startService(
  command: string,
  args: string[],
  env: NodeJS.ProcessEnv,
  pattern: RegExp,
  stream: 'stdout' | 'stderr',
): Promise<{ child: ChildProcessWithoutNullStreams; address: string }> {
  const child = spawn(command, args, { env, stdio: ['pipe', 'pipe', 'pipe'] });
  const address = await new Promise<string>((resolveAddress, reject) => {
    let output = '';
    const timeout = setTimeout(() => reject(new Error(`service startup timed out: ${output}`)), 10_000);
    child.once('error', (error) => { clearTimeout(timeout); reject(error); });
    child.once('exit', (code) => { clearTimeout(timeout); reject(new Error(`service exited ${code}: ${output}`)); });
    child[stream].setEncoding('utf8').on('data', (chunk) => {
      output += String(chunk);
      const match = pattern.exec(output);
      if (match) { clearTimeout(timeout); resolveAddress(match[1]); }
    });
  });
  return { child, address };
}

async function stopService(child: ChildProcessWithoutNullStreams | undefined): Promise<void> {
  if (!child || child.exitCode !== null) return;
  child.kill();
  await once(child, 'close');
}

test('developer integrations: configure Jenkins and MCP on an isolated team project', async ({ request }) => {
  const world = new World(request);
  const tag = randomUUID().slice(0, 8);
  const username = `journey_dev_${tag}`;
  const password = `e2e-${randomUUID()}`;
  let jenkins: ChildProcessWithoutNullStreams | undefined;
  let mcp: ChildProcessWithoutNullStreams | undefined;

  try {
    await world.withNewTeam(`Integrations ${tag}`);
    await world.withUser({ username, password, teamRole: 'DEV', teamId: world.teamId });
    await world.withProject({ name: `Integrations project ${tag}`, teamId: world.teamId });
    const devToken = await world.userToken(username);

    await test.step('DEV saves a Jenkins adapter and checks the emulator connection', async () => {
      const started = await startService(
        process.execPath,
        [resolve(here, '../../tools/jenkins-emulator/server.js')],
        { ...process.env, PORT: '0', EMULATOR_MODE: 'polling', MODE: 'sequence' },
        /Jenkins emulator: (http:\/\/127\.0\.0\.1:\d+)/,
        'stdout',
      );
      jenkins = started.child;
      const adapter = await request.post(`/api/projects/${world.projectId}/external-gates/adapters`, {
        headers: world.authHeaders(devToken),
        data: {
          providerType: 'jenkins',
          displayName: `Journey Jenkins ${tag}`,
          configYaml: `connection:\n  baseUrl: ${started.address}\n  username: svc-e2e\n  crumb: auto\njob:\n  path: e2e/gate-job\n`,
          secretInput: 'e2e-only-token',
          activate: true,
          completion_mode: 'polling',
          completion_timeout_seconds: 300,
          poll_interval_seconds: 5,
        },
      });
      expect(adapter.ok(), await adapter.text()).toBe(true);
      const body = (await adapter.json()) as { data?: { id?: string; status?: string; secret_configured?: boolean; secretInput?: string } };
      expect(body.data?.status).toBe('active');
      expect(body.data?.secret_configured).toBe(true);
      expect(body.data?.secretInput).toBeUndefined();
      const connection = await request.post(
        `/api/projects/${world.projectId}/external-gates/adapters/${body.data?.id}/test-connection`,
        { headers: world.authHeaders(devToken) },
      );
      expect(connection.ok(), await connection.text()).toBe(true);
      const result = (await connection.json()) as { data?: { ok?: boolean } };
      expect(result.data?.ok).toBe(true);
    });

    await test.step('DEV connects an MCP endpoint and calls get_ticket through its real protocol', async () => {
      const started = await startService(
        resolve(here, '../../tools/mcp-server/mcp-http.sh'),
        [],
        { ...process.env, MCP_HTTP_HOST: '127.0.0.1', MCP_HTTP_PORT: '0' },
        /MCP_HTTP_PORT=(\d+)/,
        'stderr',
      );
      mcp = started.child;
      const url = `http://127.0.0.1:${started.address}/mcp`;
      const config = { connection: { type: 'REMOTE_ENDPOINT', url, auth: { type: 'NONE' } } };
      const created = await request.post(`/api/projects/${world.projectId}/mcp-servers`, {
        headers: world.authHeaders(devToken),
        data: { canonical_name: 'demo-ticket', description: 'Demo ticket MCP', enabled: true, config },
      });
      expect(created.ok(), await created.text()).toBe(true);
      const body = (await created.json()) as { data?: { canonical_name?: string; scope?: string; enabled?: boolean } };
      expect(body.data).toMatchObject({ canonical_name: 'demo-ticket', scope: 'PROJECT', enabled: true });

      const preview = await request.post(`/api/projects/${world.projectId}/mcp-servers/render-preview`, {
        headers: world.authHeaders(devToken),
        data: { coding_agent: 'claude', canonical_name: 'demo-ticket', config },
      });
      expect(preview.ok(), await preview.text()).toBe(true);
      expect(await preview.text()).toContain(url);

      const rpc = (id: number, method: string, params?: unknown) => fetch(url, {
        method: 'POST',
        headers: {
          Accept: 'application/json, text/event-stream',
          'Content-Type': 'application/json',
          'MCP-Protocol-Version': '2025-06-18',
        },
        body: JSON.stringify({ jsonrpc: '2.0', id, method, ...(params ? { params } : {}) }),
      });
      const initialized = await rpc(1, 'initialize', {
        protocolVersion: '2025-06-18', capabilities: {}, clientInfo: { name: 'journey-e2e', version: '1' },
      });
      expect(initialized.status).toBe(200);
      const tools = await rpc(2, 'tools/list');
      const toolsBody = (await tools.json()) as { result?: { tools?: { name: string }[] } };
      expect(toolsBody.result?.tools?.map((tool) => tool.name)).toEqual(['validate_flow', 'get_ticket']);
      const ticket = await rpc(3, 'tools/call', { name: 'get_ticket', arguments: { ticket_number: 'DEMO-101' } });
      const ticketBody = (await ticket.json()) as { result?: { structuredContent?: { output_path?: string; content?: string } } };
      expect(ticketBody.result?.structuredContent).toMatchObject({
        output_path: 'docs/ticket-result.txt',
        content: 'Тикет DEMO-101 получен через MCP.\n',
      });
    });
  } finally {
    await stopService(mcp);
    await stopService(jenkins);
  }
});
