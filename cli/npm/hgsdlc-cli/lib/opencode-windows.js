'use strict';

const fs = require('fs');
const os = require('os');
const path = require('path');
const { requestBuffer } = require('./net');
const { agentBinDir, runCommand } = require('./agent-tools');

async function installOpenCodeWindows() {
  if (process.platform !== 'win32' || !['x64', 'arm64'].includes(process.arch)) {
    throw new Error('OpenCode Windows installation requires Windows x64 or arm64.');
  }
  const url = `https://opencode.ai/update/api/latest/cli/opencode/opencode-windows-${process.arch}.zip`;
  const staging = fs.mkdtempSync(path.join(os.tmpdir(), 'hgsdlc-opencode-'));
  try {
    console.log(`Downloading OpenCode from ${url}`);
    const archive = path.join(staging, 'opencode.zip');
    const executable = path.join(staging, 'opencode.exe');
    fs.writeFileSync(archive, await requestBuffer(url, { timeoutMs: 120000 }));
    // Extract only the named executable to a fixed path, never archive paths.
    const extract = runCommand('powershell.exe', ['-NoProfile', '-NonInteractive', '-Command', `
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [IO.Compression.ZipFile]::OpenRead($env:HGSDLC_OPENCODE_ZIP)
try {
  $entries = @($zip.Entries | Where-Object { $_.Name -eq 'opencode.exe' })
  if ($entries.Count -ne 1) { throw 'Expected one opencode.exe in the archive' }
  [IO.Compression.ZipFileExtensions]::ExtractToFile($entries[0], $env:HGSDLC_OPENCODE_EXE)
} finally { $zip.Dispose() }
`], {
      timeout: 120000,
      env: { ...process.env, HGSDLC_OPENCODE_ZIP: archive, HGSDLC_OPENCODE_EXE: executable },
    });
    if (extract.status !== 0) throw new Error('OpenCode archive extraction failed. Check PowerShell and retry setup.');
    const check = runCommand(executable, ['--version']);
    if (check.status !== 0 || !/\b\d+\.\d+\.\d+\b/.test(check.stdout || check.stderr || '')) {
      throw new Error('Downloaded OpenCode failed --version; it was not installed.');
    }
    fs.mkdirSync(agentBinDir(), { recursive: true });
    fs.copyFileSync(executable, path.join(agentBinDir(), 'opencode.exe'), fs.constants.COPYFILE_EXCL);
  } finally {
    fs.rmSync(staging, { recursive: true, force: true });
  }
}

module.exports = { installOpenCodeWindows };
