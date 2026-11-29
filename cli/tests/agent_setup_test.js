'use strict';

const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { spawnSync } = require('node:child_process');
const { test } = require('node:test');

const cli = path.resolve(__dirname, '../npm/hgsdlc-cli/bin/hgsdlc.js');
const gigaModule = path.resolve(__dirname, '../npm/hgsdlc-cli/lib/gigacode.js');
function fixture(t) {
  const home = fs.mkdtempSync(path.join(os.tmpdir(), 'hgsdlc agent test '));
  t.after(() => fs.rmSync(home, { recursive: true, force: true }));
  const bin = path.join(home, 'external');
  fs.mkdirSync(bin);
  fs.symlinkSync(process.execPath, path.join(bin, 'node'));
  const env = { ...process.env, HOME: home, PATH: bin, SHELL: '/bin/bash', NO_COLOR: '1' };
  function command(name, body, dir = bin) {
    fs.mkdirSync(dir, { recursive: true });
    fs.writeFileSync(path.join(dir, name), `#!${process.execPath}\n${body}\n`, { mode: 0o755 });
  }
  command('npm', `
const fs = require('fs'); const path = require('path');
const args = process.argv.slice(2);
if (args[0] === '--version') { console.log('11.0.0'); process.exit(0); }
fs.appendFileSync(path.join(process.env.HOME, 'installs.jsonl'), JSON.stringify(args) + '\\n');
if (process.env.FAIL_INSTALL) process.exit(17);
const prefix = args[args.indexOf('--prefix') + 1];
const bins = {
  '@qwen-code/qwen-code': 'qwen', '@anthropic-ai/claude-code': 'claude',
  '@openai/codex': 'codex', '@agentclientprotocol/codex-acp': 'codex-acp',
  '@agentclientprotocol/claude-agent-acp': 'claude-agent-acp', '@opencode/cli': 'opencode',
};
for (const pkg of args.filter(arg => arg.startsWith('@'))) {
  const name = bins[pkg.replace(/@latest$/, '')];
  if (!name || !args.includes('--global') || !args.includes('--engine-strict')) process.exit(18);
  const dir = path.join(prefix, 'bin'); fs.mkdirSync(dir, { recursive: true });
  fs.writeFileSync(path.join(dir, name), '#!' + process.execPath + '\\nconsole.log("' + name + ' 3.0.0"); process.exit(' + (process.env.BAD_BINARY ? '1' : '0') + ');\\n', { mode: 0o755 });
}
`);
  function run(args, extra = {}) {
    return spawnSync(process.execPath, [cli, ...args], { env: { ...env, ...extra }, encoding: 'utf8', timeout: 15000 });
  }
  function installs() {
    const file = path.join(home, 'installs.jsonl');
    return fs.existsSync(file) ? fs.readFileSync(file, 'utf8').trim().split('\n').map(JSON.parse) : [];
  }
  return { home, bin, env, command, run, installs };
}

test('setup help does not contact distribution or run installers', (t) => {
  const f = fixture(t);
  const r = f.run(['setup', '--help']);
  assert.equal(r.status, 0, r.stderr);
  assert.match(r.stdout, /--agent/);
  assert.match(r.stdout, /codex/);
  assert.deepEqual(f.installs(), []);
});

for (const args of [[], ['--agent'], ['--agent', 'unknown'], ['--wat'], ['--agent', 'codex', 'extra'], ['--agent', 'codex', '--agent', 'qwen']]) {
  test(`invalid/non-interactive setup ${JSON.stringify(args)} has no side effects`, (t) => {
    const f = fixture(t);
    const r = f.run(['setup', ...args]);
    assert.notEqual(r.status, 0);
    assert.match(r.stderr, /agent|option|terminal/i);
    assert.deepEqual(f.installs(), []);
    assert.ok(!fs.existsSync(path.join(f.home, '.hgsdlc')));
  });
}

for (const [agent, expected] of [
  ['qwen', ['@qwen-code/qwen-code@latest']],
  ['claude', ['@anthropic-ai/claude-code@latest', '@agentclientprotocol/claude-agent-acp@latest']],
  ['codex', ['@openai/codex@latest', '@agentclientprotocol/codex-acp@latest']],
  ['opencode', ['@opencode/cli@latest']],
]) {
  test(`${agent}: installs only its components in user prefix and repeats without npm`, (t) => {
    const f = fixture(t);
    const config = path.join(f.home, '.hgsdlc', 'config.env');
    fs.mkdirSync(path.dirname(config));
    fs.writeFileSync(config, 'KEEP=unchanged\n');
    const r = f.run(['setup', '--agent', agent]);
    assert.equal(r.status, 0, r.stdout + r.stderr);
    const calls = f.installs();
    assert.deepEqual(calls.flatMap(args => args.filter(a => a.startsWith('@'))), expected);
    assert.ok(calls.every(args => args[args.indexOf('--prefix') + 1] === path.join(f.home, '.hgsdlc', 'agents')));
    assert.equal(fs.readFileSync(config, 'utf8'), 'KEEP=unchanged\n');
    fs.unlinkSync(path.join(f.bin, 'npm'));
    const second = f.run(['setup', '--agent', agent]);
    assert.equal(second.status, 0, second.stderr);
    assert.deepEqual(f.installs(), calls);
    const profile = fs.readFileSync(path.join(f.home, '.bashrc'), 'utf8');
    assert.equal(profile.split('export PATH=').length - 1, 1);
    assert.match(r.stdout, /authoriz|authenticat|login/i);
    if (['codex', 'claude'].includes(agent)) {
      const adapter = agent === 'codex' ? 'codex-acp' : 'claude-agent-acp';
      assert.match(r.stdout, new RegExp(`launch command: ${adapter}`));
      const check = spawnSync(path.join(f.home, '.hgsdlc/agents/bin', adapter), ['--version'], {
        env: { ...f.env, npm_config_offline: 'true', npm_config_cache: path.join(f.home, 'empty-cache') }, encoding: 'utf8',
      });
      assert.equal(check.status, 0, check.stderr);
    }
  });
}

test('existing Codex is preserved while installing its missing ACP adapter', (t) => {
  const f = fixture(t);
  f.command('codex', 'console.log("codex-cli 0.146.0")');
  const before = fs.readFileSync(path.join(f.bin, 'codex'));
  const r = f.run(['setup', '--agent', 'codex']);
  assert.equal(r.status, 0, r.stderr);
  assert.deepEqual(f.installs().flatMap(args => args.filter(a => a.startsWith('@'))), ['@agentclientprotocol/codex-acp@latest']);
  assert.deepEqual(fs.readFileSync(path.join(f.bin, 'codex')), before);
  assert.ok(!fs.existsSync(path.join(f.home, '.hgsdlc/agents/bin/codex')));
});

test('installing a second agent preserves the first and its profile entry', (t) => {
  const f = fixture(t);
  assert.equal(f.run(['setup', '--agent', 'qwen']).status, 0);
  const first = path.join(f.home, '.hgsdlc/agents/bin/qwen');
  const before = fs.readFileSync(first);
  assert.equal(f.run(['setup', '--agent', 'codex']).status, 0);
  assert.deepEqual(fs.readFileSync(first), before);
  assert.equal(fs.readFileSync(path.join(f.home, '.bashrc'), 'utf8').split('export PATH=').length - 1, 1);
});

test('broken external command is reported instead of shadowed or overwritten', (t) => {
  const f = fixture(t);
  f.command('qwen', 'process.exit(2)');
  const r = f.run(['setup', '--agent', 'qwen']);
  assert.notEqual(r.status, 0);
  assert.match(r.stderr, /qwen.*(--version|working|failed)/i);
  assert.deepEqual(f.installs(), []);
});

for (const extra of [{ FAIL_INSTALL: '1' }, { BAD_BINARY: '1' }]) {
  test(`installation/check failure ${JSON.stringify(extra)} is not success`, (t) => {
    const f = fixture(t);
    const r = f.run(['setup', '--agent', 'qwen'], extra);
    assert.notEqual(r.status, 0);
    assert.match(r.stderr, /install|version/i);
    assert.doesNotMatch(r.stdout, /Setup complete/);
  });
}

test('managed GigaCode repeats offline without replacing its installation', (t) => {
  const f = fixture(t);
  const dir = path.join(f.home, '.gigacode/bin');
  f.command('cli.js', 'console.log("gigacode 0.0.1")', dir);
  const r = spawnSync(process.execPath, ['-e', `require(${JSON.stringify(gigaModule)}).setupGigacode('http://127.0.0.1:1').catch(e => { console.error(e.message); process.exitCode = 1; })`], {
    env: f.env, encoding: 'utf8', timeout: 5000,
  });
  assert.equal(r.status, 0, r.stderr);
  assert.match(r.stdout, /already installed/);
  assert.match(fs.readFileSync(path.join(dir, 'cli.js'), 'utf8'), /0\.0\.1/);
  assert.ok(fs.existsSync(path.join(dir, 'gigacode')), 'must create missing launcher');
});

test('nonempty GigaCode directory is preserved when its CLI is broken or absent', (t) => {
  const f = fixture(t);
  const dir = path.join(f.home, '.gigacode/bin');
  fs.mkdirSync(dir, { recursive: true });
  fs.writeFileSync(path.join(dir, 'keep'), 'existing user tool');
  const r = spawnSync(process.execPath, ['-e', `require(${JSON.stringify(gigaModule)}).setupGigacode('http://127.0.0.1:1').catch(e => { console.error(e.message); process.exitCode = 1; })`], {
    env: f.env, encoding: 'utf8', timeout: 5000,
  });
  assert.notEqual(r.status, 0);
  assert.match(r.stderr, /existing|nonempty/i);
  assert.equal(fs.readFileSync(path.join(dir, 'keep'), 'utf8'), 'existing user tool');
});

test('GigaCode rejects a broken existing launcher without replacing it', (t) => {
  const f = fixture(t);
  const dir = path.join(f.home, '.gigacode/bin');
  f.command('cli.js', 'console.log("gigacode 0.0.1")', dir);
  f.command('gigacode', 'process.exit(9)', dir);
  const launcher = fs.readFileSync(path.join(dir, 'gigacode'));
  const r = spawnSync(process.execPath, ['-e', `require(${JSON.stringify(gigaModule)}).setupGigacode('http://127.0.0.1:1').catch(e => { console.error(e.message); process.exitCode = 1; })`], {
    env: f.env, encoding: 'utf8', timeout: 5000,
  });
  assert.notEqual(r.status, 0);
  assert.match(r.stderr, /launcher|version/i);
  assert.deepEqual(fs.readFileSync(path.join(dir, 'gigacode')), launcher);
});

test('GigaCode does not write through a dangling launcher symlink', (t) => {
  const f = fixture(t);
  const dir = path.join(f.home, '.gigacode/bin');
  f.command('cli.js', 'console.log("gigacode 0.0.1")', dir);
  const target = path.join(f.home, 'unrelated-file');
  fs.symlinkSync(target, path.join(dir, 'gigacode'));
  const r = spawnSync(process.execPath, ['-e', `require(${JSON.stringify(gigaModule)}).setupGigacode('http://127.0.0.1:1').catch(e => { console.error(e.message); process.exitCode = 1; })`], {
    env: f.env, encoding: 'utf8', timeout: 5000,
  });
  assert.equal(r.status, 1);
  assert.ok(!fs.existsSync(target));
  assert.equal(fs.readlinkSync(path.join(dir, 'gigacode')), target);
});

test('nonexecutable managed component is preserved instead of reinstalled', (t) => {
  const f = fixture(t);
  const dir = path.join(f.home, '.hgsdlc/agents/bin');
  f.command('qwen', 'console.log("0.29.0")', dir);
  fs.chmodSync(path.join(dir, 'qwen'), 0o644);
  const r = f.run(['setup', '--agent', 'qwen']);
  assert.notEqual(r.status, 0);
  assert.deepEqual(f.installs(), []);
  assert.equal(fs.statSync(path.join(dir, 'qwen')).mode & 0o777, 0o644);
});

test('Node 18 reports the agent installation requirement without installing', (t) => {
  const f = fixture(t);
  const main = path.resolve(__dirname, '../npm/hgsdlc-cli/lib/main.js');
  const r = spawnSync(process.execPath, ['-e', `Object.defineProperty(process.versions, 'node', { value: '18.20.0' }); require(${JSON.stringify(main)}).main(['node','hgsdlc','setup','--agent','qwen']).catch(e => { console.error(e.message); process.exitCode = 1; })`], {
    env: f.env, encoding: 'utf8', timeout: 5000,
  });
  assert.equal(r.status, 1);
  assert.match(r.stderr, /Node.js 22/);
  assert.deepEqual(f.installs(), []);
});

test('missing npm fails without creating an agent installation', (t) => {
  const f = fixture(t);
  fs.unlinkSync(path.join(f.bin, 'npm'));
  const r = f.run(['setup', '--agent', 'codex']);
  assert.equal(r.status, 1);
  assert.match(r.stderr, /npm is required/);
  assert.ok(!fs.existsSync(path.join(f.home, '.hgsdlc/agents')));
});

test('fresh CLI environment includes managed commands without changing existing PATH priority', (t) => {
  const f = fixture(t);
  assert.equal(f.run(['setup', '--agent', 'qwen']).status, 0);
  const module = path.resolve(__dirname, '../npm/hgsdlc-cli/lib/agent-tools.js');
  const r = spawnSync(process.execPath, ['-e', `
const { withAgentPath } = require(${JSON.stringify(module)});
const env = withAgentPath();
const { spawnSync } = require('child_process');
const r = spawnSync('qwen', ['--version'], { env, encoding: 'utf8' });
console.log(JSON.stringify({ original: process.env.PATH, next: env.PATH, status: r.status, stdout: r.stdout }));
`], { env: f.env, encoding: 'utf8', timeout: 5000 });
  assert.equal(r.status, 0, r.stderr);
  const result = JSON.parse(r.stdout);
  assert.equal(result.original, f.bin);
  assert.equal(result.next, f.bin + path.delimiter + path.join(f.home, '.hgsdlc/agents/bin'));
  assert.equal(result.status, 0);
  assert.match(result.stdout, /qwen 3\.0\.0/);
});

test('Windows cmd launch passes paths and arguments as data to PowerShell', () => {
  const module = path.resolve(__dirname, '../npm/hgsdlc-cli/lib/agent-tools.js');
  const r = spawnSync(process.execPath, ['-e', `
Object.defineProperty(process, 'platform', { value: 'win32' });
require('child_process').spawnSync = (command, args, options) => {
  console.log(JSON.stringify({ command, args, tool: options.env.HGSDLC_TOOL_COMMAND, argv: JSON.parse(options.env.HGSDLC_TOOL_ARGS), timeout: options.timeout }));
  return { status: 0 };
};
require(${JSON.stringify(module)}).runCommand('C:/Users/A & B/npm.cmd', ['install', '--prefix', 'C:/Users/A & B/agents'], { env: { Path: 'C:/Windows' } });
`], { encoding: 'utf8' });
  assert.equal(r.status, 0, r.stderr);
  const result = JSON.parse(r.stdout);
  assert.equal(result.command, 'powershell.exe');
  assert.equal(result.tool, 'C:/Users/A & B/npm.cmd');
  assert.deepEqual(result.argv, ['install', '--prefix', 'C:/Users/A & B/agents']);
  assert.ok(!result.args.join(' ').includes('A & B'));
  assert.equal(result.timeout, 15000);
});
