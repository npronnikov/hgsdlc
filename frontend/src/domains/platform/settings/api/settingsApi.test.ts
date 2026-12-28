/**
 * Пин контракта GET /runtime/server-state/metrics: путь, encodeURIComponent-подобработка
 * from/to и прокинутый AbortSignal (авто-рефреш графика отменяет залётевший запрос).
 */
import { describe, expect, it, vi, beforeEach } from 'vitest';

vi.mock('@shared/index', () => ({
  apiRequest: vi.fn(),
  withIdempotencyKey: vi.fn(() => ({ 'Idempotency-Key': 'test-key' })),
  fetchProjectsLookup: vi.fn(),
  fetchRuntimeSettingsLookup: vi.fn(),
}));

import { apiRequest } from '@shared/index';
import { getServerStateMetrics, updateCatalogSettings, updateRuntimeSettings } from './settingsApi';

const requestMock = vi.mocked(apiRequest);

describe('getServerStateMetrics', () => {
  beforeEach(() => {
    requestMock.mockReset();
    requestMock.mockResolvedValue({ samples: [] } as never);
  });

  it('GETs the endpoint with encoded from/to query', async () => {
    await getServerStateMetrics('2026-08-20T10:00:00Z', '2026-08-20T11:00:00Z');

    expect(requestMock).toHaveBeenCalledWith(
      '/runtime/server-state/metrics?from=2026-08-20T10%3A00%3A00Z&to=2026-08-20T11%3A00%3A00Z',
      { signal: undefined },
    );
  });

  it('passes the abort signal through', async () => {
    const controller = new AbortController();
    await getServerStateMetrics('2026-08-20T10:00:00Z', '2026-08-20T11:00:00Z', controller.signal);

    expect(requestMock).toHaveBeenCalledWith(expect.any(String), { signal: controller.signal });
  });
});

describe('updateCatalogSettings', () => {
  beforeEach(() => {
    requestMock.mockReset();
    requestMock.mockResolvedValue({} as never);
  });

  it('leaves checksum unchanged when saving only the Git identity', async () => {
    await updateCatalogSettings({ local_git_username: 'git-bot', local_git_email: 'git@example.com' });

    const [, options] = requestMock.mock.calls[0]!;
    const body = JSON.parse(String(options?.body)) as Record<string, unknown>;
    expect(body).toMatchObject({ local_git_username: 'git-bot', local_git_email: 'git@example.com' });
    expect(body).not.toHaveProperty('catalog_verify_checksum');
  });
});

describe('updateRuntimeSettings', () => {
  beforeEach(() => requestMock.mockReset());
  it.each(['{"enabled":false}', ''])('sends agent JSON "%s" without an activation flag', async (json) => {
    await updateRuntimeSettings({ coding_agent: 'qwen', agent_settings_json: json });
    const body = JSON.parse(String(requestMock.mock.calls[0]![1]?.body));
    expect(body.agent_settings_json).toBe(json);
    expect(body).not.toHaveProperty('agent_settings_json_enabled');
  });

  it('sends all three capacity settings together and preserves zero sublimits', async () => {
    await updateRuntimeSettings({ acp_max_live_processes: 1, assistant_max_sessions: 0, benchmark_max_sessions: 0 });
    const [path, options] = vi.mocked(apiRequest).mock.calls[0]!;
    expect(path).toBe('/settings/runtime');
    expect(JSON.parse(String(options?.body))).toMatchObject({
      acp_max_live_processes: 1, assistant_max_sessions: 0, benchmark_max_sessions: 0,
    });
  });

  it('omits the benchmark limit from unrelated partial updates', async () => {
    await updateRuntimeSettings({ ai_timeout_seconds: 120 });
    expect(JSON.parse(String(vi.mocked(apiRequest).mock.calls[0]![1]?.body))).not.toHaveProperty('benchmark_max_sessions');
    expect(JSON.parse(String(vi.mocked(apiRequest).mock.calls[0]![1]?.body))).not.toHaveProperty('run_events_enabled');
  });

  it.each([true, false])('sends the live run events setting when it is %s', async (enabled) => {
    await updateRuntimeSettings({ run_events_enabled: enabled });
    const [path, options] = requestMock.mock.calls[0]!;
    expect(path).toBe('/settings/runtime');
    expect(JSON.parse(String(options?.body))).toMatchObject({ run_events_enabled: enabled });
  });
});
