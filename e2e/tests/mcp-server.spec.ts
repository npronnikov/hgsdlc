import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { expect, test } from '@playwright/test';
import { World } from '../fixtures/api-world';

const serverPath = fileURLToPath(new URL('../../tools/mcp-server/mcp-server.sh', import.meta.url));
const flowPath = fileURLToPath(new URL('../fixtures/flows/smoke.yaml', import.meta.url));
const ticketFlowPath = fileURLToPath(new URL('../../docs/aidlc/flows/ticket-over-mcp/1.0/FLOW.yaml', import.meta.url));

test('mcp-server: проверяет Flow и выдаёт задачу по номеру тикета', async ({ request }) => {
  const world = new World(request);
  const validYaml = readFileSync(flowPath, 'utf8');
  const invalidYaml = validYaml.replace(/^start_node_id: .*$/m, 'start_node_id: missing-node');
  const ticketFlowYaml = readFileSync(ticketFlowPath, 'utf8');
  const child = spawn(serverPath, [], {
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
    { jsonrpc: '2.0', id: 5, method: 'tools/call', params: { name: 'validate_flow', arguments: { flow_yaml: ticketFlowYaml } } },
    { jsonrpc: '2.0', id: 6, method: 'tools/call', params: { name: 'get_ticket', arguments: { ticket_number: 'DEMO-101' } } },
    { jsonrpc: '2.0', id: 7, method: 'tools/call', params: { name: 'get_ticket', arguments: { ticket_number: 'MISSING-1' } } },
  ].map((message) => JSON.stringify(message)).join('\n') + '\n');

  const [code] = await once(child, 'close');
  expect(code, errors).toBe(0);
  const responses = output.trim().split('\n').map((line) => JSON.parse(line));
  expect(responses.map((response) => response.id)).toEqual([1, 2, 3, 4, 5, 6, 7]);
  expect(responses[1].result.tools.map((tool: { name: string }) => tool.name)).toEqual(['validate_flow', 'get_ticket']);
  expect(responses[2].result.structuredContent).toMatchObject({ valid: true, errors: [] });
  expect(responses[3].result.structuredContent.valid).toBe(false);
  expect(responses[3].result.structuredContent.errors).toContain('start_node_id does not exist: missing-node');
  expect(responses[4].result.structuredContent).toMatchObject({ valid: true, errors: [] });
  expect(responses[5].result.structuredContent).toMatchObject({
    ticket_number: 'DEMO-101',
    output_path: 'docs/ticket-result.txt',
    content: 'Тикет DEMO-101 получен через MCP.\n',
  });
  expect(responses[6].result.isError).toBe(true);
});
