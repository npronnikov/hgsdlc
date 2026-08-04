import { describe, expect, it } from 'vitest';
import { buildRetryErrorOptions } from './NodeRetryPolicy';

describe('buildRetryErrorOptions', () => {
  it('uses backend retryable codes and keeps selected unknown codes', () => {
    expect(buildRetryErrorOptions(['ACP_TIMEOUT'], ['ACP_REQUEST_FAILED'])).toEqual([
      { value: 'ACP_TIMEOUT', label: 'Acp Timeout' },
      { value: 'ACP_REQUEST_FAILED', label: 'Unknown error' },
    ]);
  });
});
