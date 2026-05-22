/**
 * Пины POST-транспортов run-эндпоинтов:
 *   - postRun — единственный дом POST /runs: Idempotency-Key обязателен, body 1:1;
 *   - retryPublish/recoverRun — точные пути/метод, без idempotency-ключа.
 */
import { beforeEach, describe, expect, it, vi } from 'vitest';

vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  return {
    ...actual,
    apiRequest: vi.fn(),
    withIdempotencyKey: vi.fn(() => ({ 'Idempotency-Key': 'test-key' })),
  };
});

import { apiRequest, withIdempotencyKey } from '@shared/index';
import { postRun, recoverRun, retryPublish } from './runTransports';

const requestMock = vi.mocked(apiRequest);
const idempotencyMock = vi.mocked(withIdempotencyKey);

beforeEach(() => {
  requestMock.mockReset();
  idempotencyMock.mockClear();
});

describe('postRun', () => {
  it('POST /runs with idempotency key and body passed through as is', async () => {
    requestMock.mockResolvedValue({ run_id: 'run-1' });
    const body = { project_id: 'p1', publish_mode: 'pr' };

    await expect(postRun(body)).resolves.toEqual({ run_id: 'run-1' });

    expect(requestMock).toHaveBeenCalledTimes(1);
    expect(requestMock).toHaveBeenCalledWith('/runs', {
      method: 'POST',
      headers: { 'Idempotency-Key': 'test-key' },
      body: JSON.stringify(body),
    });
    expect(idempotencyMock).toHaveBeenCalledTimes(1);
  });
});

describe('retryPublish', () => {
  it('POST /runs/:id/publish/retry without idempotency key', async () => {
    requestMock.mockResolvedValue({});

    await retryPublish('run-9');

    expect(requestMock).toHaveBeenCalledWith('/runs/run-9/publish/retry', { method: 'POST' });
    expect(idempotencyMock).not.toHaveBeenCalled();
  });
});

describe('recoverRun', () => {
  it('POST /runs/:id/recover without idempotency key', async () => {
    requestMock.mockResolvedValue({});

    await recoverRun('run-9');

    expect(requestMock).toHaveBeenCalledWith('/runs/run-9/recover', { method: 'POST' });
    expect(idempotencyMock).not.toHaveBeenCalled();
  });
});
