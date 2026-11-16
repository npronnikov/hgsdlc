import { webcrypto } from 'node:crypto';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  beginOidcLogin,
  buildEndSessionUrl,
  clearOidcSession,
  generateCodeChallenge,
  generateCodeVerifier,
  getAccessToken,
  getTokenExpiry,
  handleOidcCallback,
  isOidcCallback,
  isOidcRedirectInFlight,
  isOidcSession,
  logoutOidc,
  refreshOidcToken,
  tryRefreshOidcSession,
  _resetOidcRedirectInFlightForTests,
} from './oidc';

// jsdom не реализует SubtleCrypto — подставляем Node webcrypto (тот же API).
const fetchMock = vi.fn();

function jsonResponse(payload: unknown, status = 200): Response {
  return new Response(JSON.stringify(payload), { status, headers: { 'Content-Type': 'application/json' } });
}

function formBody(call: unknown[] | undefined): Record<string, string> {
  if (!call) return {};
  const init = call[1] as RequestInit;
  return Object.fromEntries(new URLSearchParams(String(init.body)));
}

function seedAuthRequest(overrides: Record<string, string> = {}): void {
  sessionStorage.setItem('oidc.auth.request', JSON.stringify({
    state: 'nonce.%2Fsettings',
    verifier: 'stored-verifier',
    issuer: 'http://kc.local/realms/hg',
    clientId: 'hgsdlc-frontend',
    redirectUri: 'http://localhost:3000/#/login/callback',
    ...overrides,
  }));
}

beforeEach(() => {
  vi.stubGlobal('crypto', webcrypto);
  vi.stubGlobal('fetch', fetchMock);
  fetchMock.mockReset();
  localStorage.clear();
  sessionStorage.clear();
  window.history.replaceState(null, '', 'http://localhost:3000/');
});

afterEach(() => {
  vi.unstubAllGlobals();
});

describe('PKCE primitives', () => {
  it('produces base64url code_verifier without padding, + and /', () => {
    const verifier = generateCodeVerifier();
    // 64 байта → 86 base64url-символов без набивки (RFC 7636 допускает 43–128).
    expect(verifier).toMatch(/^[A-Za-z0-9_-]{86}$/);
    expect(generateCodeVerifier()).not.toBe(verifier);
  });

  it('derives S256 code_challenge (RFC 7636 appendix B vector)', async () => {
    await expect(generateCodeChallenge('dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk'))
      .resolves.toBe('E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM');
  });
});

describe('isOidcCallback', () => {
  it('detects code+state in the search part (Keycloak inserts query before the fragment)', () => {
    window.history.replaceState(null, '', 'http://localhost:3000/?code=abc&state=xyz#/login/callback');
    expect(isOidcCallback()).toBe(true);
  });

  it('detects code+state inside the hash query (naive IdP appends after the fragment)', () => {
    window.history.replaceState(null, '', 'http://localhost:3000/#/login/callback?code=abc&state=xyz');
    expect(isOidcCallback()).toBe(true);
  });

  it('detects provider errors with state', () => {
    window.history.replaceState(null, '', 'http://localhost:3000/?error=access_denied&state=xyz#/login/callback');
    expect(isOidcCallback()).toBe(true);
  });

  it('ignores ordinary routes', () => {
    window.history.replaceState(null, '', 'http://localhost:3000/#/login');
    expect(isOidcCallback()).toBe(false);
  });
});

describe('handleOidcCallback', () => {
  it('exchanges the code with PKCE verifier, persists tokens and returns the route from state', async () => {
    seedAuthRequest();
    window.history.replaceState(null, '', 'http://localhost:3000/?code=auth-code&state=nonce.%252Fsettings#/login/callback');
    fetchMock.mockResolvedValueOnce(jsonResponse({ access_token: 'at1', refresh_token: 'rt1', id_token: 'it1', expires_in: 600 }));

    const result = await handleOidcCallback();

    expect(result).toEqual({ accessToken: 'at1', returnTo: '/settings' });
    expect(fetchMock).toHaveBeenCalledTimes(1);
    const [url] = fetchMock.mock.calls[0]!;
    expect(String(url)).toBe('http://kc.local/realms/hg/protocol/openid-connect/token');
    expect(formBody(fetchMock.mock.calls[0])).toEqual({
      grant_type: 'authorization_code',
      code: 'auth-code',
      redirect_uri: 'http://localhost:3000/#/login/callback',
      code_verifier: 'stored-verifier',
      client_id: 'hgsdlc-frontend',
    });
    // access_token ложится в общий слот Bearer + полная OIDC-сессия рядом
    expect(localStorage.getItem('authToken')).toBe('at1');
    expect(isOidcSession()).toBe(true);
    expect(getAccessToken()).toBe('at1');
    expect(getTokenExpiry()).toBeGreaterThan(Date.now() + 590_000);
    // одноразовый запрос и параметры кода вычищены
    expect(sessionStorage.getItem('oidc.auth.request')).toBeNull();
    expect(window.location.search).not.toContain('code=');
  });

  it('rejects a foreign state and does not call the token endpoint', async () => {
    seedAuthRequest({ state: 'expected' });
    window.history.replaceState(null, '', 'http://localhost:3000/?code=abc&state=tampered#/login/callback');

    await expect(handleOidcCallback()).rejects.toThrow(/state does not match/i);
    expect(fetchMock).not.toHaveBeenCalled();
    expect(sessionStorage.getItem('oidc.auth.request')).toBeNull();
    expect(localStorage.getItem('authToken')).toBeNull();
  });

  it('surfaces provider errors from the callback URL', async () => {
    seedAuthRequest();
    window.history.replaceState(null, '', 'http://localhost:3000/?error=access_denied&error_description=User+cancelled&state=nonce.%252Fsettings#/login/callback');

    await expect(handleOidcCallback()).rejects.toThrow(/access_denied.*User cancelled/);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it('shares a single exchange between concurrent callers (code is single-use)', async () => {
    seedAuthRequest();
    window.history.replaceState(null, '', 'http://localhost:3000/?code=abc&state=nonce.%252Fsettings#/login/callback');
    fetchMock.mockResolvedValue(jsonResponse({ access_token: 'at1', expires_in: 60 }));

    await Promise.all([handleOidcCallback(), handleOidcCallback()]);

    expect(fetchMock).toHaveBeenCalledTimes(1);
  });
});

describe('refresh', () => {
  beforeEach(async () => {
    seedAuthRequest();
    window.history.replaceState(null, '', 'http://localhost:3000/?code=abc&state=nonce.%252Fsettings#/login/callback');
    fetchMock.mockResolvedValueOnce(jsonResponse({ access_token: 'at1', refresh_token: 'rt1', id_token: 'it1', expires_in: 600 }));
    await handleOidcCallback();
    fetchMock.mockReset();
  });

  it('refreshes by refresh_token grant and updates storage', async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({ access_token: 'at2', refresh_token: 'rt2', expires_in: 300 }));

    await expect(tryRefreshOidcSession()).resolves.toBe('at2');

    expect(formBody(fetchMock.mock.calls[0])).toEqual({
      grant_type: 'refresh_token',
      refresh_token: 'rt1',
      client_id: 'hgsdlc-frontend',
    });
    expect(localStorage.getItem('authToken')).toBe('at2');
    expect(getTokenExpiry()).toBeGreaterThan(Date.now() + 290_000);
  });

  it('keeps the previous refresh_token when the provider does not rotate it', async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({ access_token: 'at2', expires_in: 300 }));

    await expect(tryRefreshOidcSession()).resolves.toBe('at2');

    const call = formBody(fetchMock.mock.calls[0]);
    expect(call.grant_type).toBe('refresh_token');
    // повторный refresh обязан пройти на старом refresh-токене
    fetchMock.mockReset();
    fetchMock.mockResolvedValueOnce(jsonResponse({ access_token: 'at3', expires_in: 300 }));
    await expect(tryRefreshOidcSession()).resolves.toBe('at3');
    expect(formBody(fetchMock.mock.calls[0]).refresh_token).toBe('rt1');
  });

  it('collapses concurrent 401s into a single refresh (single-flight)', async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({ access_token: 'at2', expires_in: 300 }));

    const [a, b, c] = await Promise.all([
      tryRefreshOidcSession(),
      tryRefreshOidcSession(),
      tryRefreshOidcSession(),
    ]);

    expect([a, b, c]).toEqual(['at2', 'at2', 'at2']);
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });

  it('drops the rejected session instead of returning null tokens forever', async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({ error: 'invalid_grant', error_description: 'Token is not active' }, 400));

    await expect(tryRefreshOidcSession()).resolves.toBeNull();

    expect(isOidcSession()).toBe(false);
    expect(localStorage.getItem('authToken')).toBeNull();
  });
});

describe('beginOidcLogin', () => {
  it('writes a PKCE auth request from the backend config (envelope, trailing slash normalized)', async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({ status: 'ok', data: { issuer: 'http://kc.local/realms/hg/', enabled: true, clientId: 'hgsdlc-frontend' } }));
    window.history.replaceState(null, '', 'http://localhost:3000/#/flows/abc');

    await beginOidcLogin();

    const request = JSON.parse(sessionStorage.getItem('oidc.auth.request') ?? '{}') as Record<string, string>;
    expect(request.issuer).toBe('http://kc.local/realms/hg');
    expect(request.clientId).toBe('hgsdlc-frontend');
    expect(request.redirectUri).toBe('http://localhost:3000/#/login/callback');
    expect(request.verifier).toMatch(/^[A-Za-z0-9_-]{86}$/);
    // state несёт маршрут возврата: nonce + encodeURIComponent('/flows/abc')
    expect(request.state).toMatch(/^[A-Za-z0-9_-]+\.%2Fflows%2Fabc$/);
  });

  it('refuses to start when OIDC is disabled', async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({ enabled: false }));

    await expect(beginOidcLogin()).rejects.toThrow(/not enabled/i);
    expect(sessionStorage.getItem('oidc.auth.request')).toBeNull();
  });
});

describe('logout and cleanup', () => {
  it('builds the Keycloak end-session URL with id_token_hint and post-logout redirect', () => {
    const url = buildEndSessionUrl('http://kc.local/realms/hg/', 'it1');
    expect(url).toContain('http://kc.local/realms/hg/protocol/openid-connect/logout?');
    expect(url).toContain('id_token_hint=it1');
    expect(url).toContain(`post_logout_redirect_uri=${encodeURIComponent('http://localhost:3000/#/login')}`);
    // без id_token подсказки нет — Keycloak покажет своё подтверждение выхода
    expect(buildEndSessionUrl('http://kc.local/realms/hg', null)).not.toContain('id_token_hint');
  });

  it('wipes the local session on logout', async () => {
    seedAuthRequest();
    window.history.replaceState(null, '', 'http://localhost:3000/?code=abc&state=nonce.%252Fsettings#/login/callback');
    fetchMock.mockResolvedValueOnce(jsonResponse({ access_token: 'at1', refresh_token: 'rt1', id_token: 'it1', expires_in: 600 }));
    await handleOidcCallback();
    expect(isOidcSession()).toBe(true);

    // jsdom не реализует навигацию: logoutOidc присвоит window.location.href
    // (no-op с "Not implemented" в консоли) — проверяем наблюдаемую часть.
    await logoutOidc();

    expect(isOidcSession()).toBe(false);
    expect(localStorage.getItem('authToken')).toBeNull();
  });

  it('clearOidcSession removes both storage slots', () => {
    localStorage.setItem('authToken', 'at');
    localStorage.setItem('oidc.tokens', '{}');

    clearOidcSession();

    expect(localStorage.getItem('authToken')).toBeNull();
    expect(localStorage.getItem('oidc.tokens')).toBeNull();
  });
});

describe('redirect in flight', () => {
  beforeEach(() => {
    _resetOidcRedirectInFlightForTests();
  });

  it('beginOidcLogin marks the full-page redirect as in flight', async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({ status: 'ok', data: { issuer: 'http://kc.local/realms/hg', enabled: true, clientId: 'hgsdlc-frontend' } }));

    await beginOidcLogin();

    // Назначенный location.href означает скорую выгрузку страницы: пока она
    // жива, новый redirect не должен перехватывать переход.
    expect(isOidcRedirectInFlight()).toBe(true);
  });

  it('logoutOidc marks the end_session redirect as in flight', async () => {
    localStorage.setItem('oidc.tokens', JSON.stringify({
      access_token: 'at',
      refresh_token: 'rt',
      id_token: 'it',
      expires_at: Date.now() + 600_000,
      issuer: 'http://kc.local/realms/hg',
      clientId: 'hgsdlc-frontend',
    }));

    await logoutOidc();

    expect(isOidcRedirectInFlight()).toBe(true);
  });
});

describe('refresh vs logout race', () => {
  beforeEach(() => {
    _resetOidcRedirectInFlightForTests();
  });

  it('does not resurrect a session cleared while the refresh request was in flight', async () => {
    localStorage.setItem('oidc.tokens', JSON.stringify({
      access_token: 'at1',
      refresh_token: 'rt1',
      id_token: 'it1',
      expires_at: Date.now() + 60_000,
      issuer: 'http://kc.local/realms/hg',
      clientId: 'hgsdlc-frontend',
    }));
    let release!: (response: Response) => void;
    fetchMock.mockImplementationOnce(() => new Promise<Response>((resolve) => { release = resolve; }));

    const pending = refreshOidcToken();
    // Logout пришёл, пока refresh был в полёте: сессия зачищена
    clearOidcSession();
    release(jsonResponse({ access_token: 'at2', refresh_token: 'rt2', expires_in: 300 }));

    // Новые токены не записаны поверх зачищенного хранилища
    await expect(pending).rejects.toMatchObject({ code: 'no_session' });
    expect(localStorage.getItem('oidc.tokens')).toBeNull();
    expect(localStorage.getItem('authToken')).toBeNull();
  });

  it('adopts the session rotated by a parallel tab instead of overwriting or logging out', async () => {
    localStorage.setItem('oidc.tokens', JSON.stringify({
      access_token: 'at1',
      refresh_token: 'rt1',
      id_token: 'it1',
      expires_at: Date.now() + 60_000,
      issuer: 'http://kc.local/realms/hg',
      clientId: 'hgsdlc-frontend',
    }));
    let release!: (response: Response) => void;
    fetchMock.mockImplementationOnce(() => new Promise<Response>((resolve) => { release = resolve; }));

    const pending = refreshOidcToken();
    // Параллельная вкладка отрефрешила первая и записала ротированный токен:
    // сессия жива — проигравший адоптирует её access_token, не затирает
    // хранилище и не устраивает логаут всем вкладкам
    localStorage.setItem('oidc.tokens', JSON.stringify({
      access_token: 'other-tab',
      refresh_token: 'rt-rotated-by-other-tab',
      id_token: null,
      expires_at: Date.now() + 300_000,
      issuer: 'http://kc.local/realms/hg',
      clientId: 'hgsdlc-frontend',
    }));
    release(jsonResponse({ access_token: 'at2', refresh_token: 'rt2', expires_in: 300 }));

    await expect(pending).resolves.toBe('other-tab');
    expect(JSON.parse(localStorage.getItem('oidc.tokens') ?? '{}').access_token).toBe('other-tab');
    expect(JSON.parse(localStorage.getItem('oidc.tokens') ?? '{}').refresh_token).toBe('rt-rotated-by-other-tab');
  });
});
