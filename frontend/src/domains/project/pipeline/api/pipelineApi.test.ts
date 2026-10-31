import { afterEach, expect, it, vi } from 'vitest';
import { startProfileRun } from './pipelineApi';
import type { ProjectLaunchProfile } from '@domains/runtime/run-launch';

afterEach(() => vi.unstubAllGlobals());

it('sends only task and expected profile version to the product owner launch route', async () => {
  const fetchMock = vi.fn().mockResolvedValue({
    ok: true,
    status: 201,
    headers: new Headers({ 'content-type': 'application/json' }),
    json: async () => ({ status: 'ok', data: { run_id: 'run-1' } }),
  });
  vi.stubGlobal('fetch', fetchMock);
  const profile = { id: 'profile-1', resource_version: 7, publish_mode: 'direct_push',
    gate_mode: 'skip_all_gates' } as ProjectLaunchProfile;

  await startProfileRun({ projectId: 'project-1', profile, task: '  new task  ' });

  const [path, options] = fetchMock.mock.calls[0] as [string, RequestInit];
  expect(path).toBe('./api/projects/project-1/launch-profiles/profile-1/runs');
  expect(JSON.parse(String(options.body))).toEqual({
    feature_request: 'new task', expected_resource_version: 7,
  });
  expect((options.headers as Record<string, string>)['Idempotency-Key']).toBeTruthy();
});
