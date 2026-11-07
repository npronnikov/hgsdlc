import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { expect, test } from '@playwright/test';
import { World } from '../fixtures/api-world';

const serverPath = fileURLToPath(new URL('../../tools/flow-validator-mcp/server.js', import.meta.url));
const flowPath = fileURLToPath(new URL('../fixtures/flows/smoke.yaml', import.meta.url));

test('flow-validator-mcp: проверяет валидный и ошибочный Flow через backend', async ({ request }) => {
  const world = new World(request);
  const validYaml = readFileSync(flowPath, 'utf8');
  const invalidYaml = validYaml.replace(/^start_node_id: .*$/m, 'start_node_id: missing-node');
  const child = spawn(process.execPath, [serverPath], {
    env: {
      ...process.env,
      HGSDLC_BASE_URL: process.env.E2E_BASE_URL || 'http://127.0.0.1:4173',
      HGSDLC_TOKEN: world.adminToken,
    },
    stdio: ['pipe', 'pipe', 'pipe'],
  });
  let output = '';
  let errors = '';
  child.stdout.setEncoding('utf8').on('data', (chunk) => { output += chunk; });
  child.stderr.setEncoding('utf8').on('data', (chunk) => { errors += chunk; });
  child.stdin.end([
    { jsonrpc: '2.0', id: 1, method: 'initialize', params: { protocolVersion: '2025-06-18' } },
    { jsonrpc: '2.0', method: 'notifications/initialized' },
    { jsonrpc: '2.0', id: 2, method: 'tools/list' },
    { jsonrpc: '2.0', id: 3, method: 'tools/call', params: { name: 'validate_flow', arguments: { flow_yaml: validYaml } } },
    { jsonrpc: '2.0', id: 4, method: 'tools/call', params: { name: 'validate_flow', arguments: { flow_yaml: invalidYaml } } },
  ].map((message) => JSON.stringify(message)).join('\n') + '\n');

  const [code] = await once(child, 'close');
  expect(code, errors).toBe(0);
  const responses = output.trim().split('\n').map((line) => JSON.parse(line));
  expect(responses.map((response) => response.id)).toEqual([1, 2, 3, 4]);
  expect(responses[1].result.tools[0].name).toBe('validate_flow');
  expect(responses[2].result.structuredContent).toMatchObject({ valid: true, errors: [] });
  expect(responses[3].result.structuredContent.valid).toBe(false);
  expect(responses[3].result.structuredContent.errors).toContain('start_node_id does not exist: missing-node');
});
