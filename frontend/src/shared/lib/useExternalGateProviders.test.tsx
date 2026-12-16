import { renderHook, waitFor } from '@testing-library/react';
import { beforeEach, expect, it, vi } from 'vitest';
import { apiRequest } from '@shared/api/request';
import { useExternalGateProviders } from './useExternalGateProviders';

vi.mock('@shared/api/request', () => ({ apiRequest: vi.fn() }));

beforeEach(() => vi.clearAllMocks());

it('loads provider options from the authenticated API', async () => {
  const providers = [{ type: 'gitlab', display_name: 'GitLab CI', poll_interval_seconds: 30 }];
  vi.mocked(apiRequest).mockResolvedValueOnce(providers);
  const { result } = renderHook(() => useExternalGateProviders());
  await waitFor(() => expect(result.current.loading).toBe(false));
  expect(apiRequest).toHaveBeenCalledWith('/external-gates/providers');
  expect(result.current.providers).toEqual(providers);
  expect(result.current.error).toBeNull();
});

it('reports a failed provider load without offering stale options', async () => {
  vi.mocked(apiRequest).mockRejectedValueOnce(new Error('offline'));
  const { result } = renderHook(() => useExternalGateProviders());
  await waitFor(() => expect(result.current.loading).toBe(false));
  expect(result.current.providers).toEqual([]);
  expect(result.current.error?.message).toBe('offline');
});

it('does not fetch providers for other node types', () => {
  const { result } = renderHook(() => useExternalGateProviders(false));
  expect(apiRequest).not.toHaveBeenCalled();
  expect(result.current.loading).toBe(false);
});
