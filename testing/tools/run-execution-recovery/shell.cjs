/* Shell crash fixture: append durable execution evidence outside the repository. */
'use strict';

const fs = require('node:fs');
const path = require('node:path');
const {execFileSync} = require('node:child_process');

const id = process.cwd().split(path.sep).find(part => /^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i.test(part));
if (!id) throw new Error('Cannot locate Run ID in command workspace');
const directory = path.join(process.env.TICK_FIXTURE_ROOT || '/tmp/workspace/.tick-acceptance', id);
fs.mkdirSync(directory, {recursive: true});

function emit(event, details = {}) {
  fs.appendFileSync(path.join(directory, 'events.jsonl'), JSON.stringify({
    at: new Date().toISOString(), event, id, pid: process.pid, ...details
  }) + '\n');
}

async function main() {
  const root = execFileSync('git', ['rev-parse', '--show-toplevel'], {encoding: 'utf8'}).trim();
  const marker = path.join(root, 'p2-shell-dirty.txt');
  emit('crash-shell-start', {checkpointRestored: !fs.existsSync(marker)});
  fs.writeFileSync(marker, 'physical command ran\n');
  emit('crash-shell-held');
  const deadline = Date.now() + 180000;
  while (!fs.existsSync(path.join(directory, 'release-crash-shell'))) {
    if (Date.now() > deadline) throw new Error('shell hold timed out');
    await new Promise(resolve => setTimeout(resolve, 50));
  }
  emit('crash-shell-complete');
}

main().catch(error => {
  emit('crash-shell-error', {message: error.message});
  process.exitCode = 1;
});
