'use strict';

const os = require('os');
const path = require('path');

function homeDir() {
  return process.env.HOME || os.homedir();
}

function configHome() {
  return path.join(homeDir(), '.hgsdlc');
}

function cliBinDir() {
  return path.join(configHome(), 'bin');
}

function cliLauncherPath() {
  return path.join(cliBinDir(), process.platform === 'win32' ? 'hgsdlc.cmd' : 'hgsdlc');
}

function cliRoot() {
  return path.join(configHome(), 'cli');
}

function cliReleasesDir() {
  return path.join(cliRoot(), 'releases');
}

function cliCurrentVersionFile() {
  return path.join(cliRoot(), 'current-version');
}

function configFile() {
  return path.join(configHome(), 'config.env');
}

function jarCacheDir() {
  return path.join(configHome(), 'jars');
}

function pidFile() {
  return path.join(configHome(), 'hgsdlc.pid');
}

function logFile() {
  return path.join(configHome(), 'logs', 'app.log');
}

function gigacodeRoot() {
  return path.dirname(gigacodeInstallDir());
}

function gigacodeInstallDir() {
  return path.join(homeDir(), '.gigacode', 'bin');
}

function gigacodeExecutablePath() {
  return path.join(gigacodeInstallDir(), 'gigacode');
}

function windowsGigacodeCmdPath() {
  return path.join(gigacodeInstallDir(), 'gigacode.cmd');
}

function windowsGigacodePsPath() {
  return path.join(gigacodeInstallDir(), 'gigacode.ps1');
}

function gigacodeCliPath() {
  return path.join(gigacodeInstallDir(), 'cli.js');
}

function shellProfilePath() {
  const shell = path.basename(process.env.SHELL || '');
  if (shell === 'zsh') {
    return path.join(homeDir(), '.zshrc');
  }
  if (shell === 'bash' && process.platform === 'darwin') {
    return path.join(homeDir(), '.bash_profile');
  }
  return path.join(homeDir(), '.bashrc');
}

module.exports = {
  cliBinDir,
  cliCurrentVersionFile,
  cliLauncherPath,
  cliReleasesDir,
  cliRoot,
  configFile,
  configHome,
  gigacodeCliPath,
  gigacodeExecutablePath,
  gigacodeInstallDir,
  gigacodeRoot,
  homeDir,
  jarCacheDir,
  logFile,
  pidFile,
  shellProfilePath,
  windowsGigacodeCmdPath,
  windowsGigacodePsPath,
};
