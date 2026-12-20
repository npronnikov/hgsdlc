import { act, renderHook, waitFor } from '@testing-library/react';
import { beforeEach, expect, it, vi } from 'vitest';
import {
  getProjectWebhookSettings,
  listProjectOutboundWebhooks,
  resumeProjectOutboundWebhook,
} from '../api/projectWebhooksApi';
import { message } from '@shared/index';
import { useProjectWebhooks } from './useProjectWebhooks';

vi.mock('../api/projectWebhooksApi', () => ({
  getProjectWebhookSettings: vi.fn(),
  listProjectOutboundWebhooks: vi.fn(),
  updateProjectWebhookSettings: vi.fn(),
  saveProjectOutboundWebhook: vi.fn(),
  deleteProjectOutboundWebhook: vi.fn(),
  resumeProjectOutboundWebhook: vi.fn(),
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

const webhook = {
  id: 'hook-a', name: 'hook-name', display_name: '', event: 'RUN_COMPLETED', method: 'POST',
  url: 'https://example.test/hook', header_name: 'Authorization', token_masked: true,
  paused_deliveries_count: 2, created_at: '2026-10-20T10:00:00Z',
};

it('resumes the selected hook, reports the count and refreshes the list', async () => {
  vi.mocked(getProjectWebhookSettings).mockResolvedValue({ outbound_enabled: true });
  vi.mocked(listProjectOutboundWebhooks).mockResolvedValueOnce([webhook])
    .mockResolvedValueOnce([{ ...webhook, paused_deliveries_count: 0 }]);
  vi.mocked(resumeProjectOutboundWebhook).mockResolvedValue({ resumed_count: 2 });
  const { result } = renderHook(() => useProjectWebhooks('project-a'));
  await waitFor(() => expect(result.current.outboundHooks).toEqual([webhook]));
  await act(async () => { await result.current.resumeOutbound(webhook); });
  expect(resumeProjectOutboundWebhook).toHaveBeenCalledWith('project-a', 'hook-a');
  expect(message.success).toHaveBeenCalledWith(expect.stringContaining('2'));
  expect(result.current.outboundHooks[0]?.paused_deliveries_count).toBe(0);
  expect(result.current.resumingId).toBeNull();
});

it('reports a resume error and leaves the delivery count available for retry', async () => {
  vi.mocked(getProjectWebhookSettings).mockResolvedValue({ outbound_enabled: true });
  vi.mocked(listProjectOutboundWebhooks).mockResolvedValue([webhook]);
  const failure = new Error('resume failed');
  vi.mocked(resumeProjectOutboundWebhook).mockRejectedValue(failure);
  const { result } = renderHook(() => useProjectWebhooks('project-a'));
  await waitFor(() => expect(result.current.outboundHooks).toEqual([webhook]));
  await act(async () => { await result.current.resumeOutbound(webhook); });
  expect(message.errorFrom).toHaveBeenCalledWith(failure, expect.any(String));
  expect(result.current.outboundHooks).toEqual([webhook]);
  expect(result.current.resumingId).toBeNull();
});
