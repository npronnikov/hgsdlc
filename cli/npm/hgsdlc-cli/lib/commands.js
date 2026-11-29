'use strict';

const crypto = require('crypto');
const fs = require('fs');
const path = require('path');
const readline = require('readline');
const { Writable } = require('stream');
const { spawn, spawnSync } = require('child_process');

const { readConfig, writeConfig, hasPostgresConfig } = require('./config');
const { javaMajorVersion, requireJava } = require('./java');
const { requestJson, requestOk } = require('./net');
const { configureUsage, die, formatStatus, runUsage } = require('./output');
const {
  configFile,
  configHome,
  jarCacheDir,
  logFile,
  pidFile,
} = require('./paths');
const {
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
} = require('./process-manager');
const { resolveBackendJar } = require('./backend-jar');
const { confirmUpdate } = require('./update-prompt');
const { installCli, uninstallCli } = require('./self-install');
const { distributionBaseUrl } = require('./urls');
const { setupAgent, reportAgents } = require('./agents');
const { withAgentPath } = require('./agent-tools');

async function cmdConfigure(args) {
  const current = readConfig();
  const next = {
    ...current,
    DB_URL: current.DB_URL || 'jdbc:postgresql://localhost:5432/hgsdlc',
    DB_USERNAME: current.DB_USERNAME || 'hgsdlc',
    DB_PASSWORD: current.DB_PASSWORD || 'hgsdlc',
    HGSDLC_EXTERNAL_GATE_CALLBACK_BASE_URL: current.HGSDLC_EXTERNAL_GATE_CALLBACK_BASE_URL || '',
    HGSDLC_SECRET_STORE_ENCRYPTION_KEY: current.HGSDLC_SECRET_STORE_ENCRYPTION_KEY
      || process.env.HGSDLC_SECRET_STORE_ENCRYPTION_KEY || '',
  };
  if (args.length === 0) {
    await promptConfigure(next);
    writeConfig(next);
    console.log(`Saved application configuration to ${configFile()}`);
    return;
  }

  if (args.length === 1 && (args[0] === '-h' || args[0] === '--help')) {
    configureUsage();
    return;
  }
  die(`unknown configure option: ${args[0]}`);
}

async function promptConfigure(config) {
  const pipedAnswers = process.stdin.isTTY ? [] : fs.readFileSync(0, 'utf8').split(/\r?\n/);
  let answerIndex = 0;
  let hideInput = false;
  const output = new Writable({
    write(chunk, encoding, callback) {
      if (hideInput) callback();
      else process.stdout.write(chunk, encoding, callback);
    },
  });
  const rl = process.stdin.isTTY
    ? readline.createInterface({ input: process.stdin, output, terminal: true }) : null;
  const ask = (setting) => {
    console.log('');
    console.log(setting.name);
    console.log(setting.description);
    const hint = setting.secret
      ? (setting.current ? 'configured; Enter to keep' : 'Enter to generate once')
      : setting.current;
    const prompt = `Value [${hint}]: `;
    if (!rl) {
      const answer = String(pipedAnswers[answerIndex] || '').trim();
      answerIndex += 1;
      console.log(prompt.trimEnd());
      return Promise.resolve(answer || setting.current);
    }
    return new Promise((resolve) => {
      if (setting.secret) process.stdout.write(prompt);
      hideInput = Boolean(setting.secret);
      rl.question(setting.secret ? '' : prompt, (answer) => {
        hideInput = false;
        if (setting.secret) console.log('');
        resolve(String(answer || '').trim() || setting.current);
      });
    });
  };

  console.log('Application configuration');
  console.log('Press Enter to keep the value shown in brackets.');
  config.DB_URL = await ask({
    name: 'DB_URL',
    description: 'JDBC URL used by hgsdlc to connect to PostgreSQL.',
    current: config.DB_URL,
  });
  config.DB_USERNAME = await ask({
    name: 'DB_USERNAME',
    description: 'PostgreSQL user name.',
    current: config.DB_USERNAME,
  });
  config.DB_PASSWORD = await ask({
    name: 'DB_PASSWORD',
    description: 'PostgreSQL password.',
    current: config.DB_PASSWORD || '',
  });
  config.HGSDLC_EXTERNAL_GATE_CALLBACK_BASE_URL = await ask({
    name: 'HGSDLC_EXTERNAL_GATE_CALLBACK_BASE_URL',
    description: 'Base URL of this hgsdlc instance reachable from external systems (Jenkins/GitLab). Required for CALLBACK completion mode of external gates; keep empty to use polling only.',
    current: config.HGSDLC_EXTERNAL_GATE_CALLBACK_BASE_URL || '',
  });
  let key;
  try {
    key = await ask({
      name: 'HGSDLC_SECRET_STORE_ENCRYPTION_KEY',
      description: 'Required to start the backend, even without external gates. Base64-encoded 32-byte key. Input is hidden. Keep and back up the same key for this database; replacing it makes stored secrets unreadable.',
      current: config.HGSDLC_SECRET_STORE_ENCRYPTION_KEY || '',
      secret: true,
    });
  } finally {
    rl?.close();
  }
  if (!key) {
    key = crypto.randomBytes(32).toString('base64');
    console.log('Generated a persistent encryption key; it will be saved in config.env. Back up this file securely.');
  }
  key = key.trim();
  if (!/^[A-Za-z0-9+/]{43}=?$/.test(key) || Buffer.from(key, 'base64').length !== 32) {
    throw new Error('HGSDLC_SECRET_STORE_ENCRYPTION_KEY must be a Base64-encoded 32-byte key; configuration was not saved');
  }
  config.HGSDLC_SECRET_STORE_ENCRYPTION_KEY = key;
}

function newRunId() {
  if (typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID();
  }
  return crypto.randomBytes(16).toString('hex');
}

function normalizePort(value) {
  if (!/^\d+$/.test(String(value || ''))) {
    die('--port requires a numeric value');
  }
  const port = Number(value);
  if (!Number.isInteger(port) || port < 1 || port > 65535) {
    die('--port must be between 1 and 65535');
  }
  return String(port);
}

function startStatusIntervalMs() {
  const value = Number(process.env.HGSDLC_START_STATUS_INTERVAL_MS || 5000);
  if (!Number.isFinite(value) || value < 250) {
    return 5000;
  }
  return value;
}

function runtimeProfiles(postgresConfigured) {
  return postgresConfigured ? 'local,postgres' : 'local';
}

async function cmdRun(embeddedBaseUrl, args) {
  let appVersion = 'latest';
  let appPort = process.env.SERVER_PORT || '8080';
  for (let i = 0; i < args.length; i += 1) {
    const option = args[i];
    const value = args[i + 1];
    if (option === '-h' || option === '--help') {
      runUsage();
      return;
    }
    if (option === '--version') {
      if (!value || value.startsWith('--')) die('--version requires a value');
      appVersion = value;
      i += 1;
    } else if (option === '--port') {
      if (!value || value.startsWith('--')) die('--port requires a value');
      appPort = normalizePort(value);
      i += 1;
    } else {
      die(`unknown run option: ${option}`);
    }
  }

  const config = readConfig();
  requireJava();
  const resolved = await resolveBackendJar(embeddedBaseUrl, appVersion, { confirmUpdate });

  const existing = readPidInfo();
  if (existing.pid && isRunningPid(existing.pid)) {
    if (isManagedRunning(existing)) {
      die(`hgsdlc application is already running (pid ${existing.pid})`);
    }
    die(unverifiedPidMessage());
  }
  removePidFile();
  fs.mkdirSync(configHome(), { recursive: true });
  fs.mkdirSync(jarCacheDir(), { recursive: true });
  fs.mkdirSync(require('path').dirname(logFile()), { recursive: true });
  fs.writeFileSync(logFile(), '', { mode: 0o600 });
  const out = fs.openSync(logFile(), 'a');
  const runId = newRunId();
  const postgresConfigured = hasPostgresConfig(config);
  const env = withAgentPath({
    ...process.env,
    ...config,
    HGSDLC_RUN_ID: runId,
    SERVER_PORT: appPort,
    SPRING_PROFILES_ACTIVE: runtimeProfiles(postgresConfigured),
  });
  const childState = { error: null, exited: false };
  const child = spawn('java', ['-jar', resolved.jar], {
    cwd: configHome(),
    detached: true,
    stdio: ['ignore', out, out],
    env,
  });
  child.once('error', (error) => {
    childState.error = error;
  });
  child.once('exit', () => {
    childState.exited = true;
  });
  fs.closeSync(out);

  const healthUrl = defaultHealthUrl(appPort);
  console.log(`Starting hgsdlc application on port ${appPort}...`);
  try {
    await waitForApplicationHealth(child, childState, healthUrl, logFile(), {
      statusIntervalMs: startStatusIntervalMs(),
      onStatus: ({ elapsedSeconds }) => {
        console.log(`Still starting hgsdlc application (${elapsedSeconds}s elapsed). Logs: ${logFile()}`);
      },
    });
  } catch (error) {
    if (child.pid) {
      await stopPid(child.pid);
    }
    removePidFile();
    throw error;
  }

  writePidInfo({
    healthUrl,
    jar: resolved.jar,
    pid: child.pid,
    runId,
    startedAt: new Date().toISOString(),
  });
  child.unref();
  console.log(`Started hgsdlc application (pid ${child.pid})`);
  console.log(`Logs: ${logFile()}`);
  if (process.stdin.isTTY && process.stdout.isTTY) {
    await streamLogsUntilKey(String(child.pid), logFile());
  }
}

async function cmdLogs(args) {
  if (args.length > 0) {
    die(`unknown logs option: ${args[0]}`);
  }
  const info = readPidInfo();
  if (!info.pid || !isRunningPid(info.pid)) {
    removePidFile();
    die('hgsdlc application is not running');
  }
  if (!isManagedRunning(info)) {
    die(unverifiedPidMessage());
  }
  if (!fs.existsSync(logFile())) {
    die(`log file not found: ${logFile()}`);
  }
  if (process.stdin.isTTY && process.stdout.isTTY) {
    await streamLogsUntilKey(info.pid, logFile());
  } else {
    process.stdout.write(fs.readFileSync(logFile()));
  }
}

async function cmdStop(args) {
  if (args.length > 0) {
    die(`unknown stop option: ${args[0]}`);
  }
  const info = readPidInfo();
  if (!info.pid || !isRunningPid(info.pid)) {
    removePidFile();
    console.log('hgsdlc application is not running');
    return;
  }
  if (!isManagedRunning(info)) {
    die(unverifiedPidMessage());
  }
  await stopPid(info.pid);
  removePidFile();
  console.log(`Stopped hgsdlc application (pid ${info.pid})`);
}

async function cmdDoctor(embeddedBaseUrl = '') {
  let failed = 0;
  const report = (status, message) => console.log(`${formatStatus(status)} ${message}`);
  const nodeMajor = Number(String(process.versions.node || '').split('.')[0]);
  if (Number.isInteger(nodeMajor) && nodeMajor >= 18) {
    report('OK', `Node.js ${process.versions.node}`);
  } else {
    report('REQUIRED', `Node.js 18+ is required, found ${process.versions.node || 'unknown'}`);
    failed = 1;
  }

  const java = spawnSync('java', ['-version'], { encoding: 'utf8' });
  const major = java.error ? 0 : javaMajorVersion();
  if (!java.error && java.status === 0 && major >= 21) {
    const line = `${java.stderr || ''}${java.stdout || ''}`.split(/\r?\n/)[0];
    report('OK', `Java: ok (${line})`);
  } else {
    report('REQUIRED', 'Java 21+ was not found (required for hgsdlc run)');
    failed = 1;
  }

  const git = spawnSync('git', ['--version'], { encoding: 'utf8' });
  if (git.status === 0) {
    report('OK', `Git: ${(git.stdout || '').trim().split(/\r?\n/)[0]}`);
  } else {
    report('REQUIRED', 'Git was not found (required for Git-based flows)');
    failed = 1;
  }

  const writableTarget = fs.existsSync(configHome()) ? configHome() : path.dirname(configHome());
  try {
    fs.accessSync(writableTarget, fs.constants.W_OK);
    report('OK', 'hgsdlc home is writable');
  } catch {
    report('REQUIRED', `${configHome()} is not writable`);
    failed = 1;
  }

  const baseUrl = distributionBaseUrl(embeddedBaseUrl);
  if (await requestOk(`${baseUrl}/cli/health`, 3000)) {
    report('OK', 'Distribution server is reachable');
  } else {
    report('REQUIRED', `Distribution server is unavailable at ${baseUrl}`);
    failed = 1;
  }

  reportAgents();
  const config = readConfig();
  if (hasPostgresConfig(config)) {
    report('OK', `PostgreSQL config: configured (${config.DB_URL}, user ${config.DB_USERNAME})`);
  } else {
    report('OPTIONAL', "PostgreSQL config: not configured (run 'hgsdlc configure' for persistent storage)");
  }
  return failed;
}

async function cmdInstall(embeddedBaseUrl, args) {
  if (args.length > 0) {
    die(`unknown install option: ${args[0]}`);
  }
  await installCli(embeddedBaseUrl);
  console.log('');
  console.log('Environment check');
  const doctorStatus = await cmdDoctor(embeddedBaseUrl);
  if (doctorStatus === 0) {
    console.log('Environment is ready');
  } else {
    console.log("CLI installation completed; fix required items and run 'hgsdlc doctor' again");
  }
}

function cmdUninstall(args) {
  if (args.length > 0) {
    die(`unknown uninstall option: ${args[0]}`);
  }
  uninstallCli();
}

async function updateCli(embeddedBaseUrl, packageJson) {
  const baseUrl = distributionBaseUrl(embeddedBaseUrl);
  const manifest = await requestJson(`${baseUrl}/cli/manifest.json`);
  if (manifest.version === packageJson.version) {
    console.log(`hgsdlc cli is up to date (${packageJson.version})`);
    return;
  }
  await installCli(embeddedBaseUrl, manifest);
}

async function cmdSetup(embeddedBaseUrl, args = []) {
  await setupAgent(args, embeddedBaseUrl);
}

module.exports = {
  cmdConfigure,
  cmdDoctor,
  cmdInstall,
  cmdLogs,
  cmdRun,
  cmdSetup,
  cmdStop,
  cmdUninstall,
  runtimeProfiles,
  updateCli,
};
