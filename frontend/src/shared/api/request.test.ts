import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiRequestError, apiRequest, apiRequestBlob, streamAssistantChat, UNAUTHORIZED_EVENT } from './request';

/**
 * Контракт OIDC-refresh в transport-слое: 401 при живой OIDC-сессии →
 * один refresh → один retry с новым Bearer; неудача → прежнее поведение
 * (UNAUTHORIZED_EVENT + очистка authToken). Локальный режим (без oidc.tokens)
 * на refresh не рассчитывает вовсе.
 */
const fetchMock = vi.fn();

const TOKEN_ENDPOINT = 'http://kc.local/realms/hg/protocol/openid-connect/token';

function seedOidcSession(overrides: Record<string, unknown> = {}): void {
  localStorage.setItem('authToken', 'stale-access');
  localStorage.setItem('oidc.tokens', JSON.stringify({
    access_token: 'stale-access',
    refresh_token: 'rt1',
    id_token: 'it1',
    expires_at: Date.now() + 60_000,
    issuer: 'http://kc.local/realms/hg',
    clientId: 'hgsdlc-frontend',
    ...overrides,
  }));
}

function apiResponse(status: number, body?: string): Response {
  return new Response(body ?? '', {
    status,
    headers: status === 204 || body === undefined ? {} : { 'Content-Type': 'application/json' },
  });
}

function tokenResponse(): Response {
  return new Response(
    JSON.stringify({ access_token: 'fresh-access', refresh_token: 'rt2', expires_in: 600 }),
    { status: 200, headers: { 'Content-Type': 'application/json' } },
  );
}

function bearerOf(call: unknown[]): string | undefined {
  const init = call[1] as RequestInit;
  return (init.headers as Record<string, string>).Authorization;
}

beforeEach(() => {
  vi.stubGlobal('fetch', fetchMock);
  fetchMock.mockReset();
  localStorage.clear();
  sessionStorage.clear();
});

afterEach(() => {
  vi.unstubAllGlobals();
});

describe('apiRequest OIDC refresh-retry', () => {
  it.each([401, 403, 404, 410])('retains status %i even without a standard error envelope', async status => {
    for (const body of [undefined, '{}', '']) {
      fetchMock.mockResolvedValueOnce(apiResponse(status, body));
      await expect(apiRequest('/runs/r')).rejects.toMatchObject({ status });
      fetchMock.mockResolvedValueOnce(apiResponse(status, body));
      await expect(streamAssistantChat({ url: './api/assistant/stream', body: {}, signal: new AbortController().signal,
        onEvent: vi.fn() })).rejects.toMatchObject({ status });
    }
  });

  it('ignores a 401 from a cancelled request without signing the user out', async () => {
    localStorage.setItem('authToken', 'local-session-token');
    const controller = new AbortController();
    const unauthorized = vi.fn();
    window.addEventListener(UNAUTHORIZED_EVENT, unauthorized);
    try {
      fetchMock.mockImplementationOnce(async () => {
        controller.abort();
        return apiResponse(401);
      });
      await expect(apiRequest('/things', { signal: controller.signal })).rejects.toHaveProperty('name', 'AbortError');
      expect(unauthorized).not.toHaveBeenCalled();
      expect(localStorage.getItem('authToken')).toBe('local-session-token');
    } finally {
      window.removeEventListener(UNAUTHORIZED_EVENT, unauthorized);
    }
  });

  it('refreshes the session once on 401 and retries with the new Bearer', async () => {
    seedOidcSession();
    fetchMock
      .mockResolvedValueOnce(apiResponse(401))                       // api: устаревший токен
      .mockResolvedValueOnce(tokenResponse())                        // kc: refresh grant
      .mockResolvedValueOnce(apiResponse(200, JSON.stringify({ status: 'ok', data: { hello: 'world' } })));

    await expect(apiRequest<{ hello: string }>('/things')).resolves.toEqual({ hello: 'world' });

    const calls = fetchMock.mock.calls;
    expect(calls).toHaveLength(3);
    expect(String(calls[0]![0])).toBe('./api/things');
    expect(bearerOf(calls[0]!)).toBe('Bearer stale-access');
    // обмен на token-endpoint: grant_type=refresh_token, client_id, старый refresh
    const tokenBody = Object.fromEntries(new URLSearchParams(String((calls[1]![1] as RequestInit).body)));
    expect(String(calls[1]![0])).toBe(TOKEN_ENDPOINT);
    expect(tokenBody).toEqual({ grant_type: 'refresh_token', refresh_token: 'rt1', client_id: 'hgsdlc-frontend' });
    // retry пошёл с обновлённым Bearer и обновлённый токен лёг в хранилище
    expect(bearerOf(calls[2]!)).toBe('Bearer fresh-access');
    expect(localStorage.getItem('authToken')).toBe('fresh-access');
  });

  it('does not retry more than once and falls back to the unauthorized event', async () => {
    seedOidcSession();
    const unauthorized = vi.fn();
    window.addEventListener(UNAUTHORIZED_EVENT, unauthorized);
    fetchMock
      .mockResolvedValueOnce(apiResponse(401))
      .mockResolvedValueOnce(tokenResponse())
      .mockResolvedValueOnce(apiResponse(401)); // retry снова 401 — сессии конец

    await expect(apiRequest('/things')).rejects.toThrow(/^401/);

    expect(fetchMock).toHaveBeenCalledTimes(3);
    expect(unauthorized).toHaveBeenCalledTimes(1);
    expect(localStorage.getItem('authToken')).toBeNull();
    window.removeEventListener(UNAUTHORIZED_EVENT, unauthorized);
  });

  it('clears the dead OIDC session when the provider rejects the refresh', async () => {
    seedOidcSession();
    fetchMock
      .mockResolvedValueOnce(apiResponse(401))
      .mockResolvedValueOnce(new Response(JSON.stringify({ error: 'invalid_grant' }), { status: 400, headers: { 'Content-Type': 'application/json' } }));

    await expect(apiRequest('/things')).rejects.toThrow(/^401/);

    // api-вызов + отказавший refresh; retry нет — сессию провайдер похоронил
    expect(fetchMock).toHaveBeenCalledTimes(2);
    expect(localStorage.getItem('authToken')).toBeNull();
    expect(localStorage.getItem('oidc.tokens')).toBeNull();
  });

  it('keeps legacy local-mode behaviour: 401 goes straight to the unauthorized event', async () => {
    localStorage.setItem('authToken', 'local-session-token');
    const unauthorized = vi.fn();
    window.addEventListener(UNAUTHORIZED_EVENT, unauthorized);
    fetchMock.mockResolvedValue(apiResponse(401));

    await expect(apiRequest('/things')).rejects.toThrow(/^401/);

    // один запрос, никаких попыток refresh: локальная сессия не OIDC
    expect(fetchMock).toHaveBeenCalledTimes(1);
    expect(unauthorized).toHaveBeenCalledTimes(1);
    expect(localStorage.getItem('authToken')).toBeNull();
    window.removeEventListener(UNAUTHORIZED_EVENT, unauthorized);
  });

  it('never overwrites an explicit Authorization header from the caller', async () => {
    localStorage.setItem('authToken', 'session-token');
    fetchMock.mockResolvedValueOnce(apiResponse(401));

    await expect(apiRequest('/things', { headers: { Authorization: 'Bearer caller-owned' } })).rejects.toThrow(/^401/);

    expect(bearerOf(fetchMock.mock.calls[0]!)).toBe('Bearer caller-owned');
    // явный Authorization означает, что это не запрос сессии: refresh не запускался
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });
});

describe('apiRequestBlob', () => {
  it('returns the body as a Blob with the Bearer of the session', async () => {
    localStorage.setItem('authToken', 'tok');
    const response = new Response('a;b\n1;2', { status: 200, headers: { 'Content-Type': 'text/csv' } });
    // Response.blob() в Node 22 возвращает Blob из node:buffer, а FileReader из jsdom читает только свой
    vi.spyOn(response, 'blob').mockImplementation(async () => new Blob(['a;b\n1;2'], { type: 'text/csv' }));
    fetchMock.mockResolvedValue(response);

    const blob = await apiRequestBlob('/user-activity/export');
    // у Blob в jsdom нет text() — читается через FileReader
    const text = await new Promise<string>((resolve, reject) => {
      const reader = new FileReader();
      reader.onload = () => resolve(String(reader.result));
      reader.onerror = () => reject(reader.error);
      reader.readAsText(blob);
    });

    expect(text).toBe('a;b\n1;2');
    expect(bearerOf(fetchMock.mock.calls[0] as unknown[])).toBe('Bearer tok');
  });

  it('throws the error envelope with its code and the HTTP status, not the raw JSON of the body', async () => {
    // ответ 503 GlobalExceptionHandler.handleJournalUnavailable
    fetchMock.mockResolvedValue(apiResponse(503, JSON.stringify({
      status: 'error',
      error: {
        code: 'audit_journal_unavailable',
        message: 'The activity journal is unavailable and cannot be read. Try again later.',
      },
    })));

    const error = await apiRequestBlob('/user-activity/export').catch((err: unknown) => err);

    expect(error).toBeInstanceOf(ApiRequestError);
    expect((error as ApiRequestError).code).toBe('audit_journal_unavailable');
    expect((error as ApiRequestError).status).toBe(503);
    expect((error as ApiRequestError).message).toBe(
      'audit_journal_unavailable: The activity journal is unavailable and cannot be read. Try again later.',
    );
  });

  it('keeps the status on a failure without an envelope and signs a 401 out as before', async () => {
    fetchMock.mockResolvedValue(new Response('Forbidden', { status: 403 }));
    const forbidden = await apiRequestBlob('/runs/x/file/raw').catch((err: unknown) => err) as Error & { status: number };
    expect(forbidden.message).toBe('Forbidden');
    expect(forbidden.status).toBe(403);

    const unauthorizedListener = vi.fn();
    window.addEventListener(UNAUTHORIZED_EVENT, unauthorizedListener);
    localStorage.setItem('authToken', 'tok');
    fetchMock.mockResolvedValue(new Response('', { status: 401 }));
    const unauthorized = await apiRequestBlob('/runs/x/file/raw').catch((err: unknown) => err) as Error;

    expect(unauthorized.message.startsWith('401')).toBe(true);
    expect(unauthorizedListener).toHaveBeenCalledTimes(1);
    window.removeEventListener(UNAUTHORIZED_EVENT, unauthorizedListener);
  });
});
