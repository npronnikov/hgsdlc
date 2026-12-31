import { createInterface } from 'node:readline';
import { setTimeout as delay } from 'node:timers/promises';
import { handle } from './server.js';

// Each instance exposes one distinct tool after a delayed MCP handshake.
const [name, delayMs] = process.argv.slice(2);
for await (const line of createInterface({ input: process.stdin })) {
  const request = JSON.parse(line);
  if (request.method === 'initialize') await delay(Number(delayMs));
  const response = await handle(request);
  if (!response) continue;
  if (request.method === 'tools/list') {
    response.result.tools = [{ name, description: name, inputSchema: { type: 'object', properties: {} } }];
  }
  console.log(JSON.stringify(response));
}
