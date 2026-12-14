// Слитный сьют: 1 исходных файлов (рецепт merge-suites v2 + канонический мок-харнесс).

import { describe, it, expect, vi, beforeEach } from 'vitest';
import { apiRequest } from '@shared/index';
import { startDebugRun, applyVersionToDraft } from './api/flowDebugApi';
import { fetchFlowVersion, saveFlow } from '@domains/runtime/flow-editor/api/flowApi';

const debugRequestKey = vi.hoisted(() => '2de13470-3f0e-4211-ab7c-aa00944056f4');

vi.mock('@shared/index', async () => ({
  ...await vi.importActual<typeof import('@shared/index')>('@shared/index'),
  apiRequest: vi.fn(),
  idempotencyHeader: () => debugRequestKey,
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

describe('flowDebugApi.test', () => {
/**
 * Пин тела POST /runs для startDebugRun: debug-инварианты (publish_mode=local,
 * debug_mode=true, work_branch отсутствует — ветку debug/<runId> именует сервер)
 * и мультирепо-поля: repository_aliases при ≥1, repository_alias_mapping /
 * flow_repository_alias — только когда заданы.
 */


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

  it('sends multiple aliases for multi-repository projects', async () => {
    await startDebugRun({ ...baseArgs, repositoryAliases: ['main', 'extra'] });
    expect(lastBody()).toMatchObject({ repository_aliases: ['main', 'extra'] });
  });

  it('pins debug launch invariants: publish_mode=local, debug_mode, no work_branch', async () => {
    await startDebugRun(baseArgs);
    expect(apiRequest).toHaveBeenCalledOnce();
    expect(apiRequest).toHaveBeenCalledWith('/runs', expect.objectContaining({
      method: 'POST',
      headers: { 'Idempotency-Key': debugRequestKey },
    }));
    expect(lastBody()).toMatchObject({ publish_mode: 'local', debug_mode: true });
    expect(lastBody()).not.toHaveProperty('work_branch');
  });

  it('sends model, gate bindings, branch choice and draft revision', async () => {
    const catalog = { schema_version: 1, profile_key: 'v1:' + 'a'.repeat(64), catalog_revision: 3 } as const;
    await startDebugRun({
      ...baseArgs,
      repositoryAliases: ['main'],
      repositoryBranchOverrides: { main: 'feature/debug' },
      gateMode: 'require_po_gates_only',
      runModel: 'model-b',
      externalGateBindings: { approval: 'adapter-1' },
      confirmedModelReplacements: [{ node_id: 'ai', configured_model: 'old', effective_model: 'model-b' }],
      modelCatalogConfirmation: catalog,
      expectedDraftResourceVersion: 7,
    });
    expect(lastBody()).toMatchObject({
      publish_mode: 'local',
      gate_mode: 'require_po_gates_only',
      repository_branch_overrides: { main: 'feature/debug' },
      run_model: 'model-b',
      external_gate_bindings: { approval: 'adapter-1' },
      confirmed_model_replacements: [{ node_id: 'ai', configured_model: 'old', effective_model: 'model-b' }],
      model_catalog_confirmation: catalog,
      expected_draft_resource_version: 7,
    });
  });

  it('omits repository_aliases when none given', async () => {
    await startDebugRun(baseArgs);
    expect(lastBody()).not.toHaveProperty('repository_aliases');
  });

  it('sends repository_alias_mapping and flow_repository_alias when provided', async () => {
    await startDebugRun({
      ...baseArgs,
      repositoryAliases: ['a', 'b'],
      repositoryAliasMapping: { x: 'a', y: 'b' },
      flowRepositoryAlias: 'a',
    });
    expect(lastBody()).toMatchObject({
      repository_alias_mapping: { x: 'a', y: 'b' },
      flow_repository_alias: 'a',
    });
  });

  it('omits repository_alias_mapping and flow_repository_alias when absent/empty', async () => {
    await startDebugRun({ ...baseArgs, repositoryAliases: ['main'], repositoryAliasMapping: {} });
    expect(lastBody()).not.toHaveProperty('repository_alias_mapping');
    expect(lastBody()).not.toHaveProperty('flow_repository_alias');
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
});
