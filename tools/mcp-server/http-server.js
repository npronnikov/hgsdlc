import { timingSafeEqual } from 'node:crypto';
import { createServer } from 'node:http';
import { pathToFileURL } from 'node:url';
import { handle, SUPPORTED_PROTOCOL_VERSIONS } from './server.js';

const MAX_BODY_BYTES = 2 * 1024 * 1024;

function sendJson(response, status, body) {
  response.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8' });
  response.end(JSON.stringify(body));
}

function authorized(header, token) {
  if (!token) return true;
  const expected = Buffer.from(`Bearer ${token}`);
  const actual = Buffer.from(header || '');
  return actual.length === expected.length && timingSafeEqual(actual, expected);
}

export function createMcpHttpServer({ bearerToken = process.env.MCP_HTTP_TOKEN } = {}) {
  return createServer(async (request, response) => {
    if (request.url !== '/mcp') {
      response.writeHead(404).end();
      return;
    }
    // This endpoint is for server-side MCP clients; browser origins are not allowed.
    if (request.headers.origin) {
      response.writeHead(403).end();
      return;
    }
    if (!authorized(request.headers.authorization, bearerToken)) {
      response.writeHead(401, { 'WWW-Authenticate': 'Bearer' }).end();
      return;
    }
    if (request.method !== 'POST') {
      response.writeHead(405, { Allow: 'POST' }).end();
      return;
    }
    const accept = request.headers.accept || '';
    if (!accept.includes('application/json') || !accept.includes('text/event-stream') ||
        !request.headers['content-type']?.startsWith('application/json')) {
      response.writeHead(406).end();
      return;
    }
    const version = request.headers['mcp-protocol-version'];
    if (version && !SUPPORTED_PROTOCOL_VERSIONS.has(version)) {
      response.writeHead(400).end();
      return;
    }

    try {
      const chunks = [];
      let size = 0;
      for await (const chunk of request) {
        size += chunk.length;
        if (size > MAX_BODY_BYTES) {
          response.writeHead(413).end();
          return;
        }
        chunks.push(chunk);
      }
      let message;
      try {
        message = JSON.parse(Buffer.concat(chunks).toString('utf8'));
      } catch {
        sendJson(response, 400, { jsonrpc: '2.0', id: null, error: { code: -32700, message: 'Parse error' } });
        return;
      }
      const result = await handle(message);
      if (result === null) {
        response.writeHead(202).end();
      } else {
        sendJson(response, 200, result);
      }
    } catch (error) {
      console.error(error);
      if (!response.headersSent) response.writeHead(500).end();
    }
  });
}

if (process.argv[1] && pathToFileURL(process.argv[1]).href === import.meta.url) {
  const host = process.env.MCP_HTTP_HOST || '127.0.0.1';
  const port = Number(process.env.MCP_HTTP_PORT || 3333);
  if (!Number.isInteger(port) || port < 0 || port > 65535) {
    throw new Error('MCP_HTTP_PORT must be an integer from 0 to 65535');
  }
  if (!['127.0.0.1', '::1', 'localhost'].includes(host) && !process.env.MCP_HTTP_TOKEN) {
    throw new Error('MCP_HTTP_TOKEN is required when binding to a non-loopback address');
  }
  const server = createMcpHttpServer();
  server.listen(port, host, () => {
    const address = server.address();
    console.error(`MCP_HTTP_PORT=${address.port}`);
  });
}
