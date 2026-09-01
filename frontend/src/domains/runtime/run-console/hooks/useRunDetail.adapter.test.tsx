import { act, renderHook } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';

const testState = vi.hoisted(() => ({
  apiRequest: vi.fn(),
  fetchRuntimeSettingsLookup: vi.fn(),
  messageErrorFrom: vi.fn(),
}));

vi.mock('@shared/api/request', async () => {
  const actual = await vi.importActual<typeof import('@shared/api/request')>('@shared/api/request');
  return {
    ...actual,
    apiRequest: testState.apiRequest,
  };
});

vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  return {
    ...actual,
    fetchRuntimeSettingsLookup: testState.fetchRuntimeSettingsLookup,
    message: { ...actual.message, errorFrom: testState.messageErrorFrom },
    writeLastRunId: vi.fn(),
  };
});

vi.mock('@shared/lib/useRunPolling', () => ({
  useRunPolling: vi.fn(),
}));

vi.mock('react-i18next', () => ({
  useTranslation: () => ({ t: (key: string) => key }),
}));

import { useRunDetail } from './useRunDetail';

describe('useRunDetail with the real run-console settings adapter', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it('reports a total required-data failure when optional settings is swallowed to null', async () => {
    testState.fetchRuntimeSettingsLookup.mockRejectedValue(new Error('settings unavailable'));
    testState.apiRequest.mockRejectedValue(new Error('required run data unavailable'));

    const { result } = renderHook(() => useRunDetail({ runId: 'run-a' }));
    await act(async () => {
      await vi.waitFor(() => expect(testState.messageErrorFrom).toHaveBeenCalledTimes(1));
    });

    expect(testState.fetchRuntimeSettingsLookup).toHaveBeenCalledTimes(1);
    expect(result.current.run).toBeNull();
    expect(result.current.nodes).toEqual([]);
    expect(result.current.loading).toBe(false);
  });
});
