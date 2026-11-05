import { afterEach, describe, expect, it, vi } from 'vitest';

import {
  API_PREFIX,
  ApiRequestError,
  apiRequest,
  apiRequestBlob,
  streamAssistantChat,
  UNAUTHORIZED_EVENT,
} from './request';

function mockFetchOnce(status: number, body: unknown): void {
  vi.stubGlobal('fetch', vi.fn(async () => new Response(JSON.stringify(body), {
    status,
    headers: { 'content-type': 'application/json' },
  })));
}

function mockFetchRaw(status: number, text: string, contentType?: string): void {
  vi.stubGlobal('fetch', vi.fn(async () => new Response(text, {
    status,
    headers: contentType ? { 'content-type': contentType } : undefined,
  })));
}

describe('apiRequest error envelope', () => {
  afterEach(() => {
    vi.unstubAllGlobals();
    localStorage.clear();
  });

  it('carries the full validation error list from error.details.errors', async () => {
    mockFetchOnce(400, {
      status: 'error',
      error: {
        code: 'validation_error',
        message: 'Duplicate node id: a',
        details: { errors: ['Duplicate node id: a', 'Unreachable node: b'] },
      },
    });

    const thrown = await apiRequest('/flows/x/save', { method: 'POST' }).catch((error: unknown) => error);

    expect(thrown).toBeInstanceOf(ApiRequestError);
    expect((thrown as ApiRequestError).message).toBe('validation_error: Duplicate node id: a');
    expect((thrown as ApiRequestError).code).toBe('validation_error');
    expect((thrown as ApiRequestError).errors).toEqual(['Duplicate node id: a', 'Unreachable node: b']);
  });

  it('keeps the message format and an empty errors list when details are absent', async () => {
    mockFetchOnce(400, {
      status: 'error',
      error: { code: 'conflict', message: 'resource_version mismatch for draft' },
    });

    const thrown = await apiRequest('/flows/x/save', { method: 'POST' }).catch((error: unknown) => error);

    expect(thrown).toBeInstanceOf(ApiRequestError);
    expect((thrown as ApiRequestError).message).toBe('conflict: resource_version mismatch for draft');
    expect((thrown as ApiRequestError).errors).toEqual([]);
  });

  it('drops non-string and blank entries from the errors list', async () => {
    mockFetchOnce(400, {
      status: 'error',
      error: { code: 'validation_error', message: 'x', details: { errors: ['ok', 42, null, '   '] } },
    });

    const thrown = await apiRequest('/flows/x/save', { method: 'POST' }).catch((error: unknown) => error);

    expect((thrown as ApiRequestError).errors).toEqual(['ok']);
  });

  it('preserves the backend error code and HTTP status', async () => {
    mockFetchOnce(409, {
      status: 'error',
      error: { code: 'RUN_MODEL_CONFIRMATION_STALE', message: 'catalog changed' },
    });

    const error = await apiRequest('/runs', { method: 'POST' }).catch((reason: unknown) => reason);

    expect(error).toBeInstanceOf(ApiRequestError);
    expect(error).toMatchObject({
      code: 'RUN_MODEL_CONFIRMATION_STALE',
      status: 409,
      message: 'RUN_MODEL_CONFIRMATION_STALE: catalog changed',
    });
  });
});

describe('readable validation errors decoding (F01)', () => {
  afterEach(() => {
    vi.unstubAllGlobals();
    localStorage.clear();
  });

  it('decodes structured violations and keeps raw details', async () => {
    mockFetchOnce(400, {
      status: 'error',
      error: {
        code: 'validation_error',
        message: 'Check the submitted values',
        details: {
          errors: ['name: max 64'],
          violations: [
            {
              code: 'max_length',
              location: 'body',
              path: '/name',
              message: 'must be at most 64 characters',
              params: { max: 64, actual: 70 },
            },
            { code: 'not_an_object' },
            'garbage',
          ],
          truncated: true,
        },
      },
    });

    const thrown = (await apiRequest('/catalog/skills', { method: 'POST' }).catch((e: unknown) => e)) as ApiRequestError;

    expect(thrown).toBeInstanceOf(ApiRequestError);
    expect(thrown.violations).toEqual([
      {
        code: 'max_length',
        location: 'body',
        path: '/name',
        message: 'must be at most 64 characters',
        params: { max: 64, actual: 70 },
      },
      { code: 'not_an_object', location: undefined, path: undefined, message: undefined, params: undefined },
    ]);
    expect(thrown.details).toMatchObject({ errors: ['name: max 64'], truncated: true });
    // legacy-представление не пострадало
    expect(thrown.errors).toEqual(['name: max 64']);
    expect(thrown.message).toBe('validation_error: Check the submitted values');
  });

  it('parses an envelope even when content-type lies (proxy rewrites headers)', async () => {
    mockFetchRaw(
      422,
      JSON.stringify({ status: 'error', error: { code: 'invalid_text', message: 'NUL is forbidden' } }),
      'text/html',
    );

    const thrown = (await apiRequest('/flows/x/save', { method: 'POST' }).catch((e: unknown) => e)) as ApiRequestError;

    expect(thrown).toBeInstanceOf(ApiRequestError);
    expect(thrown.code).toBe('invalid_text');
    expect(thrown.status).toBe(422);
  });

  it('keeps legacy message for malformed JSON and does not re-read the body', async () => {
    mockFetchRaw(502, '<html><body>Bad Gateway</body></html>', 'text/html');

    const thrown = await apiRequest('/flows/x', { method: 'GET' }).catch((e: unknown) => e);

    expect(thrown).toBeInstanceOf(Error);
    expect((thrown as Error).message).toBe('<html><body>Bad Gateway</body></html>');
    expect((thrown as Error & { status: number }).status).toBe(502);
  });

  it('treats non-envelope JSON as plain transport failure', async () => {
    mockFetchRaw(500, '{"timestamp":"2026-11-05T00:00:00Z"}', 'application/json');

    const thrown = await apiRequest('/flows/x', { method: 'GET' }).catch((e: unknown) => e);

    expect((thrown as Error).message).toBe('{"timestamp":"2026-11-05T00:00:00Z"}');
    expect(thrown).not.toBeInstanceOf(ApiRequestError);
  });

  it('preserves the 401 contract for non-envelope bodies and fires UNAUTHORIZED_EVENT', async () => {
    const events: string[] = [];
    window.addEventListener(UNAUTHORIZED_EVENT, () => events.push('unauthorized'));
    localStorage.setItem('authToken', 'stale');
    mockFetchRaw(401, 'session expired', 'text/plain');

    const thrown = await apiRequest('/runs', { method: 'POST' }).catch((e: unknown) => e);

    expect((thrown as Error).message.startsWith('401')).toBe(true);
    expect(localStorage.getItem('authToken')).toBeNull();
    expect(events).toEqual(['unauthorized']);
  });

  it('propagates abort and network rejections untouched', async () => {
    const abort = new Error('The user aborted a request.');
    abort.name = 'AbortError';
    vi.stubGlobal('fetch', vi.fn(async () => {
      throw abort;
    }));

    await expect(apiRequest('/flows/x', { method: 'GET' })).rejects.toBe(abort);
  });

  it('normalizes a validation envelope returned from a blob export (not a JSON string)', async () => {
    mockFetchOnce(400, {
      status: 'error',
      error: {
        code: 'validation_error',
        message: 'Check the submitted values',
        details: {
          violations: [{ code: 'max_length', location: 'query', path: '/format', params: { max: 32 } }],
        },
      },
    });

    const thrown = (await apiRequestBlob('/bench/export').catch((e: unknown) => e)) as ApiRequestError;

    expect(thrown).toBeInstanceOf(ApiRequestError);
    expect(thrown.code).toBe('validation_error');
    expect(thrown.status).toBe(400);
    expect(thrown.violations).toHaveLength(1);
    expect(thrown.message).not.toContain('{');
  });

  it('keeps blob status classification for oversized uploads', async () => {
    mockFetchRaw(413, '', '');

    const thrown = (await apiRequestBlob('/bench/export').catch((e: unknown) => e)) as Error & { status: number };

    expect(thrown.status).toBe(413);
  });

  it('decodes the envelope for stream failures before the stream starts', async () => {
    mockFetchOnce(400, {
      status: 'error',
      error: {
        code: 'validation_error',
        message: 'Check the submitted values',
        details: { violations: [{ code: 'required', path: '/message' }] },
      },
    });

    const thrown = (await streamAssistantChat({
      url: `${API_PREFIX}/assistant/chat`,
      body: {},
      signal: new AbortController().signal,
      onEvent: () => undefined,
    }).catch((e: unknown) => e)) as ApiRequestError;

    expect(thrown).toBeInstanceOf(ApiRequestError);
    expect(thrown.violations).toEqual([
      { code: 'required', location: undefined, path: '/message', message: undefined, params: undefined },
    ]);
  });
});

// './api' — префикс относительно точки монтирования приложения (vite base './'):
// один билд работает и в корне домена, и под префиксом reverse-proxy. В тестах
// fetch замокан и видит литерал как есть; реальную резолвицию проверяют нижние
// ассерты через стандартный URL-алгоритм браузера.
describe('API_PREFIX', () => {
  it('is a mount-relative literal, not a domain-root absolute', () => {
    expect(API_PREFIX).toBe('./api');
  });

  it('resolves against the document base like the browser will', () => {
    const url = new URL(`${API_PREFIX}/auth/login`, document.baseURI);
    expect(url.pathname).toBe('/api/auth/login');
  });

  it('follows a sub-path mount when the page lives at /ui/path/', () => {
    const url = new URL(`${API_PREFIX}/auth/login`, 'http://stand.local/ui/path/');
    expect(url.pathname).toBe('/ui/path/api/auth/login');
  });
});
