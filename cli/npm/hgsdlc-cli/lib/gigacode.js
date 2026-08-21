'use strict';

const fs = require('fs');
const path = require('path');
const readline = require('readline');
const { spawnSync } = require('child_process');

const { extractTarGz } = require('./archive');
const { compareVersions, sha256 } = require('./backend-jar');
const { die } = require('./output');
const {
  gigacodeCliPath,
  gigacodeExecutablePath,
  gigacodeInstallDir,
  gigacodeRoot,
  homeDir,
  shellProfilePath,
  windowsGigacodeCmdPath,
  windowsGigacodePsPath,
} = require('./paths');
const { distributionBaseUrl } = require('./urls');
const { requestBuffer, requestJson } = require('./net');

function platformKey() {
  return `${process.platform}-${process.arch}`;
}

function parseGigacodeVersion(output) {
  const text = String(output || '').trim();
  const match = text.match(/gigacode\s+([^\s]+)/i) || text.match(/^v?(\d+(?:\.\d+)+(?:[-+][0-9A-Za-z.-]+)?)$/);
  return match ? match[1] : '';
}

function installedGigacodeVersion() {
  const cli = gigacodeCliPath();
  if (!fs.existsSync(cli)) {
    return '';
  }
  const check = spawnSync(process.execPath, [cli, '--version'], { encoding: 'utf8' });
  if (check.status !== 0) {
    return '';
  }
  return parseGigacodeVersion(check.stdout || check.stderr);
}

function pathGigacodeVersion() {
  const check = spawnSync('gigacode', ['-v'], { encoding: 'utf8' });
  if (check.status !== 0) {
    return '';
  }
  return parseGigacodeVersion(check.stdout || check.stderr);
}

function pathEntries() {
  return String(process.env.PATH || '').split(path.delimiter).filter(Boolean);
}

function commandCandidates(command) {
  if (process.platform !== 'win32') {
    return [command];
  }
  const pathext = String(process.env.PATHEXT || '.EXE;.CMD;.BAT;.COM;.PS1')
    .split(';')
    .filter(Boolean);
  return pathext.map((ext) => `${command}${ext.toLowerCase()}`);
}

function isHgsdlcGigacodeShim(file) {
  try {
    const content = fs.readFileSync(file, 'utf8');
    return content.includes('gigacode-proxy.js') && content.includes('hgsdlc');
  } catch {
    return false;
  }
}

function cleanupHgsdlcGigacodeShimsOnPath() {
  for (const entry of pathEntries()) {
    for (const candidate of commandCandidates('gigacode')) {
      const file = path.join(entry, candidate);
      let stat;
      try {
        stat = fs.statSync(file);
      } catch {
        continue;
      }
      if (!stat.isFile() || (process.platform !== 'win32' && (stat.mode & 0o111) === 0)) {
        continue;
      }
      if (!isHgsdlcGigacodeShim(file)) {
        return;
      }
      try {
        fs.rmSync(file, { force: true });
        console.log(`Removed obsolete hgsdlc gigacode shim at ${file}`);
      } catch (error) {
        console.error(`Could not remove obsolete hgsdlc gigacode shim at ${file}: ${error.message}`);
      }
    }
  }
}

function writeUnixGigacodeLauncher() {
  const body = '#!/bin/sh\nexec node "$HOME/.gigacode/bin/cli.js" "$@"\n';
  fs.writeFileSync(gigacodeExecutablePath(), body, { mode: 0o755 });
  fs.chmodSync(gigacodeExecutablePath(), 0o755);
}

function writeWindowsGigacodeLaunchers() {
  fs.writeFileSync(windowsGigacodeCmdPath(), '@ECHO off\r\nnode "%USERPROFILE%\\.gigacode\\bin\\cli.js" %*\r\n');
  fs.writeFileSync(windowsGigacodePsPath(), '& node "$HOME\\.gigacode\\bin\\cli.js" @args\r\nexit $LASTEXITCODE\r\n');
}

function writeGigacodeLaunchers() {
  if (process.platform === 'win32') {
    writeWindowsGigacodeLaunchers();
  } else {
    writeUnixGigacodeLauncher();
  }
}

function printGigacodePathHint() {
  if (pathEntries().includes(gigacodeInstallDir())) {
    return;
  }
  if (process.platform === 'win32') {
    console.log(`Add ${gigacodeInstallDir()} to your user PATH to run gigacode from a new shell`);
    return;
  }
  const profile = shellProfilePath();
  console.log(`Restart your shell or run: source ${profile}`);
}

function prependGigacodeInstallDirForCurrentProcess() {
  if (pathEntries().includes(gigacodeInstallDir())) {
    return;
  }
  process.env.PATH = `${gigacodeInstallDir()}${path.delimiter}${process.env.PATH || ''}`;
}

function ensureGigacodePathConfigured() {
  if (process.platform === 'win32') {
    return;
  }
  const profile = shellProfilePath();
  const marker = '# hgsdlc gigacode';
  const line = 'export PATH="$HOME/.gigacode/bin:$PATH"';
  let content = '';
  try {
    content = fs.readFileSync(profile, 'utf8');
  } catch {
    // Create the profile below.
  }
  if (content.includes('$HOME/.gigacode/bin') || content.includes(`${homeDir()}/.gigacode/bin`)) {
    return;
  }
  const prefix = content && !content.endsWith('\n') ? '\n' : '';
  fs.appendFileSync(profile, `${prefix}${marker}\n${line}\n`);
  console.log(`Added gigacode PATH entry to ${profile}`);
}

async function installGigacodeFromManifest(manifest, asset) {
  const archive = await requestBuffer(asset.url);
  if (asset.sha256 && sha256(archive) !== asset.sha256) {
    die(`checksum mismatch for ${asset.url}`);
  }

  const installDir = gigacodeInstallDir();
  fs.rmSync(installDir, { recursive: true, force: true });
  fs.mkdirSync(installDir, { recursive: true });
  extractTarGz(archive, installDir);
  writeGigacodeLaunchers();
  fs.mkdirSync(gigacodeRoot(), { recursive: true });
  fs.writeFileSync(path.join(gigacodeRoot(), '.install-dir'), installDir);

  const cli = gigacodeCliPath();
  if (!fs.existsSync(cli)) {
    die(`installed gigacode archive did not contain cli.js at ${cli}`);
  }
  const check = spawnSync(process.execPath, [cli, '--version'], { encoding: 'utf8' });
  if (check.status !== 0) {
    die(`installed gigacode did not pass --version: ${(check.stderr || check.stdout || '').trim()}`);
  }
  const versionLabel = manifest.version ? ` ${manifest.version}` : '';
  console.log(`Installed gigacode${versionLabel} to ${installDir}`);
  console.log((check.stdout || '').trim());
  ensureGigacodePathConfigured();
  printGigacodePathHint();
  prependGigacodeInstallDirForCurrentProcess();
}

async function confirmGigacodeUpdate(localVersion, remoteVersion) {
  console.log(`gigacode ${localVersion} is installed; update to ${remoteVersion} is available`);
  if (!process.stdin.isTTY || !process.stdout.isTTY) {
    console.log(`Updating gigacode to ${remoteVersion}`);
    return true;
  }
  const rl = readline.createInterface({ input: process.stdin, output: process.stdout });
  const answer = await new Promise((resolve) => {
    rl.question(`Update gigacode to ${remoteVersion}? [y/N] `, resolve);
  });
  rl.close();
  if (/^(y|yes)$/i.test(String(answer).trim())) {
    console.log(`Updating gigacode to ${remoteVersion}`);
    return true;
  }
  console.log('Skipped gigacode update');
  return false;
}

async function setupGigacode(embeddedBaseUrl) {
  cleanupHgsdlcGigacodeShimsOnPath();
  const localVersion = installedGigacodeVersion();
  if (!localVersion) {
    const existingVersion = pathGigacodeVersion();
    if (existingVersion) {
      console.log(`gigacode ${existingVersion} is already installed on PATH; managed gigacode setup skipped`);
      return;
    }
  }

  const baseUrl = distributionBaseUrl(embeddedBaseUrl);
  const manifest = await requestJson(`${baseUrl}/gigacode/manifest.json`);
  const asset = manifest.assets?.[platformKey()] || manifest.assets?.['linux-x64'];
  if (!asset) {
    die(`gigacode is not available for ${platformKey()}`);
  }

  if (!localVersion) {
    await installGigacodeFromManifest(manifest, asset);
    return;
  }

  if (!manifest.version) {
    await installGigacodeFromManifest(manifest, asset);
    return;
  }

  const comparison = compareVersions(localVersion, manifest.version);
  if (comparison === 0) {
    console.log(`gigacode ${localVersion} is already installed at ${gigacodeInstallDir()}`);
    writeGigacodeLaunchers();
    ensureGigacodePathConfigured();
    printGigacodePathHint();
    prependGigacodeInstallDirForCurrentProcess();
    return;
  }
  if (comparison > 0) {
    console.log(`gigacode ${localVersion} is already installed and newer than bundled ${manifest.version}`);
    writeGigacodeLaunchers();
    ensureGigacodePathConfigured();
    printGigacodePathHint();
    prependGigacodeInstallDirForCurrentProcess();
    return;
  }

  if (await confirmGigacodeUpdate(localVersion, manifest.version)) {
    await installGigacodeFromManifest(manifest, asset);
  }
}

function runGigacodeVersion() {
  const result = spawnSync('gigacode', ['-v'], { encoding: 'utf8' });
  if (result.status === 0) {
    console.log(`gigacode: ok (${(result.stdout || '').trim().split(/\r?\n/)[0]})`);
    return 0;
  }
  console.log("gigacode: missing or unavailable (run 'hgsdlc setup')");
  return 1;
}

module.exports = {
  runGigacodeVersion,
  setupGigacode,
};
