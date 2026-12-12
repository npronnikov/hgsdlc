import { afterEach, describe, expect, it, vi } from 'vitest';
import { API_PREFIX, normalizeServer, sessionKey } from './connection';
import { checkServer } from './useConnection';

afterEach(() => { vi.unstubAllGlobals(); });

describe('desktop connections', () => {
  it('keeps the original relative API and isolates custom session keys', () => {
    expect(API_PREFIX).toBe('./api');
    expect(sessionKey('authToken')).toBe('authToken');
    for (const key of ['authToken', 'oidc.tokens', 'oidc.auth.request', 'oidc.config']) {
      expect(sessionKey(key, 'https://one')).not.toBe(sessionKey(key, 'https://two'));
      expect(sessionKey(key, 'https://one')).not.toBe(key);
    }
  });

  it.each([
    ['', ''],
    ['http://localhost:8080/', 'http://localhost:8080'],
    ['http://127.0.0.1:9080/api', 'http://127.0.0.1:9080'],
    ['http://[::1]/', 'http://[::1]'],
    [' https://EXAMPLE.org/platform/api/ ', 'https://example.org/platform'],
  ])('accepts %s', (value, result) => {
    expect(normalizeServer(value)).toBe(result);
  });

  it.each(['http://remote', '//host', 'javascript:alert(1)', 'http://localhost.bad',
    'https://name:pass@host', 'https://host?key=bad', 'https://host/#/login', 'https://host/a b'])(
    'rejects %s', value => expect(() => normalizeServer(value)).toThrow(),
  );

  it('probes only the public config and rejects unrelated servers', async () => {
    const fetch = vi.fn().mockResolvedValueOnce(Response.json({ status: 'ok', data: { enabled: false } }))
      .mockResolvedValueOnce(Response.json({ status: 'ok' }));
    vi.stubGlobal('fetch', fetch);
    await checkServer('https://cloud/app');
    expect(fetch).toHaveBeenCalledWith('https://cloud/app/api/auth/config', expect.objectContaining({
      credentials: 'omit', redirect: 'error', headers: { Accept: 'application/json', 'Content-Type': 'application/json' },
    }));
    await expect(checkServer('https://wrong')).rejects.toThrow();
  });
});
