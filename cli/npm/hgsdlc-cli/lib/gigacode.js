'use strict';

const fs = require('fs');
const path = require('path');
const readline = require('readline');
const { spawnSync } = require('child_process');

const { extractTarGz } = require('./archive');
const { compareVersions, sha256 } = require('./backend-jar');
const { die, formatStatus } = require('./output');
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
  return currentPathValue().split(path.delimiter).filter(Boolean);
}

function currentPathEnvName() {
  if (Object.prototype.hasOwnProperty.call(process.env, 'Path')) {
    return 'Path';
  }
  return 'PATH';
}

function currentPathValue() {
  return String(process.env[currentPathEnvName()] || process.env.PATH || process.env.Path || '');
}

function normalizePathEntry(entry) {
  let normalized = String(entry || '').trim().replace(/[\\/]+$/, '');
  if (process.platform === 'win32') {
    normalized = normalized.toLowerCase();
  }
  return normalized;
}

function hasPathEntry(target) {
  const normalizedTarget = normalizePathEntry(target);
  return pathEntries().some((entry) => normalizePathEntry(entry) === normalizedTarget);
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
  if (hasPathEntry(gigacodeInstallDir())) {
    return;
  }
  if (process.platform === 'win32') {
    console.log(`Open a new terminal to use gigacode directly`);
    return;
  }
  const profile = shellProfilePath();
  console.log(`Restart your shell or run: source ${profile}`);
}

function prependGigacodeInstallDirForCurrentProcess() {
  if (hasPathEntry(gigacodeInstallDir())) {
    return;
  }
  const name = currentPathEnvName();
  process.env[name] = `${gigacodeInstallDir()}${path.delimiter}${currentPathValue()}`;
}

function windowsUserPathScript() {
  return `
$ErrorActionPreference = 'Stop'
$bin = $env:HGSDLC_GIGACODE_BIN
if ([string]::IsNullOrWhiteSpace($bin)) {
  throw 'HGSDLC_GIGACODE_BIN is empty'
}

function Normalize-PathEntry([string]$value) {
  if ([string]::IsNullOrWhiteSpace($value)) {
    return ''
  }
  return ($value.Trim() -replace '[\\\\/]+$', '')
}

$current = [Environment]::GetEnvironmentVariable('Path', 'User')
if ($null -eq $current) {
  $current = ''
}

$parts = $current -split ';' | Where-Object { -not [string]::IsNullOrWhiteSpace($_) }
$normalizedBin = Normalize-PathEntry $bin
foreach ($part in $parts) {
  if ([string]::Equals((Normalize-PathEntry $part), $normalizedBin, [StringComparison]::OrdinalIgnoreCase)) {
    Write-Output 'present'
    exit 0
  }
}

$next = (@($parts) + $bin) -join ';'
[Environment]::SetEnvironmentVariable('Path', $next, 'User')
Write-Output 'added'
`;
}

function ensureWindowsUserPathConfigured() {
  const installDir = gigacodeInstallDir();
  const result = spawnSync('powershell.exe', [
    '-NoProfile',
    '-NonInteractive',
    '-ExecutionPolicy',
    'Bypass',
    '-Command',
    windowsUserPathScript(),
  ], {
    encoding: 'utf8',
    env: { ...process.env, HGSDLC_GIGACODE_BIN: installDir },
  });

  if (result.status !== 0) {
    const reason = (result.stderr || result.stdout || result.error?.message || '').trim();
    console.error(`Could not add gigacode to user PATH: ${reason || 'PowerShell failed'}`);
    return;
  }

  if (String(result.stdout || '').split(/\r?\n/).some((line) => line.trim() === 'added')) {
    console.log(`Added gigacode to user PATH: ${installDir}`);
    console.log('Open a new terminal to use gigacode directly');
  }
  prependGigacodeInstallDirForCurrentProcess();
}

function ensureGigacodePathConfigured() {
  if (process.platform === 'win32') {
    ensureWindowsUserPathConfigured();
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
  const manifest = await requestJson(`${baseUrl}/cli/gigacode/manifest.json`);
  const asset = manifest.assets?.[platformKey()] || manifest.assets?.universal;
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
  const version = installedGigacodeVersion() || pathGigacodeVersion();
  if (version) {
    console.log(`${formatStatus('OK')} gigacode: ok (gigacode ${version})`);
    return 0;
  }
  console.log(`${formatStatus('OPTIONAL')} gigacode: missing or unavailable (run 'hgsdlc setup' when needed)`);
  return 1;
}

module.exports = {
  runGigacodeVersion,
  setupGigacode,
};
