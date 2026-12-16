import { beforeEach, describe, expect, it, vi } from 'vitest';
import { apiRequest } from '@shared/index';
import { createExternalAdapter, rotateExternalAdapterToken } from './externalGatesApi';

vi.mock('@shared/index', async () => ({
  ...await vi.importActual<typeof import('@shared/index')>('@shared/index'),
  apiRequest: vi.fn(),
}));

beforeEach(() => vi.mocked(apiRequest).mockReset());

describe('project external adapter transport', () => {
  it('uses project URL and explicit completion mode without client ID or API key', async () => {
    vi.mocked(apiRequest).mockResolvedValue({ id: 'jenkins@server-id' } as never);
    await createExternalAdapter('project-1', {
      providerType: 'jenkins', displayName: 'CI', configYaml: 'connection: {}',
      secretInput: 'secret', activate: true, completionMode: 'CALLBACK',
      completionTimeoutSeconds: 600,
    });
    const [url, options] = vi.mocked(apiRequest).mock.calls[0]!;
    const body = JSON.parse(String(options?.body));
    expect(url).toBe('/projects/project-1/external-gates/adapters');
    expect(body.completion_mode).toBe('CALLBACK');
    expect(body).not.toHaveProperty('id');
    expect(body).not.toHaveProperty('callback_api_key_id');
    expect(body).not.toHaveProperty('poll_interval_seconds');
  });

  it('rotates through the project adapter endpoint', async () => {
    vi.mocked(apiRequest).mockResolvedValue({ callback_token: 'hgdcb_once' } as never);
    const result = await rotateExternalAdapterToken('project-1', 'jenkins@server-id');
    expect(result.callback_token).toBe('hgdcb_once');
    expect(vi.mocked(apiRequest).mock.calls[0]?.[0])
      .toBe('/projects/project-1/external-gates/adapters/jenkins%40server-id/callback-token/rotate');
  });
});
