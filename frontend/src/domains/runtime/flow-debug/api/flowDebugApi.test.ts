/**
 * Пин тела POST /runs для startDebugRun: debug-инварианты (publish_mode=branch,
 * debug_mode=true, work_branch отсутствует — ветку debug/<runId> именует сервер)
 * и repository_aliases (0.5/D5) только при ровно одном репозитории проекта.
 */
import { describe, it, expect, vi, beforeEach } from 'vitest';

vi.mock('@shared/index', () => ({
  apiRequest: vi.fn(),
  withIdempotencyKey: () => ({ 'Idempotency-Key': 'test-key' }),
}));

vi.mock('@shared/lib/envVariables', () => ({
  buildEnvObject: () => ({}),
}));

vi.mock('@domains/runtime/flow-editor/api/flowApi', async () => {
  const actual = await vi.importActual<typeof import('@domains/runtime/flow-editor/api/flowApi')>('@domains/runtime/flow-editor/api/flowApi');
  return {
    fetchFlowVersion: vi.fn(),
    saveFlow: vi.fn(),
    buildDraftSaveBody: actual.buildDraftSaveBody,
  };
});

import { apiRequest } from '@shared/index';
import { startDebugRun, applyVersionToDraft } from './flowDebugApi';
import { fetchFlowVersion, saveFlow } from '@domains/runtime/flow-editor/api/flowApi';

const baseArgs = {
  projectId: 'p1',
  flowCanonicalName: 'my-flow@1.1',
  featureRequest: 'do things',
};

function lastBody(): Record<string, unknown> {
  const calls = vi.mocked(apiRequest).mock.calls;
  return JSON.parse(String(calls[calls.length - 1]![1]!.body)) as Record<string, unknown>;
}

describe('startDebugRun — repository_aliases', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    vi.mocked(apiRequest).mockResolvedValue({ run_id: 'run-1' } as never);
  });

  it('sends the single alias when exactly one repository', async () => {
    await startDebugRun({ ...baseArgs, repositoryAliases: ['main'] });
    expect(lastBody()).toMatchObject({ debug_mode: true, repository_aliases: ['main'] });
  });

  it('pins debug launch invariants: publish_mode=branch, debug_mode, no work_branch', async () => {
    await startDebugRun(baseArgs);
    expect(lastBody()).toMatchObject({ publish_mode: 'branch', debug_mode: true });
    expect(lastBody()).not.toHaveProperty('work_branch');
  });

  it('omits repository_aliases for zero or multiple repositories', async () => {
    await startDebugRun(baseArgs);
    expect(lastBody()).not.toHaveProperty('repository_aliases');
    await startDebugRun({ ...baseArgs, repositoryAliases: ['main', 'extra'] });
    expect(lastBody()).not.toHaveProperty('repository_aliases');
  });
});

describe('applyVersionToDraft — POST /flows/:id/save body', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it('sends source content over draft resource_version with base_version (план 0.4)', async () => {
    vi.mocked(fetchFlowVersion).mockImplementation(async (_flowId: string, version: string) =>
      (version === '3'
        ? { flow_id: 'f1', flow_yaml: 'draft-yaml', resource_version: 7, version: '3', coding_agent: 'qwen' }
        : {
          flow_id: 'f1', flow_yaml: 'source-yaml', coding_agent: 'claude', platform_code: 'hgsdlc',
          team_code: 'team-a', tags: ['infra'], risk_level: 'low', flow_kind: 'build', scope: 'team',
          lifecycle_status: 'active', resource_version: 5, version: '2',
        }) as never,
    );
    vi.mocked(saveFlow).mockResolvedValue({} as never);

    await applyVersionToDraft('f1', '2', '3');

    const body = vi.mocked(saveFlow).mock.calls[0]![1] as unknown as Record<string, unknown>;
    expect(body).toMatchObject({
      flow_yaml: 'source-yaml',
      resource_version: 7,
      base_version: '3',
      publish: false,
      platform_code: 'hgsdlc',
      team_code: 'team-a',
    });
  });
});
