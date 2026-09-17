import { afterEach, describe, expect, it, vi } from 'vitest';

import { API_PREFIX, ApiRequestError, apiRequest } from './request';

function mockFetchOnce(status: number, body: unknown): void {
  vi.stubGlobal('fetch', vi.fn(async () => new Response(JSON.stringify(body), {
    status,
    headers: { 'content-type': 'application/json' },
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
