import { beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError, apiRequest } from './request';

describe('apiRequest errors', () => {
  beforeEach(() => {
    localStorage.clear();
    vi.restoreAllMocks();
  });

  it('preserves the backend error code and HTTP status', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(new Response(JSON.stringify({
      status: 'error',
      error: { code: 'RUN_MODEL_CONFIRMATION_STALE', message: 'catalog changed' },
    }), {
      status: 409,
      headers: { 'Content-Type': 'application/json' },
    }));

    const error = await apiRequest('/runs', { method: 'POST' }).catch((reason) => reason);

    expect(error).toBeInstanceOf(ApiError);
    expect(error).toMatchObject({
      code: 'RUN_MODEL_CONFIRMATION_STALE',
      status: 409,
      message: 'RUN_MODEL_CONFIRMATION_STALE: catalog changed',
    });
  });
});
