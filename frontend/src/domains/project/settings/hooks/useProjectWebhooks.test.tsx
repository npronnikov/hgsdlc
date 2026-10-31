import { act, renderHook, waitFor } from '@testing-library/react';
import { beforeEach, expect, it, vi } from 'vitest';
import {
  getProjectWebhookSettings,
  listProjectOutboundWebhooks,
} from '../api/projectWebhooksApi';
import { useProjectWebhooks } from './useProjectWebhooks';

vi.mock('../api/projectWebhooksApi', () => ({
  getProjectWebhookSettings: vi.fn(),
  listProjectOutboundWebhooks: vi.fn(),
  updateProjectWebhookSettings: vi.fn(),
  saveProjectOutboundWebhook: vi.fn(),
  deleteProjectOutboundWebhook: vi.fn(),
}));
vi.mock('@shared/index', async () => ({
  ...await vi.importActual<typeof import('@shared/index')>('@shared/index'),
  message: { success: vi.fn(), errorFrom: vi.fn() },
}));

function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((done) => { resolve = done; });
  return { promise, resolve };
}

beforeEach(() => {
  vi.clearAllMocks();
});

it('ignores a previous project response after the project changes', async () => {
  const oldSettings = deferred<{ outbound_enabled: boolean }>();
  vi.mocked(getProjectWebhookSettings).mockImplementation((id) => id === 'project-a'
    ? oldSettings.promise : Promise.resolve({ outbound_enabled: true }));
  vi.mocked(listProjectOutboundWebhooks).mockResolvedValue([]);

  const { result, rerender } = renderHook(({ id }) => useProjectWebhooks(id), {
    initialProps: { id: 'project-a' },
  });
  rerender({ id: 'project-b' });
  await waitFor(() => expect(result.current.settings.outbound_enabled).toBe(true));
  await act(async () => { oldSettings.resolve({ outbound_enabled: false }); });
  expect(result.current.settings.outbound_enabled).toBe(true);
  expect(result.current.outboundHooks).toEqual([]);
});
