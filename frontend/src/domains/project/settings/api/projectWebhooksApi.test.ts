import { beforeEach, describe, expect, it, vi } from 'vitest';
import { apiRequest } from '@shared/index';
import {
  deleteProjectOutboundWebhook,
  getProjectWebhookSettings,
  listProjectOutboundWebhooks,
  saveProjectOutboundWebhook,
  resumeProjectOutboundWebhook,
  updateProjectWebhookSettings,
} from './projectWebhooksApi';

vi.mock('@shared/index', async () => ({
  ...await vi.importActual<typeof import('@shared/index')>('@shared/index'),
  apiRequest: vi.fn(),
}));

const request = vi.mocked(apiRequest);
const values = {
  name: 'gate-ready', display_name: 'Gate ready', event: 'GATE_WAITING',
  method: 'POST', url: 'https://example.test/hook', header_name: 'X-Token', token: 'secret',
};

beforeEach(() => {
  request.mockReset();
  request.mockResolvedValue({ outbound_enabled: false } as never);
});

describe('project webhook API', () => {
  it('scopes every request to the project', async () => {
    await getProjectWebhookSettings('project-a');
    await updateProjectWebhookSettings('project-a', { outbound_enabled: true });
    await listProjectOutboundWebhooks('project-a');
    await saveProjectOutboundWebhook('project-a', values, null);
    await saveProjectOutboundWebhook('project-a', values, 'hook-a');
    await resumeProjectOutboundWebhook('project-a', 'hook-a');
    await deleteProjectOutboundWebhook('project-a', 'hook-a');

    expect(request.mock.calls.map(([path]) => path)).toEqual([
      '/projects/project-a/webhooks/settings',
      '/projects/project-a/webhooks/settings',
      '/projects/project-a/webhooks/outbound',
      '/projects/project-a/webhooks/outbound',
      '/projects/project-a/webhooks/outbound/hook-a',
      '/projects/project-a/webhooks/outbound/hook-a/resume',
      '/projects/project-a/webhooks/outbound/hook-a',
    ]);
    expect(request.mock.calls[1]?.[1]).toMatchObject({ method: 'PUT' });
    expect(request.mock.calls[3]?.[1]).toMatchObject({ method: 'POST' });
    expect(request.mock.calls[4]?.[1]).toMatchObject({ method: 'PUT' });
    expect(request.mock.calls[5]?.[1]).toMatchObject({ method: 'POST' });
    expect(request.mock.calls[6]?.[1]).toMatchObject({ method: 'DELETE' });
  });
});
