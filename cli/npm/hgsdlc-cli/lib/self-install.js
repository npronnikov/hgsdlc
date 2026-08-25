'use strict';

const fs = require('fs');
const path = require('path');
const { spawnSync } = require('child_process');

const { extractTarGz } = require('./archive');
const { sha256 } = require('./backend-jar');
const { requestBuffer, requestJson } = require('./net');
const {
  cliBinDir,
  cliCurrentVersionFile,
  cliLauncherPath,
  cliReleasesDir,
  cliRoot,
  homeDir,
  shellProfilePath,
} = require('./paths');
const { distributionBaseUrl } = require('./urls');

const PROFILE_START = '# >>> hgsdlc managed PATH >>>';
const PROFILE_END = '# <<< hgsdlc managed PATH <<<';
const PROFILE_LINE = 'export PATH="$HOME/.hgsdlc/bin:$PATH"';

function escapeRegExp(value) {
  return value.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
}

function managedProfileBlockPattern(flags = '') {
  return new RegExp(
    `(^|\\r?\\n)${escapeRegExp(PROFILE_START)}\\r?\\n${escapeRegExp(PROFILE_LINE)}\\r?\\n${escapeRegExp(PROFILE_END)}(?=\\r?\\n|$)`,
    flags,
  );
}

function windowsUserPathScript() {
  return `
$ErrorActionPreference = 'Stop'
$bin = $env:HGSDLC_CLI_BIN
$operation = $env:HGSDLC_CLI_PATH_OPERATION
if ([string]::IsNullOrWhiteSpace($bin)) { throw 'HGSDLC_CLI_BIN is empty' }

function Normalize-PathEntry([string]$value) {
  if ([string]::IsNullOrWhiteSpace($value)) { return '' }
  return ($value.Trim() -replace '[\\\\/]+$', '')
}

$current = [Environment]::GetEnvironmentVariable('Path', 'User')
if ($null -eq $current) { $current = '' }
$parts = @($current -split ';' | Where-Object { -not [string]::IsNullOrWhiteSpace($_) })
$normalizedBin = Normalize-PathEntry $bin
$matching = @($parts | Where-Object {
  [string]::Equals((Normalize-PathEntry $_), $normalizedBin, [StringComparison]::OrdinalIgnoreCase)
})

if ($operation -eq 'add') {
  if ($matching.Count -gt 0) { Write-Output 'present'; exit 0 }
  [Environment]::SetEnvironmentVariable('Path', (@($parts) + $bin) -join ';', 'User')
  Write-Output 'added'
  exit 0
}
if ($operation -eq 'remove') {
  if ($matching.Count -eq 0) { Write-Output 'absent'; exit 0 }
  $next = @($parts | Where-Object {
    -not [string]::Equals((Normalize-PathEntry $_), $normalizedBin, [StringComparison]::OrdinalIgnoreCase)
  }) -join ';'
  [Environment]::SetEnvironmentVariable('Path', $next, 'User')
  Write-Output 'removed'
  exit 0
}
throw "Unsupported PATH operation: $operation"
`;
}

function updateWindowsUserPath(operation) {
  const result = spawnSync('powershell.exe', [
    '-NoProfile',
    '-NonInteractive',
    '-ExecutionPolicy',
    'Bypass',
    '-Command',
    windowsUserPathScript(),
  ], {
    encoding: 'utf8',
    env: {
      ...process.env,
      HGSDLC_CLI_BIN: cliBinDir(),
      HGSDLC_CLI_PATH_OPERATION: operation,
    },
  });
  if (result.status !== 0) {
    const reason = (result.stderr || result.stdout || result.error?.message || '').trim();
    throw new Error(`could not ${operation} hgsdlc user PATH entry: ${reason || 'PowerShell failed'}`);
  }
  return String(result.stdout || '').split(/\r?\n/).map((line) => line.trim());
}

function windowsPathOwnershipFile() {
  return path.join(cliRoot(), 'windows-path-owned');
}

function requireManifest(manifest) {
  const version = String(manifest?.version || '').trim();
  const tarballUrl = String(manifest?.tarballUrl || '').trim();
  const checksum = String(manifest?.sha256 || '').trim().toLowerCase();
  if (!/^[0-9A-Za-z][0-9A-Za-z._+-]*$/.test(version)) {
    throw new Error('CLI manifest has an invalid version');
  }
  if (!/^https?:\/\//.test(tarballUrl)) {
    throw new Error('CLI manifest has an invalid tarball URL');
  }
  if (!/^[a-f0-9]{64}$/.test(checksum)) {
    throw new Error('CLI manifest has an invalid SHA-256 checksum');
  }
  return { checksum, tarballUrl, version };
}

function unixLauncher() {
  return `#!/bin/sh
set -eu
release="$(cat "$HOME/.hgsdlc/cli/current-version")"
exec node "$HOME/.hgsdlc/cli/releases/$release/bin/hgsdlc.js" "$@"
`;
}

function windowsLauncher() {
  return `@ECHO off\r
set "HGSDLC_CLI_HOME=%USERPROFILE%\\.hgsdlc"\r
set /p HGSDLC_CLI_VERSION=<"%HGSDLC_CLI_HOME%\\cli\\current-version"\r
node "%HGSDLC_CLI_HOME%\\cli\\releases\\%HGSDLC_CLI_VERSION%\\bin\\hgsdlc.js" %*\r
`;
}

function writeLauncher() {
  fs.mkdirSync(cliBinDir(), { recursive: true });
  const launcher = cliLauncherPath();
  fs.writeFileSync(launcher, process.platform === 'win32' ? windowsLauncher() : unixLauncher(), {
    mode: process.platform === 'win32' ? 0o644 : 0o755,
  });
  if (process.platform !== 'win32') {
    fs.chmodSync(launcher, 0o755);
  }
}

function profileContent(profile = shellProfilePath()) {
  try {
    return fs.readFileSync(profile, 'utf8');
  } catch {
    return '';
  }
}

function ensureCliPathConfigured() {
  if (process.platform === 'win32') {
    const result = updateWindowsUserPath('add');
    if (result.includes('added')) {
      fs.writeFileSync(windowsPathOwnershipFile(), 'owned\n', { mode: 0o600 });
      console.log(`Added hgsdlc to user PATH: ${cliBinDir()}`);
    }
    return '';
  }
  const profile = shellProfilePath();
  const content = profileContent(profile);
  const hasActiveEntry = content.split(/\r?\n/).some((line) => line.trim() === PROFILE_LINE);
  if (managedProfileBlockPattern().test(content) || hasActiveEntry) {
    return profile;
  }
  const prefix = content && !content.endsWith('\n') ? '\n' : '';
  fs.appendFileSync(profile, `${prefix}${PROFILE_START}\n${PROFILE_LINE}\n${PROFILE_END}\n`);
  console.log(`Added hgsdlc to PATH in ${profile}`);
  return profile;
}

function removeCliPathConfiguration(profile) {
  if (process.platform === 'win32') {
    return;
  }
  const content = profileContent(profile);
  if (!managedProfileBlockPattern().test(content)) {
    return;
  }
  const updated = content.replace(managedProfileBlockPattern('g'), (_block, leadingNewline) => leadingNewline);
  fs.writeFileSync(profile, updated);
}

function removeCliPathConfigurations() {
  if (process.platform === 'win32') {
    if (!fs.existsSync(windowsPathOwnershipFile())) {
      return;
    }
    const result = updateWindowsUserPath('remove');
    if (result.includes('removed')) {
      console.log(`Removed hgsdlc from user PATH: ${cliBinDir()}`);
    }
    return;
  }
  for (const name of ['.zshrc', '.bashrc', '.bash_profile']) {
    removeCliPathConfiguration(path.join(homeDir(), name));
  }
}

function activateRelease(releaseId) {
  fs.mkdirSync(cliRoot(), { recursive: true });
  const temp = `${cliCurrentVersionFile()}.tmp.${process.pid}`;
  fs.writeFileSync(temp, `${releaseId}\n`, { mode: 0o600 });
  fs.renameSync(temp, cliCurrentVersionFile());
}

async function installCli(embeddedBaseUrl, providedManifest = null) {
  const baseUrl = distributionBaseUrl(embeddedBaseUrl);
  const manifest = requireManifest(providedManifest || await requestJson(`${baseUrl}/cli/manifest.json`));
  const archive = await requestBuffer(manifest.tarballUrl);
  if (sha256(archive) !== manifest.checksum) {
    throw new Error(`checksum mismatch for ${manifest.tarballUrl}`);
  }

  fs.mkdirSync(cliReleasesDir(), { recursive: true });
  const releaseId = `${manifest.version}-${manifest.checksum.slice(0, 12)}`;
  const releaseDir = path.join(cliReleasesDir(), releaseId);
  if (!fs.existsSync(releaseDir)) {
    const staging = fs.mkdtempSync(path.join(cliRoot(), '.install-'));
    try {
      extractTarGz(archive, staging);
      const packageDir = path.join(staging, 'package');
      const packageJsonPath = path.join(packageDir, 'package.json');
      const executable = path.join(packageDir, 'bin', 'hgsdlc.js');
      if (!fs.existsSync(packageJsonPath) || !fs.existsSync(executable)) {
        throw new Error('downloaded CLI archive is missing package.json or bin/hgsdlc.js');
      }
      const packageJson = JSON.parse(fs.readFileSync(packageJsonPath, 'utf8'));
      if (String(packageJson.version) !== manifest.version) {
        throw new Error(`downloaded CLI version ${packageJson.version || 'unknown'} does not match ${manifest.version}`);
      }
      fs.renameSync(packageDir, releaseDir);
    } finally {
      fs.rmSync(staging, { recursive: true, force: true });
    }
  }

  activateRelease(releaseId);
  writeLauncher();
  ensureCliPathConfigured();
  console.log(`hgsdlc CLI ${manifest.version} installed successfully to ${cliRoot()}`);
  return manifest.version;
}

function uninstallCli() {
  removeCliPathConfigurations();
  fs.rmSync(cliRoot(), { recursive: true, force: true });
  fs.rmSync(cliLauncherPath(), { force: true });
  try {
    fs.rmdirSync(cliBinDir());
  } catch {
    // Preserve the bin directory when it contains other files.
  }
  console.log('hgsdlc CLI uninstalled; configuration, logs, downloaded JARs, and managed agents were preserved');
}

module.exports = {
  installCli,
  uninstallCli,
};
