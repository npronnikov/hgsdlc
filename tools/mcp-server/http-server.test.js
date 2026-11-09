import assert from 'node:assert/strict';
import { once } from 'node:events';
import test from 'node:test';
import { createMcpHttpServer } from './http-server.js';

const headers = {
  Accept: 'application/json, text/event-stream',
  'Content-Type': 'application/json',
  Authorization: 'Bearer test-token',
};

test('serves MCP requests over Streamable HTTP and enforces bearer access', async () => {
  const server = createMcpHttpServer({ bearerToken: 'test-token' });
  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  const url = `http://127.0.0.1:${server.address().port}/mcp`;
  const post = (message, extraHeaders = {}) => fetch(url, {
    method: 'POST',
    headers: { ...headers, ...extraHeaders },
    body: JSON.stringify(message),
  });

  try {
    const initialize = await post({
      jsonrpc: '2.0', id: 1, method: 'initialize',
      params: { protocolVersion: '2025-06-18', capabilities: {}, clientInfo: { name: 'test', version: '1' } },
    });
    assert.equal(initialize.status, 200);
    assert.equal(initialize.headers.get('content-type'), 'application/json; charset=utf-8');
    assert.equal((await initialize.json()).result.protocolVersion, '2025-06-18');

    const initialized = await post({ jsonrpc: '2.0', method: 'notifications/initialized' });
    assert.equal(initialized.status, 202);
    assert.equal(await initialized.text(), '');

    const list = await post({ jsonrpc: '2.0', id: 2, method: 'tools/list' }, { 'MCP-Protocol-Version': '2025-06-18' });
    assert.deepEqual((await list.json()).result.tools.map((tool) => tool.name), ['validate_flow', 'get_ticket']);

    const ticket = await post({
      jsonrpc: '2.0', id: 3, method: 'tools/call',
      params: { name: 'get_ticket', arguments: { ticket_number: 'DEMO-101' } },
    });
    assert.equal((await ticket.json()).result.structuredContent.content, 'Тикет DEMO-101 получен через MCP.\n');

    assert.equal((await fetch(url, { headers })).status, 405);
    assert.equal((await post({ jsonrpc: '2.0', id: 4, method: 'ping' }, { Authorization: 'Bearer wrong' })).status, 401);
    assert.equal((await post({ jsonrpc: '2.0', id: 5, method: 'ping' }, { Origin: 'https://example.com' })).status, 403);
    assert.equal((await post({ jsonrpc: '2.0', id: 6, method: 'ping' }, { 'MCP-Protocol-Version': 'unsupported' })).status, 400);
  } finally {
    server.close();
    await once(server, 'close');
  }
});
