'use strict';

const fs = require('fs');
const path = require('path');
const { spawnSync } = require('child_process');
const { configHome, gigacodeInstallDir, shellProfilePath } = require('./paths');

function agentPrefix() {
  return path.join(configHome(), 'agents');
}

function agentBinDir() {
  return process.platform === 'win32' ? agentPrefix() : path.join(agentPrefix(), 'bin');
}

function pathKey(env) {
  return process.platform === 'win32'
    ? Object.keys(env).find(key => key.toLowerCase() === 'path') || 'Path'
    : 'PATH';
}

function withAgentPath(env = process.env) {
  const next = { ...env };
  const key = pathKey(next);
  const parts = (next[key] || '').split(path.delimiter).filter(Boolean);
  const normalize = value => process.platform === 'win32' ? value.toLowerCase().replace(/[\\/]+$/, '') : value;
  for (const dir of [agentBinDir(), gigacodeInstallDir()]) {
    if (fs.existsSync(dir) && !parts.some(part => normalize(part) === normalize(dir))) parts.push(dir);
  }
  next[key] = parts.join(path.delimiter);
  return next;
}

function findCommand(command, env = withAgentPath()) {
  const extensions = process.platform === 'win32' ? ['.exe', '.cmd', '.bat', ''] : [''];
  for (const dir of (env[pathKey(env)] || '').split(path.delimiter).filter(Boolean)) {
    for (const ext of extensions) {
      const candidate = path.join(dir.replace(/^"|"$/g, ''), command + ext);
      if (path.resolve(dir) === path.resolve(agentBinDir())) {
        // An existing managed entry (including a dangling symlink) must not be
        // mistaken for a missing package and overwritten by npm.
        try {
          fs.lstatSync(candidate);
          return candidate;
        } catch (error) {
          if (error.code !== 'ENOENT') throw error;
        }
      }
      try {
        if (!fs.statSync(candidate).isFile()) continue;
        fs.accessSync(candidate, process.platform === 'win32' ? fs.constants.F_OK : fs.constants.X_OK);
        return candidate;
      } catch {
        // Keep searching PATH, just as a shell would.
      }
    }
  }
  return null;
}

function runCommand(command, args, options = {}) {
  const env = options.env || withAgentPath();
  const spawnOptions = { encoding: 'utf8', timeout: 15000, ...options, env };
  if (process.platform === 'win32' && /\.(cmd|bat)$/i.test(command)) {
    // Pass paths/arguments as data, not as interpolated shell source.
    return spawnSync('powershell.exe', ['-NoProfile', '-NonInteractive', '-Command',
      '$ErrorActionPreference = "Stop"; $arguments = @(ConvertFrom-Json $env:HGSDLC_TOOL_ARGS); & $env:HGSDLC_TOOL_COMMAND @arguments; exit $LASTEXITCODE'], {
      ...spawnOptions,
      env: { ...env, HGSDLC_TOOL_COMMAND: command, HGSDLC_TOOL_ARGS: JSON.stringify(args) },
    });
  }
  return spawnSync(command, args, spawnOptions);
}

function probeCommand(name) {
  const executable = findCommand(name);
  if (!executable) return null;
  const result = runCommand(executable, ['--version']);
  const version = `${result.stdout || ''}\n${result.stderr || ''}`.match(/\b\d+\.\d+(?:\.\d+)?(?:[-+][\w.-]+)?\b/)?.[0];
  if (result.status !== 0 || !version) {
    throw new Error(`${name} at ${executable} failed --version. Repair the existing installation and retry; it was not replaced.`);
  }
  return { executable, version };
}

function ensureAgentPath() {
  if (process.platform === 'win32') {
    const result = runCommand('powershell.exe', ['-NoProfile', '-NonInteractive', '-Command', `
$ErrorActionPreference = 'Stop'
$bin = $env:HGSDLC_AGENT_BIN
$current = [Environment]::GetEnvironmentVariable('Path', 'User')
$parts = @($current -split ';' | Where-Object { -not [string]::IsNullOrWhiteSpace($_) })
if (-not ($parts | Where-Object { $_.Trim().TrimEnd('\\', '/') -ieq $bin.TrimEnd('\\', '/') })) {
  [Environment]::SetEnvironmentVariable('Path', ((@($parts) + $bin) -join ';'), 'User')
}
`], { env: { ...process.env, HGSDLC_AGENT_BIN: agentBinDir() } });
    if (result.status !== 0) throw new Error('Agent installed, but updating user PATH failed. Add ' + agentBinDir() + ' to PATH manually.');
    console.log('Open a new terminal to use the installed agent commands.');
  } else {
    const profile = shellProfilePath();
    const line = 'export PATH="$PATH:$HOME/.hgsdlc/agents/bin"';
    const content = fs.existsSync(profile) ? fs.readFileSync(profile, 'utf8') : '';
    if (!content.split(/\r?\n/).some(value => value.trim() === line)) {
      fs.appendFileSync(profile, `${content && !content.endsWith('\n') ? '\n' : ''}# hgsdlc coding agents\n${line}\n`);
    }
    console.log(`Open a new terminal or source ${profile} to use the installed agent commands.`);
  }
}

module.exports = { agentPrefix, agentBinDir, withAgentPath, findCommand, runCommand, probeCommand, ensureAgentPath };
