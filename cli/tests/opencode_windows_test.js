'use strict';

const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { spawnSync } = require('node:child_process');
const { test } = require('node:test');

for (const failure of ['', 'download', 'extract', 'version', 'existing']) {
  test(`Windows native OpenCode install: ${failure || 'success'}`, t => {
    const home = fs.mkdtempSync(path.join(os.tmpdir(), 'hgsdlc opencode '));
    t.after(() => fs.rmSync(home, { recursive: true, force: true }));
    const lib = path.resolve(__dirname, '../npm/hgsdlc-cli/lib');
    const script = `
const fs = require('fs'); const path = require('path');
Object.defineProperty(process, 'platform', { value: 'win32' });
const failure = ${JSON.stringify(failure)};
const net = require(${JSON.stringify(path.join(lib, 'net.js'))});
net.requestBuffer = async url => {
  if (!/^https:\\/\\/opencode.ai\\/update\\/api\\/latest\\/cli\\/opencode\\/opencode-windows-(x64|arm64)\\.zip$/.test(url)) throw new Error('bad source');
  if (failure === 'download') throw new Error('download failed');
  return Buffer.from('zip fixture');
};
const calls = [];
const tools = require(${JSON.stringify(path.join(lib, 'agent-tools.js'))});
tools.runCommand = (command, args, options = {}) => {
  calls.push(command);
  if (command === 'powershell.exe') {
    if (failure === 'extract') return { status: 1 };
    fs.writeFileSync(options.env.HGSDLC_OPENCODE_EXE, 'verified executable fixture');
    return { status: 0 };
  }
  return { status: failure === 'version' ? 1 : 0, stdout: '2.4.2' };
};
const target = path.join(process.env.HOME, '.hgsdlc/agents/opencode.exe');
fs.mkdirSync(path.dirname(target), { recursive: true });
fs.writeFileSync(path.join(path.dirname(target), 'keep'), 'other agent');
if (failure === 'existing') fs.writeFileSync(target, 'preserve me');
require(${JSON.stringify(path.join(lib, 'opencode-windows.js'))}).installOpenCodeWindows().then(() => {
  console.log('installed');
}).catch(e => { console.error(e.message); process.exitCode = 1; });
`;
    const r = spawnSync(process.execPath, ['-e', script], { env: { ...process.env, HOME: home, TEMP: home }, encoding: 'utf8', timeout: 5000 });
    const target = path.join(home, '.hgsdlc/agents/opencode.exe');
    if (!failure) {
      assert.equal(r.status, 0, r.stderr);
      assert.equal(fs.readFileSync(target, 'utf8'), 'verified executable fixture');
    } else {
      assert.equal(r.status, 1);
      assert.match(r.stderr, {
        download: /download failed/,
        extract: /extraction failed/,
        version: /failed --version/,
        existing: /EEXIST/,
      }[failure]);
      if (failure === 'existing') assert.equal(fs.readFileSync(target, 'utf8'), 'preserve me');
      else assert.ok(!fs.existsSync(target));
    }
    assert.equal(fs.readFileSync(path.join(path.dirname(target), 'keep'), 'utf8'), 'other agent');
    assert.ok(!fs.readdirSync(home).some(name => name.startsWith('hgsdlc-opencode-')));
  });
}
