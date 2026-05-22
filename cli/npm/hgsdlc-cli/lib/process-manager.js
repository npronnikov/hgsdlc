'use strict';

const fs = require('fs');
const { spawnSync } = require('child_process');

const { pidFile } = require('./paths');
const { requestOk } = require('./net');

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

function readPidInfo() {
  try {
    const content = fs.readFileSync(pidFile(), 'utf8').trim();
    if (!content) {
      return {};
    }
    if (content.startsWith('{')) {
      const parsed = JSON.parse(content);
      return {
        healthUrl: parsed.healthUrl || '',
        jar: parsed.jar || '',
        pid: String(parsed.pid || ''),
        runId: parsed.runId || '',
        startedAt: parsed.startedAt || '',
      };
    }
    return { legacy: true, pid: content };
  } catch {
    return {};
  }
}

function writePidInfo(info) {
  fs.writeFileSync(pidFile(), `${JSON.stringify(info, null, 2)}\n`, { mode: 0o600 });
}

function removePidFile() {
  fs.rmSync(pidFile(), { force: true });
}

function isRunningPid(pid) {
  if (!/^\d+$/.test(String(pid || ''))) {
    return false;
  }
  try {
    process.kill(Number(pid), 0);
    return true;
  } catch {
    return false;
  }
}

function processHasRunId(pid, runId) {
  if (!runId || process.platform !== 'linux') {
    return false;
  }
  try {
    const environ = fs.readFileSync(`/proc/${pid}/environ`);
    return environ
      .toString('utf8')
      .split('\0')
      .includes(`HGSDLC_RUN_ID=${runId}`);
  } catch {
    return false;
  }
}

function isManagedRunning(info) {
  if (!info?.pid || !isRunningPid(info.pid)) {
    return false;
  }
  if (!info.runId || info.legacy) {
    return false;
  }
  if (process.platform !== 'linux') {
    return true;
  }
  return processHasRunId(info.pid, info.runId);
}

function unverifiedPidMessage() {
  return `pid file points to a running process that cannot be verified as hgsdlc: ${pidFile()}`;
}

async function stopPid(pid) {
  if (process.platform === 'win32') {
    const result = spawnSync('taskkill', ['/PID', String(pid), '/T', '/F'], { encoding: 'utf8' });
    if (result.status !== 0) {
      throw new Error(`failed to stop hgsdlc application (pid ${pid})`);
    }
    return;
  }

  try {
    process.kill(-Number(pid), 'SIGTERM');
  } catch {
    try {
      process.kill(Number(pid), 'SIGTERM');
    } catch {
      return;
    }
  }

  for (let i = 0; i < 50; i += 1) {
    if (!isRunningPid(pid)) {
      return;
    }
    await sleep(100);
  }

  try {
    process.kill(-Number(pid), 'SIGKILL');
  } catch {
    try {
      process.kill(Number(pid), 'SIGKILL');
    } catch {
      // Process may have exited between polling and SIGKILL.
    }
  }
}

async function streamLogsUntilKey(appPid, file) {
  console.log('Press any key to detach logs. Application will keep running.');
  let offset = 0;
  if (fs.existsSync(file)) {
    const content = fs.readFileSync(file);
    process.stdout.write(content);
    offset = content.length;
  }
  process.stdin.setRawMode?.(true);
  process.stdin.resume();
  let done = false;
  const onData = () => { done = true; };
  process.stdin.once('data', onData);
  while (!done && isRunningPid(appPid)) {
    if (fs.existsSync(file)) {
      const stat = fs.statSync(file);
      if (stat.size > offset) {
        const fd = fs.openSync(file, 'r');
        const chunk = Buffer.alloc(stat.size - offset);
        fs.readSync(fd, chunk, 0, chunk.length, offset);
        fs.closeSync(fd);
        process.stdout.write(chunk);
        offset = stat.size;
      }
    }
    await sleep(200);
  }
  process.stdin.off?.('data', onData);
  process.stdin.setRawMode?.(false);
  process.stdin.pause();
}

function defaultHealthUrl(port = process.env.SERVER_PORT || '8080') {
  return `http://127.0.0.1:${port}/actuator/health`;
}

async function waitForApplicationHealth(child, childState, healthUrl, appLogFile, options = {}) {
  const timeoutMs = options.timeoutMs ?? 30000;
  const statusIntervalMs = options.statusIntervalMs ?? 5000;
  const onStatus = typeof options.onStatus === 'function' ? options.onStatus : null;
  const startedAt = Date.now();
  const deadline = Date.now() + timeoutMs;
  let nextStatusAt = startedAt + statusIntervalMs;
  while (Date.now() < deadline) {
    if (childState.error) {
      throw childState.error;
    }
    if (childState.exited || !child.pid || !isRunningPid(child.pid)) {
      throw new Error(`hgsdlc application exited before becoming healthy. See logs: ${appLogFile}`);
    }
    if (await requestOk(healthUrl, 500)) {
      await sleep(100);
      if (childState.error) {
        throw childState.error;
      }
      if (childState.exited || !child.pid || !isRunningPid(child.pid)) {
        throw new Error(`hgsdlc application exited before becoming healthy. See logs: ${appLogFile}`);
      }
      return;
    }
    if (onStatus && Date.now() >= nextStatusAt) {
      onStatus({ elapsedSeconds: Math.round((Date.now() - startedAt) / 1000) });
      nextStatusAt += statusIntervalMs;
    }
    await sleep(250);
  }
  throw new Error(`hgsdlc application did not become healthy within ${Math.round(timeoutMs / 1000)}s. See logs: ${appLogFile}`);
}

module.exports = {
  defaultHealthUrl,
  isManagedRunning,
  isRunningPid,
  readPidInfo,
  removePidFile,
  stopPid,
  streamLogsUntilKey,
  unverifiedPidMessage,
  waitForApplicationHealth,
  writePidInfo,
};
