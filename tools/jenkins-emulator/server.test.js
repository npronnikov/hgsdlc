import assert from 'node:assert/strict';
import http from 'node:http';
import { afterEach, test } from 'node:test';
import { createEmulator } from './server.js';

const running = [];

afterEach(async () => {
  await Promise.all(running.splice(0).map((server) => server.stop()));
});

async function start(options = {}) {
  const emulator = createEmulator({ host: '127.0.0.1', port: 0, autoCompleteMs: 5, ...options });
  running.push(emulator);
  return emulator.start();
}

async function trigger(baseUrl, params = {}) {
  const response = await fetch(`${baseUrl}/job/e2e/job/gate-job/buildWithParameters`, {
    method: 'POST',
    body: new URLSearchParams(params),
  });
  assert.equal(response.status, 201);
  return response.headers.get('location');
}

async function completedBuild(baseUrl, number) {
  const url = `${baseUrl}/job/e2e/job/gate-job/${number}/api/json`;
  for (let attempt = 0; attempt < 100; attempt++) {
    const build = await (await fetch(url)).json();
    if (!build.building) return build;
    await new Promise((resolve) => setTimeout(resolve, 10));
  }
  throw new Error(`build ${number} did not complete`);
}

test('default polling gives a failed Jenkins build and test report, then a successful build', async () => {
  const baseUrl = await start();
  const state = await (await fetch(`${baseUrl}/__admin/state`)).json();
  assert.equal(state.deliveryMode, 'polling');
  await trigger(baseUrl);
  const first = await completedBuild(baseUrl, 1);
  assert.equal(first.result, 'FAILURE');
  const report = await (await fetch(`${baseUrl}/job/e2e/job/gate-job/1/testReport/api/json`)).json();
  assert.equal(report.failCount, 1);
  assert.equal(report.suites[0].cases[0].status, 'FAILED');

  await trigger(baseUrl);
  const second = await completedBuild(baseUrl, 2);
  assert.equal(second.result, 'SUCCESS');
  const secondReport = await (await fetch(`${baseUrl}/job/e2e/job/gate-job/2/testReport/api/json`)).json();
  assert.equal(secondReport.failCount, 0);
  assert.equal(secondReport.passCount, 1);
  assert.equal(secondReport.suites[0].cases[0].status, 'PASSED');

  await trigger(baseUrl);
  assert.equal((await completedBuild(baseUrl, 3)).result, 'SUCCESS');
});

test('manual completion accepts a result but not the sequence policy as a result', async () => {
  const baseUrl = await start({ autoCompleteMs: 0 });
  await trigger(baseUrl);
  const response = await fetch(`${baseUrl}/__admin/builds/1/complete`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ mode: 'sequence' }),
  });
  assert.equal(response.status, 400);
  const build = await (await fetch(`${baseUrl}/job/e2e/job/gate-job/1/api/json`)).json();
  assert.equal(build.building, true);
});

test('callback mode posts success with its configured token', async () => {
  let received;
  const receiver = http.createServer(async (req, res) => {
    let body = '';
    for await (const chunk of req) body += chunk;
    received = { authorization: req.headers.authorization, body: JSON.parse(body) };
    res.writeHead(202);
    res.end();
  });
  await new Promise((resolve) => receiver.listen(0, '127.0.0.1', resolve));
  try {
    const baseUrl = await start({ emulatorMode: 'callback', callbackToken: 'test-token' });
    const state = await (await fetch(`${baseUrl}/__admin/state`)).json();
    assert.equal(state.deliveryMode, 'callback');
    const callbackUrl = `http://127.0.0.1:${receiver.address().port}/callback`;
    await trigger(baseUrl, { HGSDLC_GATE_ID: 'gate-1', HGSDLC_CALLBACK_URL: callbackUrl });
    const build = await completedBuild(baseUrl, 1);
    assert.equal(build.result, 'SUCCESS');
    for (let attempt = 0; attempt < 100 && !received; attempt++) {
      await new Promise((resolve) => setTimeout(resolve, 10));
    }
    assert.equal(received?.authorization, 'Bearer test-token');
    assert.equal(received?.body.status, 'success');
    assert.equal(received?.body.details.gate_id, 'gate-1');
  } finally {
    await new Promise((resolve) => receiver.close(resolve));
  }
});

test('prints body, headers, query and repository JSON in console and build log', async (t) => {
  const logged = [];
  t.mock.method(console, 'log', text => logged.push(text));
  const baseUrl = await start();
  const repositories = [{ repo_url: 'ssh://git.example/backend.git', work_branch: 'custom/backend' }];
  const response = await fetch(`${baseUrl}/job/e2e/job/gate-job/buildWithParameters?label=query-value`, {
    method: 'POST', headers: { 'X-Custom': 'header-value', Authorization: 'Bearer secret' },
    body: new URLSearchParams({ REPOSITORIES: JSON.stringify(repositories), CUSTOM: 'body-value', PASSWORD: 'hidden' }),
  });
  assert.equal(response.status, 201);
  const log = await (await fetch(`${baseUrl}/job/e2e/job/gate-job/1/logText/progressiveText`)).text();
  for (const output of [logged.join('\n'), log]) {
    assert.match(output, /"repo_url": "ssh:\/\/git.example\/backend.git"/);
    assert.match(output, /"work_branch": "custom\/backend"/);
    assert.match(output, /body-value/);
    assert.match(output, /header-value/);
    assert.match(output, /query-value/);
    assert.doesNotMatch(output, /Bearer secret|hidden/);
    assert.match(output, /REDACTED/);
  }
});

for (const location of ['body', 'header', 'query']) {
  test(`callback only needs its configured URL in ${location}, without a gate ID parameter`, async () => {
    let received = false;
    const receiver = http.createServer((req, res) => { received = true; res.writeHead(202); res.end(); });
    await new Promise(resolve => receiver.listen(0, '127.0.0.1', resolve));
    try {
      const baseUrl = await start({ emulatorMode: 'callback', callbackToken: 'test-token',
        callbackUrlIn: location, callbackUrlParameter: 'RETURN_URL' });
      const url = `http://127.0.0.1:${receiver.address().port}/callback`;
      const response = await fetch(`${baseUrl}/job/e2e/job/gate-job/buildWithParameters`
        + (location === 'query' ? `?RETURN_URL=${encodeURIComponent(url)}` : ''), {
        method: 'POST', headers: location === 'header' ? { RETURN_URL: url } : {},
        body: new URLSearchParams(location === 'body' ? { RETURN_URL: url } : {}),
      });
      assert.equal(response.status, 201);
      for (let attempt = 0; attempt < 100 && !received; attempt++) await new Promise(resolve => setTimeout(resolve, 10));
      assert.equal(received, true);
    } finally { await new Promise(resolve => receiver.close(resolve)); }
  });
}
