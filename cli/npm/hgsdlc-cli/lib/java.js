'use strict';

const { spawnSync } = require('child_process');

const { die } = require('./output');

function javaMajorVersion() {
  const result = spawnSync('java', ['-version'], { encoding: 'utf8' });
  const output = `${result.stderr || ''}${result.stdout || ''}`;
  const legacy = output.match(/"1\.(\d+)/);
  if (legacy) {
    return Number(legacy[1]);
  }
  const modern = output.match(/"(\d+)/);
  return modern ? Number(modern[1]) : 0;
}

function requireJava() {
  const result = spawnSync('java', ['-version'], { encoding: 'utf8' });
  if (result.error) {
    die('Java 21+ is required, but java was not found on PATH');
  }
  const major = javaMajorVersion();
  if (!Number.isFinite(major) || major < 21) {
    die(`Java 21+ is required, found major version ${major || 0}`);
  }
}

module.exports = {
  javaMajorVersion,
  requireJava,
};
