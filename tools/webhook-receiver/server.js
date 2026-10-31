import http from 'node:http';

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
  console.log(`\n[${new Date().toISOString()}] ${request.method} ${request.url}`);
  console.log('Headers:');
  for (let index = 0; index < request.rawHeaders.length; index += 2) {
    console.log(`${request.rawHeaders[index]}: ${request.rawHeaders[index + 1]}`);
  }
  console.log(`Body (${body.length} bytes):`);
  console.log(body.length ? body.toString('utf8') : '(empty)');

  response.writeHead(204);
  response.end();
});

server.listen(port, host, () => {
  const address = server.address();
  console.log(`Webhook receiver listening at http://${host}:${address.port}/hook`);
});
