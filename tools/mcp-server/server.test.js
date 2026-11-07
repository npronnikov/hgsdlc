import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { fileURLToPath } from 'node:url';
import test from 'node:test';

const serverPath = fileURLToPath(new URL('./server.js', import.meta.url));
const fetchMockPath = fileURLToPath(new URL('./fetch.fixture.js', import.meta.url));

async function callMcp(messages, environment) {
  const child = spawn(process.execPath, ['--import', fetchMockPath, serverPath], {
    env: { ...process.env, ...environment },
    stdio: ['pipe', 'pipe', 'pipe'],
  });
  let output = '';
  let errors = '';
  child.stdout.setEncoding('utf8').on('data', (chunk) => { output += chunk; });
  child.stderr.setEncoding('utf8').on('data', (chunk) => { errors += chunk; });
  child.stdin.end(`${messages.map((message) => JSON.stringify(message)).join('\n')}\n`);
  const [code] = await once(child, 'close');
  assert.equal(code, 0, errors);
  return output.trim().split('\n').map((line) => JSON.parse(line));
}

test('lists and calls the validator over stdio without changing validation results', async () => {
  const messages = [
    { jsonrpc: '2.0', id: 1, method: 'initialize', params: { protocolVersion: '2025-06-18' } },
    { jsonrpc: '2.0', method: 'notifications/initialized' },
    { jsonrpc: '2.0', id: 2, method: 'tools/list' },
    { jsonrpc: '2.0', id: 3, method: 'tools/call', params: { name: 'validate_flow', arguments: { flow_yaml: 'id: good\n' } } },
    { jsonrpc: '2.0', id: 4, method: 'tools/call', params: { name: 'validate_flow', arguments: { flow_yaml: 'id: bad\n' } } },
  ];
  const responses = await callMcp(messages, {
    HGSDLC_BASE_URL: 'http://127.0.0.1:8080',
    HGSDLC_TOKEN: 'test-token',
  });

  assert.deepEqual(responses.map((response) => response.id), [1, 2, 3, 4]);
  assert.equal(responses[0].result.protocolVersion, '2025-06-18');
  assert.equal(responses[1].result.tools[0].name, 'validate_flow');
  assert.equal(responses[2].result.structuredContent.valid, true);
  assert.deepEqual(responses[2].result.structuredContent.normalized_assignments, {
    review: { assignee: 'PRODUCT_OWNER' },
  });
  assert.equal(responses[3].result.structuredContent.valid, false);
  assert.deepEqual(responses[3].result.structuredContent.errors, ['Unreachable node: unused']);
  assert.equal(responses[3].result.isError, undefined);
});

test('reports missing configuration and bad arguments without a backend request', async () => {
  const responses = await callMcp([
    { jsonrpc: '2.0', id: 1, method: 'tools/call', params: { name: 'validate_flow', arguments: { flow_yaml: 'id: demo' } } },
    { jsonrpc: '2.0', id: 2, method: 'tools/call', params: { name: 'validate_flow', arguments: {} } },
  ], { HGSDLC_TOKEN: '' });

  assert.equal(responses[0].result.isError, true);
  assert.deepEqual(JSON.parse(responses[0].result.content[0].text), { error: 'HGSDLC_TOKEN is not set' });
  assert.equal(responses[1].error.code, -32602);
});

test('looks up demo tickets by number without backend credentials', async () => {
  const responses = await callMcp([
    { jsonrpc: '2.0', id: 1, method: 'tools/list' },
    { jsonrpc: '2.0', id: 2, method: 'tools/call', params: { name: 'get_ticket', arguments: { ticket_number: 'demo-101' } } },
    { jsonrpc: '2.0', id: 3, method: 'tools/call', params: { name: 'get_ticket', arguments: { ticket_number: 'DEMO-102' } } },
    { jsonrpc: '2.0', id: 4, method: 'tools/call', params: { name: 'get_ticket', arguments: { ticket_number: 'UNKNOWN-1' } } },
    { jsonrpc: '2.0', id: 5, method: 'tools/call', params: { name: 'get_ticket', arguments: { ticket_number: '../bad' } } },
    { jsonrpc: '2.0', id: 6, method: 'tools/call', params: { name: 'get_ticket', arguments: {} } },
  ], { HGSDLC_TOKEN: '' });

  assert.deepEqual(responses[0].result.tools.map((tool) => tool.name), ['validate_flow', 'get_ticket']);
  assert.deepEqual(responses[1].result.structuredContent, {
    ticket_number: 'DEMO-101',
    task: 'Напиши в файл docs/ticket-result.txt ровно следующий текст, включая завершающий перевод строки:\nТикет DEMO-101 получен через MCP.\n',
    output_path: 'docs/ticket-result.txt',
    content: 'Тикет DEMO-101 получен через MCP.\n',
  });
  assert.equal(responses[2].result.structuredContent.content, 'Тикет DEMO-102 получен через MCP.\n');
  assert.equal(responses[3].result.isError, true);
  assert.deepEqual(JSON.parse(responses[3].result.content[0].text), { error: 'Ticket not found: UNKNOWN-1' });
  assert.deepEqual(JSON.parse(responses[4].result.content[0].text), { error: 'Invalid ticket number' });
  assert.equal(responses[5].error.code, -32602);
});
