'use strict';

const http = require('http');
const https = require('https');

const DEFAULT_TIMEOUT_MS = 30000;
const DEFAULT_MAX_BYTES = 512 * 1024 * 1024;
const DEFAULT_MAX_REDIRECTS = 5;

function requestBuffer(url, options = {}, state = {}) {
  const timeoutMs = options.timeoutMs ?? DEFAULT_TIMEOUT_MS;
  const maxBytes = options.maxBytes ?? DEFAULT_MAX_BYTES;
  const maxRedirects = options.maxRedirects ?? DEFAULT_MAX_REDIRECTS;
  const onProgress = typeof options.onProgress === 'function' ? options.onProgress : null;
  const redirects = state.redirects ?? 0;
  return new Promise((resolve, reject) => {
    let settled = false;
    const fail = (error) => {
      if (settled) {
        return;
      }
      settled = true;
      reject(error);
    };
    const succeed = (payload) => {
      if (settled) {
        return;
      }
      settled = true;
      resolve(payload);
    };
    const client = url.startsWith('https:') ? https : http;
    const request = client.get(url, (response) => {
      if ([301, 302, 307, 308].includes(response.statusCode || 0) && response.headers.location) {
        if (redirects >= maxRedirects) {
          response.resume();
          fail(new Error(`GET ${url} failed: too many redirects (limit ${maxRedirects})`));
          return;
        }
        requestBuffer(new URL(response.headers.location, url).toString(), options, { redirects: redirects + 1 })
          .then(succeed, fail);
        response.resume();
        return;
      }
      if (response.statusCode !== 200) {
        response.resume();
        fail(new Error(`GET ${url} failed with HTTP ${response.statusCode}`));
        return;
      }
      const chunks = [];
      let total = 0;
      const contentLength = Number(response.headers['content-length'] || 0);
      const totalBytes = Number.isFinite(contentLength) && contentLength > 0 ? contentLength : null;
      response.on('data', (chunk) => {
        total += chunk.length;
        if (total > maxBytes) {
          response.destroy();
          fail(new Error(`GET ${url} exceeded maximum response size of ${maxBytes} bytes`));
          return;
        }
        chunks.push(chunk);
        onProgress?.({ downloadedBytes: total, totalBytes, done: false });
      });
      response.on('end', () => {
        onProgress?.({ downloadedBytes: total, totalBytes, done: true });
        succeed(Buffer.concat(chunks));
      });
      response.on('error', fail);
    });
    request.setTimeout(timeoutMs, () => {
      request.destroy();
      fail(new Error(`GET ${url} timed out after ${timeoutMs}ms`));
    });
    request.on('error', fail);
  });
}

async function requestJson(url) {
  return JSON.parse((await requestBuffer(url)).toString('utf8'));
}

function requestOk(url, timeoutMs) {
  return new Promise((resolve) => {
    const client = url.startsWith('https:') ? https : http;
    const request = client.get(url, (response) => {
      const ok = response.statusCode === 200;
      response.resume();
      response.on('end', () => resolve(ok));
    });
    request.setTimeout(timeoutMs, () => {
      request.destroy();
      resolve(false);
    });
    request.on('error', () => resolve(false));
  });
}

module.exports = {
  requestBuffer,
  requestJson,
  requestOk,
};
