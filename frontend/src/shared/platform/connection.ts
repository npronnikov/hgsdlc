import { host } from '@shared/platform/host';

export const defaultServer = host.defaultServer ?? '';
const serverKey = 'hg.server:' + new URL('./', location.href).pathname;

// The empty value preserves the original relative API and session keys.
export function normalizeServer(input: string): string {
  const value = input.trim();
  if (!value) return '';
  if (!/^https?:\/\//i.test(value) || /[?#\\\s]/.test(value)) throw new Error('Invalid server URL');
  const url = new URL(value);
  const loopback = ['localhost', '127.0.0.1', '[::1]'].includes(url.hostname);
  if (url.username || url.password || (url.protocol !== 'https:' && !loopback)) {
    throw new Error('Invalid server URL');
  }
  return url.origin + url.pathname.replace(/\/+$/, '').replace(/\/api$/, '');
}

function readServer(): string {
  try {
    const saved = localStorage.getItem(serverKey);
    return saved ? normalizeServer(saved + '/api') : '';
  } catch {
    return '';
  }
}

// The website always uses its own API, regardless of legacy browser preferences.
export const server = defaultServer ? readServer() || defaultServer : '';
export const API_PREFIX = server ? server + '/api' : './api';
export const apiAddress = new URL(API_PREFIX, location.href).href;

export function sessionKey(key: string, target = server): string {
  return target ? key + ':' + target : key;
}

export const TOKEN_KEY = sessionKey('authToken');

export function switchServer(target: string): void {
  for (const endpoint of [server, target]) {
    localStorage.removeItem(sessionKey('authToken', endpoint));
    localStorage.removeItem(sessionKey('oidc.tokens', endpoint));
    sessionStorage.removeItem(sessionKey('oidc.config', endpoint));
    sessionStorage.removeItem(sessionKey('oidc.auth.request', endpoint));
  }
  if (target && target !== defaultServer) localStorage.setItem(serverKey, target);
  else localStorage.removeItem(serverKey);
  // Drop any OIDC callback parameters and the previous server's resource route.
  history.replaceState(null, '', location.pathname + '#/login');
  location.reload();
}
