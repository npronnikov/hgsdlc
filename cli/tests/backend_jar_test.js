'use strict';

const assert = require('node:assert/strict');
const fs = require('node:fs');
const http = require('node:http');
const os = require('node:os');
const path = require('node:path');
const { spawnSync } = require('node:child_process');
const { test, beforeEach, afterEach } = require('node:test');
const { resolveBackendJar, sha256, isValidJar } = require('../npm/hgsdlc-cli/lib/backend-jar');

function fixture(version) {
  const result = spawnSync('python3', ['-c', `
import io, sys, zipfile
archive = io.BytesIO()
with zipfile.ZipFile(archive, 'w') as jar:
    jar.writestr('META-INF/MANIFEST.MF', '\\r\\n'.join([
        'Implementation-Title: human-guided-sdlc',
        'Implementation-Version: ' + sys.argv[1],
        'Main-Class: org.springframework.boot.loader.launch.JarLauncher',
        'Spring-Boot-Classes: BOOT-INF/classes/', '', '']))
    jar.writestr('org/springframework/boot/loader/launch/JarLauncher.class', b'fixture')
sys.stdout.buffer.write(archive.getvalue())
`, version]);
  assert.equal(result.status, 0, result.stderr.toString());
  return result.stdout;
}

const jars = { '1.0.0': fixture('1.0.0'), '2.0.0': fixture('2.0.0'), '10.0.0': fixture('10.0.0') };
let home;
let previousHome;
let messages;

beforeEach((t) => {
  previousHome = process.env.HOME;
  home = fs.mkdtempSync(path.join(os.tmpdir(), 'hgsdlc-jar-test-'));
  process.env.HOME = home;
  messages = [];
  t.mock.method(console, 'log', (...args) => messages.push(args.join(' ')));
  t.mock.method(console, 'error', (...args) => messages.push(args.join(' ')));
});

afterEach(() => {
  if (previousHome === undefined) delete process.env.HOME;
  else process.env.HOME = previousHome;
  fs.rmSync(home, { recursive: true, force: true });
});

function cache(version, data = jars[version], checksum = sha256(data)) {
  const target = path.join(home, '.hgsdlc', 'jars', `human-guided-sdlc-${version}.jar`);
  fs.mkdirSync(path.dirname(target), { recursive: true });
  fs.writeFileSync(target, data);
  if (checksum !== null) fs.writeFileSync(`${target}.sha256`, checksum);
  return target;
}

async function server(t, options = {}) {
  const requests = [];
  const instance = http.createServer((req, res) => {
    requests.push(req.url);
    if (req.url.endsWith('/maven-metadata.xml')) {
      if (options.hang) return;
      res.statusCode = options.metadataStatus || 200;
      res.end(options.metadata ?? '<metadata><release>2.0.0</release></metadata>');
    } else if (req.url.endsWith('.sha256')) {
      res.end(options.checksum ?? sha256(options.payload || jars['2.0.0']));
    } else {
      res.statusCode = options.jarStatus || 200;
      res.end(options.payload || jars['2.0.0']);
    }
  });
  await new Promise((resolve) => instance.listen(0, '127.0.0.1', resolve));
  t.after(() => new Promise((resolve) => {
    instance.closeAllConnections();
    instance.close(resolve);
  }));
  return { url: `http://127.0.0.1:${instance.address().port}`, requests, instance };
}

const noPrompt = () => assert.fail('must not request update consent');

for (const [name, options, reason] of [
  ['404', { metadataStatus: 404 }, /HTTP 404/],
  ['500', { metadataStatus: 500 }, /HTTP 500/],
  ['missing version', { metadata: '<metadata/>' }, /valid release\/latest/],
  ['invalid version', { metadata: '<release>../../wrong</release>' }, /valid release\/latest/],
  ['timeout', { hang: true }, /timed out/],
]) {
  for (const local of [true, false]) {
    test(`${name}: ${local ? 'uses local cache' : 'reports missing local version'}`, async (t) => {
      const target = local ? cache('1.0.0') : null;
      const remote = await server(t, options);
      const run = resolveBackendJar(remote.url, 'latest', { confirmUpdate: noPrompt, metadataTimeoutMs: 50 });
      if (local) {
        assert.equal((await run).jar, target);
        assert.match(messages.join('\n'), /локальная версия 1\.0\.0/);
        assert.match(messages.join('\n'), reason);
      } else {
        await assert.rejects(run, (error) => {
          assert.match(error.message, reason);
          assert.match(error.message, /локальная версия отсутствует/);
          assert.match(error.message, /повторите hgsdlc run/);
          return true;
        });
      }
      assert.equal(remote.requests.length, 1);
    });
  }
}

test('connection refused uses verified cache', async (t) => {
  const remote = await server(t);
  await new Promise((resolve) => remote.instance.close(resolve));
  const local = cache('1.0.0');
  assert.equal((await resolveBackendJar(remote.url, 'latest', { confirmUpdate: noPrompt })).jar, local);
  assert.match(messages.join('\n'), /ECONNREFUSED/);
});

for (const answer of [true, false, undefined]) {
  test(`newer version downloads only for explicit true: ${answer}`, async (t) => {
    const local = cache('1.0.0');
    const remote = await server(t);
    let calls = 0;
    const result = await resolveBackendJar(remote.url, 'latest', {
      confirmUpdate: answer === undefined ? undefined : async (versions) => {
        calls += 1;
        assert.deepEqual(versions, { localVersion: '1.0.0', remoteVersion: '2.0.0' });
        return answer;
      },
    });
    assert.equal(calls, answer === undefined ? 0 : 1);
    assert.equal(remote.requests.length, answer ? 3 : 1);
    if (answer) assert.ok(isValidJar(result.jar, '2.0.0'));
    else assert.equal(result.jar, local);
    assert.deepEqual(fs.readFileSync(local), jars['1.0.0']);
  });
}

test('cancelled consent is not caught as a network failure', async (t) => {
  cache('1.0.0');
  const remote = await server(t);
  await assert.rejects(resolveBackendJar(remote.url, 'latest', {
    confirmUpdate: async () => { throw new Error('cancelled'); },
  }), /cancelled/);
  assert.equal(remote.requests.length, 1);
});

for (const version of ['1.0.0', '0.9.0']) {
  test(`remote ${version} is not newer`, async (t) => {
    const local = cache('1.0.0');
    const remote = await server(t, { metadata: `<release>${version}</release>` });
    assert.equal((await resolveBackendJar(remote.url, 'latest', { confirmUpdate: noPrompt })).jar, local);
    assert.equal(remote.requests.length, 1);
  });
}

test('selects numerically latest valid cached version without calling other valid files corrupt', async (t) => {
  cache('2.0.0');
  const local = cache('10.0.0');
  const remote = await server(t);
  assert.equal((await resolveBackendJar(remote.url, 'latest', { confirmUpdate: noPrompt })).jar, local);
  assert.doesNotMatch(messages.join('\n'), /corrupt/);
});

test('initial download is automatic and supports latest metadata', async (t) => {
  const remote = await server(t, { metadata: '<metadata><latest>2.0.0</latest></metadata>' });
  const result = await resolveBackendJar(remote.url, 'latest', { confirmUpdate: noPrompt });
  assert.ok(isValidJar(result.jar, '2.0.0'));
  assert.equal(remote.requests.length, 3);
});

for (const mode of ['bad checksum', 'missing checksum', 'bad structure']) {
  test(`ignores ${mode} in cached artifacts`, async (t) => {
    if (mode === 'bad checksum') cache('1.0.0', jars['1.0.0'], '0'.repeat(64));
    if (mode === 'missing checksum') cache('1.0.0', jars['1.0.0'], null);
    if (mode === 'bad structure') cache('1.0.0', Buffer.from('invalid jar'));
    const offline = await server(t, { metadataStatus: 500 });
    await assert.rejects(resolveBackendJar(offline.url, 'latest'), /локальная версия отсутствует/);
    const online = await server(t);
    assert.ok(isValidJar((await resolveBackendJar(online.url, 'latest', { confirmUpdate: noPrompt })).jar, '2.0.0'));
  });
}

for (const options of [
  { checksum: '0'.repeat(64) }, { checksum: 'missing' },
  { payload: Buffer.from('invalid jar') }, { payload: jars['1.0.0'] }, { jarStatus: 503 },
]) {
  for (const local of [true, false]) {
    test(`download failure preserves cache (${JSON.stringify(options).slice(0, 55)}, local=${local})`, async (t) => {
      const target = local ? cache('1.0.0') : null;
      const remote = await server(t, options);
      await assert.rejects(resolveBackendJar(remote.url, 'latest', { confirmUpdate: async () => true }), (error) => {
        assert.match(error.message, /Не удалось скачать или проверить версию 2\.0\.0/);
        assert.match(error.message, local ? /1\.0\.0 сохранена/ : /2\.0\.0 отсутствует/);
        return true;
      });
      if (target) assert.deepEqual(fs.readFileSync(target), jars['1.0.0']);
      assert.ok(!fs.existsSync(path.join(home, '.hgsdlc/jars/human-guided-sdlc-2.0.0.jar')));
    });
  }
}

test('explicit cached version never queries server', async (t) => {
  const local = cache('1.0.0');
  const remote = await server(t, { metadataStatus: 500 });
  assert.equal((await resolveBackendJar(remote.url, '1.0.0', { confirmUpdate: noPrompt })).jar, local);
  assert.equal(remote.requests.length, 0);
});

test('explicit missing version downloads exactly that version without metadata or prompt', async (t) => {
  cache('1.0.0');
  const remote = await server(t);
  assert.ok(isValidJar((await resolveBackendJar(remote.url, '2.0.0', { confirmUpdate: noPrompt })).jar, '2.0.0'));
  assert.equal(remote.requests.length, 2);
  assert.ok(remote.requests.every((url) => url.includes('/2.0.0/')));
});

test('explicit unavailable version does not substitute another cached version', async (t) => {
  cache('1.0.0');
  const remote = await server(t, { jarStatus: 404 });
  await assert.rejects(resolveBackendJar(remote.url, '2.0.0', { confirmUpdate: noPrompt }), /2\.0\.0.*HTTP 404/);
});
