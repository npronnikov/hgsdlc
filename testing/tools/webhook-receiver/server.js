import http from 'node:http';
import { formatRequestParameters } from '../lib/request-parameters.mjs';

const host = process.env.HOST || '127.0.0.1';
const port = Number(process.env.PORT ?? 8091);

if (!Number.isSafeInteger(port) || port < 0 || port > 65535) {
  throw new Error('PORT must be an integer from 0 to 65535');
}

const server = http.createServer(async (request, response) => {
  const chunks = [];
  try {
    for await (const chunk of request) {
      chunks.push(chunk);
    }
  } catch (error) {
    console.error('Failed to read webhook request:', error);
    response.writeHead(400);
    response.end();
    return;
  }

  const body = Buffer.concat(chunks);
  const url = new URL(request.url, `http://${host}:${port}`);
  console.log(`\n[${new Date().toISOString()}] ${request.method} ${url.pathname}`);
  const text = body.toString('utf8');
  let fields = [['raw', text]];
  if ((request.headers['content-type'] ?? '').includes('application/x-www-form-urlencoded')) {
    fields = [...new URLSearchParams(text)];
  } else {
    try {
      const parsed = JSON.parse(text);
      fields = parsed && typeof parsed === 'object' && !Array.isArray(parsed)
        ? Object.entries(parsed) : [['json', parsed]];
    } catch { /* Keep arbitrary text bodies readable. */ }
  }
  const headers = [];
  for (let index = 0; index < request.rawHeaders.length; index += 2) {
    headers.push([request.rawHeaders[index], request.rawHeaders[index + 1]]);
  }
  console.log(formatRequestParameters(fields, headers, url.searchParams));

  response.writeHead(204);
  response.end();
});

server.listen(port, host, () => {
  const address = server.address();
  console.log(`Webhook receiver listening at http://${host}:${address.port}/hook`);
});
