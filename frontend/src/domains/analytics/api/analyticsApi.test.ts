import { afterEach, expect, it, vi } from 'vitest';
import { getAnalyticsAutonomy } from './analyticsApi';

afterEach(() => vi.unstubAllGlobals());

it('loads autonomy through the analytics endpoint with the selected period', async () => {
  const fetch = vi.fn(async () => new Response(JSON.stringify({ status: 'ok', data: { flows: [] } }), {
    status: 200, headers: { 'content-type': 'application/json' },
  }));
  vi.stubGlobal('fetch', fetch);
  expect(await getAnalyticsAutonomy('p1', '7d')).toEqual({ flows: [] });
  expect(fetch).toHaveBeenCalledWith('./api/analytics/projects/p1/autonomy?period=7d', expect.any(Object));
});
