'use strict';

const fs = require('fs');
const path = require('path');
const zlib = require('zlib');

function parseTarString(buffer) {
  const zero = buffer.indexOf(0);
  return buffer.slice(0, zero === -1 ? buffer.length : zero).toString('utf8');
}

function parseTarNumber(buffer) {
  const value = parseTarString(buffer).trim();
  return value ? parseInt(value, 8) : 0;
}

function safeOutputPath(destination, entryName) {
  const normalized = path.normalize(entryName).replace(/^(\.\.[/\\])+/, '');
  const output = path.resolve(destination, normalized);
  const root = path.resolve(destination);
  if (output !== root && !output.startsWith(`${root}${path.sep}`)) {
    throw new Error(`archive entry escapes destination: ${entryName}`);
  }
  return output;
}

function extractTarGz(buffer, destination) {
  const tar = zlib.gunzipSync(buffer);
  let offset = 0;
  while (offset + 512 <= tar.length) {
    const header = tar.slice(offset, offset + 512);
    if (header.every((byte) => byte === 0)) {
      break;
    }
    const name = parseTarString(header.slice(0, 100));
    const prefix = parseTarString(header.slice(345, 500));
    const entryName = prefix ? `${prefix}/${name}` : name;
    const mode = parseTarNumber(header.slice(100, 108)) || 0o644;
    const size = parseTarNumber(header.slice(124, 136));
    const type = parseTarString(header.slice(156, 157)) || '0';
    offset += 512;
    const content = tar.slice(offset, offset + size);
    offset += Math.ceil(size / 512) * 512;

    if (!entryName) {
      continue;
    }
    const output = safeOutputPath(destination, entryName);
    if (type === '5') {
      fs.mkdirSync(output, { recursive: true });
      continue;
    }
    if (type !== '0' && type !== '') {
      continue;
    }
    fs.mkdirSync(path.dirname(output), { recursive: true });
    fs.writeFileSync(output, content, { mode });
    if (process.platform !== 'win32') {
      fs.chmodSync(output, mode);
    }
  }
}

module.exports = {
  extractTarGz,
};
