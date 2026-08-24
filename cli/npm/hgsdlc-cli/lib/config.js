'use strict';

const fs = require('fs');

const { configFile, configHome } = require('./paths');

function shellQuote(value) {
  return `'${String(value).replace(/'/g, "'\\''")}'`;
}

function shellUnquote(value) {
  if (value.startsWith("'") && value.endsWith("'")) {
    return value.slice(1, -1).replace(/'\\''/g, "'");
  }
  return value;
}

function readConfig() {
  const file = configFile();
  if (!fs.existsSync(file)) {
    return {};
  }
  const config = {};
  for (const line of fs.readFileSync(file, 'utf8').split(/\r?\n/)) {
    const match = line.match(/^([A-Z_]+)=(.*)$/);
    if (match) {
      config[match[1]] = shellUnquote(match[2]);
    }
  }
  return config;
}

function writeConfig(config) {
  fs.mkdirSync(configHome(), { recursive: true });
  fs.writeFileSync(configFile(), [
    `DB_URL=${shellQuote(config.DB_URL)}`,
    `DB_USERNAME=${shellQuote(config.DB_USERNAME)}`,
    `DB_PASSWORD=${shellQuote(config.DB_PASSWORD || '')}`,
    '',
  ].join('\n'), { mode: 0o600 });
}

function hasPostgresConfig(config) {
  return Boolean(config.DB_URL && config.DB_USERNAME);
}

module.exports = {
  hasPostgresConfig,
  readConfig,
  writeConfig,
};
