'use strict';

const crypto = require('crypto');
const fs = require('fs');
const path = require('path');
const zlib = require('zlib');

const { APP_ARTIFACT_ID, artifactBaseUrl } = require('./urls');
const { jarCacheDir } = require('./paths');
const { requestBuffer } = require('./net');

const MANIFEST_PATH = 'META-INF/MANIFEST.MF';
const SPRING_BOOT_LAUNCHER = 'org/springframework/boot/loader/launch/JarLauncher.class';
const CHECKSUM_MAX_BYTES = 1024 * 1024;
const JAR_MAX_BYTES = 512 * 1024 * 1024;

function sha256(buffer) {
  return crypto.createHash('sha256').update(buffer).digest('hex');
}

function formatBytes(bytes) {
  const value = Number(bytes || 0);
  if (value < 1024) {
    return `${value} B`;
  }
  if (value < 1024 * 1024) {
    return `${(value / 1024).toFixed(1)} KB`;
  }
  return `${(value / 1024 / 1024).toFixed(1)} MB`;
}

function createDownloadProgressReporter(version) {
  let lastPrintedAt = 0;
  let printedInline = false;
  let completed = false;
  return ({ downloadedBytes, totalBytes, done }) => {
    if (completed) {
      return;
    }
    const now = Date.now();
    const complete = Boolean(done || (totalBytes && downloadedBytes >= totalBytes));
    if (!complete && now - lastPrintedAt < 500) {
      return;
    }
    lastPrintedAt = now;

    const suffix = totalBytes
      ? `${formatBytes(downloadedBytes)} / ${formatBytes(totalBytes)} (${Math.floor((downloadedBytes / totalBytes) * 100)}%)`
      : formatBytes(downloadedBytes);

    if (!complete && process.stdout.isTTY) {
      process.stdout.write(`\rDownloading ${APP_ARTIFACT_ID} ${version}: ${suffix}`);
      printedInline = true;
      return;
    }
    if (process.stdout.isTTY && printedInline) {
      process.stdout.write('\r\x1b[K');
      printedInline = false;
    }
    if (complete) {
      completed = true;
      console.log(`Downloaded ${APP_ARTIFACT_ID} ${version}: ${suffix}`);
      return;
    }
    console.log(`Downloading ${APP_ARTIFACT_ID} ${version}: ${suffix}`);
  };
}

function jarVersion(jarPath) {
  return jarManifestVersion(jarPath);
}

function findEndOfCentralDirectory(buffer) {
  const minOffset = Math.max(0, buffer.length - 22 - 0xffff);
  for (let offset = buffer.length - 22; offset >= minOffset; offset -= 1) {
    if (buffer.readUInt32LE(offset) === 0x06054b50) {
      return offset;
    }
  }
  return -1;
}

function readZipEntries(jarPath) {
  const buffer = fs.readFileSync(jarPath);
  const eocd = findEndOfCentralDirectory(buffer);
  if (eocd < 0) {
    throw new Error('missing ZIP central directory');
  }
  const entries = new Map();
  const count = buffer.readUInt16LE(eocd + 10);
  let offset = buffer.readUInt32LE(eocd + 16);

  for (let i = 0; i < count; i += 1) {
    if (buffer.readUInt32LE(offset) !== 0x02014b50) {
      throw new Error('invalid ZIP central directory');
    }
    const method = buffer.readUInt16LE(offset + 10);
    const compressedSize = buffer.readUInt32LE(offset + 20);
    const nameLength = buffer.readUInt16LE(offset + 28);
    const extraLength = buffer.readUInt16LE(offset + 30);
    const commentLength = buffer.readUInt16LE(offset + 32);
    const localHeaderOffset = buffer.readUInt32LE(offset + 42);
    const name = buffer.slice(offset + 46, offset + 46 + nameLength).toString('utf8');
    entries.set(name, { method, compressedSize, localHeaderOffset });
    offset += 46 + nameLength + extraLength + commentLength;
  }
  return { buffer, entries };
}

function readZipEntry(jarPath, entryName) {
  const { buffer, entries } = readZipEntries(jarPath);
  const entry = entries.get(entryName);
  if (!entry) {
    return null;
  }
  const offset = entry.localHeaderOffset;
  if (buffer.readUInt32LE(offset) !== 0x04034b50) {
    throw new Error('invalid ZIP local header');
  }
  const nameLength = buffer.readUInt16LE(offset + 26);
  const extraLength = buffer.readUInt16LE(offset + 28);
  const dataStart = offset + 30 + nameLength + extraLength;
  const compressed = buffer.slice(dataStart, dataStart + entry.compressedSize);
  if (entry.method === 0) {
    return compressed;
  }
  if (entry.method === 8) {
    return zlib.inflateRawSync(compressed);
  }
  throw new Error(`unsupported ZIP compression method ${entry.method}`);
}

function manifestAttributes(payload) {
  const attrs = {};
  const lines = payload.toString('utf8').replace(/\r\n/g, '\n').split('\n');
  const logicalLines = [];
  let current = '';
  for (const line of lines) {
    if (line.startsWith(' ')) {
      current += line.slice(1);
      continue;
    }
    if (current) {
      logicalLines.push(current);
    }
    current = line;
  }
  if (current) {
    logicalLines.push(current);
  }
  for (const line of logicalLines) {
    const index = line.indexOf(':');
    if (index < 0) {
      continue;
    }
    attrs[line.slice(0, index).trim()] = line.slice(index + 1).trim();
  }
  return attrs;
}

function jarManifestVersion(jarPath) {
  try {
    const manifest = readZipEntry(jarPath, MANIFEST_PATH);
    if (!manifest) {
      return '';
    }
    return manifestAttributes(manifest)['Implementation-Version'] || '';
  } catch {
    return '';
  }
}

function isValidJar(jarPath, expectedVersion = '') {
  if (!fs.existsSync(jarPath)) {
    return false;
  }
  try {
    const { entries } = readZipEntries(jarPath);
    const manifest = readZipEntry(jarPath, MANIFEST_PATH);
    if (!manifest) {
      return false;
    }
    const attrs = manifestAttributes(manifest);
    const version = attrs['Implementation-Version'] || '';
    if (!version || (expectedVersion && version !== expectedVersion)) {
      return false;
    }
    return attrs['Implementation-Title'] === APP_ARTIFACT_ID
      && attrs['Main-Class'] === 'org.springframework.boot.loader.launch.JarLauncher'
      && String(attrs['Spring-Boot-Classes'] || '').startsWith('BOOT-INF/classes')
      && entries.has(SPRING_BOOT_LAUNCHER);
  } catch {
    return false;
  }
}

function checksumFile(jarPath) {
  return `${jarPath}.sha256`;
}

function parseChecksum(payload) {
  const match = String(payload || '').match(/[a-fA-F0-9]{64}/);
  return match ? match[0].toLowerCase() : '';
}

function hasMatchingChecksum(jarPath) {
  try {
    const expected = parseChecksum(fs.readFileSync(checksumFile(jarPath), 'utf8'));
    return Boolean(expected) && sha256(fs.readFileSync(jarPath)) === expected;
  } catch {
    return false;
  }
}

function isTrustedCachedJar(jarPath, expectedVersion = '') {
  return isValidJar(jarPath, expectedVersion) && hasMatchingChecksum(jarPath);
}

function warnCorruptJar(jarPath) {
  console.error(`Ignoring corrupt or untrusted cached ${APP_ARTIFACT_ID} at ${jarPath}`);
}

function compareVersions(a, b) {
  return String(a).localeCompare(String(b), undefined, { numeric: true, sensitivity: 'base' });
}

function latestLocalJar() {
  const dir = jarCacheDir();
  if (!fs.existsSync(dir)) {
    return null;
  }
  let latest = null;
  for (const name of fs.readdirSync(dir).sort()) {
    if (!name.endsWith('.jar') || name.endsWith('-plain.jar')) {
      continue;
    }
    const candidate = path.join(dir, name);
    const version = jarManifestVersion(candidate);
    if (!version || !isTrustedCachedJar(candidate, version)) {
      warnCorruptJar(candidate);
      continue;
    }
    if (!latest || compareVersions(version, latest.version) > 0) {
      latest = { jar: candidate, version };
    }
  }
  return latest;
}

async function fetchLatestRemoteVersion(embeddedBaseUrl, timeoutMs) {
  const metadataUrl = `${artifactBaseUrl(embeddedBaseUrl)}/maven-metadata.xml`;
  let metadata;
  try {
    metadata = (await requestBuffer(metadataUrl, { maxBytes: CHECKSUM_MAX_BYTES, timeoutMs })).toString('utf8');
  } catch (error) {
    if (String(error.message || '').includes('HTTP 404')) {
      throw new Error(`no ${APP_ARTIFACT_ID} JAR found on distribution server (HTTP 404)`);
    }
    throw error;
  }
  const release = metadata.match(/<release>([^<]+)<\/release>/);
  const latest = metadata.match(/<latest>([^<]+)<\/latest>/);
  const version = (release?.[1] || latest?.[1] || '').trim();
  if (!/^[0-9A-Za-z][0-9A-Za-z._+-]*$/.test(version)) {
    throw new Error('Nexus metadata does not contain a valid release/latest version');
  }
  return version;
}

async function fetchBackendJarChecksum(jarUrl) {
  const checksum = parseChecksum(await requestBuffer(`${jarUrl}.sha256`, { maxBytes: CHECKSUM_MAX_BYTES }));
  if (!checksum) {
    throw new Error(`backend JAR checksum is missing for ${jarUrl}`);
  }
  return checksum;
}

async function downloadBackendJar(embeddedBaseUrl, version) {
  fs.mkdirSync(jarCacheDir(), { recursive: true });
  const target = path.join(jarCacheDir(), `${APP_ARTIFACT_ID}-${version}.jar`);
  const jarUrl = `${artifactBaseUrl(embeddedBaseUrl)}/${version}/${APP_ARTIFACT_ID}-${version}.jar`;
  console.log(`Downloading ${APP_ARTIFACT_ID} ${version}`);
  const expectedChecksum = await fetchBackendJarChecksum(jarUrl);
  const payload = await requestBuffer(jarUrl, {
    maxBytes: JAR_MAX_BYTES,
    onProgress: createDownloadProgressReporter(version),
  });
  const actualChecksum = sha256(payload);
  if (actualChecksum !== expectedChecksum) {
    throw new Error(`checksum mismatch for ${jarUrl}`);
  }
  const temp = `${target}.tmp.${process.pid}`;
  fs.writeFileSync(temp, payload);
  if (!isValidJar(temp, version)) {
    fs.rmSync(temp, { force: true });
    throw new Error(`downloaded backend JAR from ${jarUrl} is not a valid JAR`);
  }
  fs.renameSync(temp, target);
  fs.writeFileSync(checksumFile(target), `${expectedChecksum}\n`, { mode: 0o600 });
  return target;
}

async function resolveBackendJar(embeddedBaseUrl, appVersion, options = {}) {
  let localJar = '';
  let localVersion = '';
  let remoteVersion = '';
  let shouldDownload = false;

  if (appVersion === 'latest') {
    localJar = latestLocalJar();
    localVersion = localJar ? localJar.version : '';
    try {
      remoteVersion = await fetchLatestRemoteVersion(embeddedBaseUrl, options.metadataTimeoutMs);
    } catch (error) {
      if (!localJar) {
        throw new Error(`Не удалось проверить удалённую версию: ${error.message}. `
          + 'Пригодная локальная версия отсутствует. Проверьте подключение к серверу дистрибуции '
          + 'и повторите hgsdlc run.');
      }
      console.error(`Не удалось проверить обновления: ${error.message}. `
        + `Будет использована локальная версия ${localVersion}.`);
    }
    if (remoteVersion) {
      shouldDownload = !localVersion;
      if (localVersion && compareVersions(remoteVersion, localVersion) > 0) {
        shouldDownload = await options.confirmUpdate?.({ localVersion, remoteVersion }) === true;
      }
    }
  } else {
    remoteVersion = appVersion;
    localJar = path.join(jarCacheDir(), `${APP_ARTIFACT_ID}-${appVersion}.jar`);
    if (fs.existsSync(localJar)) {
      if (isTrustedCachedJar(localJar, appVersion)) {
        localVersion = appVersion;
      } else {
        warnCorruptJar(localJar);
        localJar = '';
        shouldDownload = true;
      }
    } else {
      localJar = '';
      shouldDownload = true;
    }
  }

  if (shouldDownload) {
    try {
      return {
        jar: await downloadBackendJar(embeddedBaseUrl, remoteVersion),
        localVersion,
        remoteVersion,
      };
    } catch (error) {
      const cacheMessage = localVersion
        ? `Локальная версия ${localVersion} сохранена.`
        : `Пригодная локальная версия ${remoteVersion} отсутствует.`;
      throw new Error(`Не удалось скачать или проверить версию ${remoteVersion}: ${error.message}. `
        + `${cacheMessage} Проверьте подключение и артефакт на сервере дистрибуции и повторите запуск.`);
    }
  }
  const localJarPath = typeof localJar === 'string' ? localJar : localJar?.jar;
  if (!localJarPath) {
    throw new Error(`no local backend JAR found in ${jarCacheDir()} and Nexus has no newer version`);
  }
  console.log(`Using local ${APP_ARTIFACT_ID} ${localVersion}`);
  return { jar: localJarPath, localVersion, remoteVersion };
}

module.exports = {
  compareVersions,
  isValidJar,
  resolveBackendJar,
  sha256,
};
