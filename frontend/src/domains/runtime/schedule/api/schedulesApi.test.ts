/**
 * Пины body-контракта POST/PATCH /run-schedules (buildScheduleBody):
 *   - ai_session_mode зашит 'isolated_attempt_sessions';
 *   - pr_commit_strategy попадает в body только при publish_mode='pr';
 *   - work_branch тримится (пустой — не попадает), debug_mode приводится к boolean;
 *   - env фильтруется buildEnvObject (пустые ключи/значения выбрасываются);
 *   - repository-payload из project-домена мержится, branch-оверрайды фильтруются
 *     по выбранным alias'ам.
 */
import { describe, expect, it, vi, beforeEach } from 'vitest';

vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  return {
    ...actual,
    apiRequest: vi.fn(),
    withIdempotencyKey: vi.fn(() => ({ 'Idempotency-Key': 'test-key' })),
  };
});

vi.mock('@domains/project/pipeline', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@domains/project/pipeline')>();
  return { ...actual, buildRepositoryLaunchPayload: vi.fn() };
});

vi.mock('@domains/runtime/run-launch', () => ({
  fetchProjects: vi.fn(),
  fetchFlows: vi.fn(),
  fetchFlowDetails: vi.fn(),
  fetchRuntimeSettings: vi.fn(),
}));

import { apiRequest } from '@shared/index';
import { buildRepositoryLaunchPayload } from '@domains/project/pipeline';
import { createSchedule, updateSchedule, type CreateScheduleArgs } from './schedulesApi';

const requestMock = vi.mocked(apiRequest);
const repositoryPayloadMock = vi.mocked(buildRepositoryLaunchPayload);

function args(overrides: Record<string, unknown> = {}): CreateScheduleArgs {
  return {
    values: {
      project_id: 'p1',
      target_branch: 'main',
      flow_canonical_name: 'flow@0.1',
      feature_request: 'do it',
      publish_mode: 'pr',
      pr_commit_strategy: 'squash',
      gate_mode: 'require_all_gates',
      work_branch: '  feat/x  ',
      env: { A: ' 1 ', B: '' },
      debug_mode: true,
      cron_expr: '*/5 * * * *',
      timezone: 'UTC',
      overlap_strategy: 'skip',
      repository_aliases: ['backend'],
      flow_repository_alias: 'backend',
      repository_alias_mapping: {},
      repository_branch_overrides: { backend: 'feat/b', legacy: 'feat/l' },
      ...overrides,
    },
    flowDetails: null,
    project: null,
    repositoryAliasMapping: {},
  };
}

function lastBody(): Record<string, unknown> {
  const init = requestMock.mock.calls[requestMock.mock.calls.length - 1]?.[1];
  return JSON.parse(String(init?.body)) as Record<string, unknown>;
}

describe('buildScheduleBody (via createSchedule)', () => {
  beforeEach(() => {
    requestMock.mockResolvedValue({} as never);
    repositoryPayloadMock.mockReturnValue({ repository_aliases: ['backend'] });
  });

  it('assembles the launch body contract', async () => {
    await createSchedule(args());

    expect(requestMock).toHaveBeenCalledWith('/run-schedules', {
      method: 'POST',
      headers: { 'Idempotency-Key': 'test-key' },
      body: expect.any(String),
    });
    const body = lastBody();
    expect(body.ai_session_mode).toBe('isolated_attempt_sessions');
    expect(body.pr_commit_strategy).toBe('squash');
    expect(body.work_branch).toBe('feat/x');
    expect(body.debug_mode).toBe(true);
    expect(body.env).toEqual({ A: '1' });
    expect(body.repository_aliases).toEqual(['backend']);
    expect(body.flow_repository_alias).toBeUndefined();
    expect(body.repository_branch_overrides).toEqual({ backend: 'feat/b' });
  });

  it('drops pr_commit_strategy and empty work_branch when publish_mode is not pr', async () => {
    await createSchedule(args({ publish_mode: 'none', work_branch: '   ' }));

    const body = lastBody();
    expect(body.pr_commit_strategy).toBeUndefined();
    expect(body.work_branch).toBeUndefined();
  });
});

describe('updateSchedule', () => {
  beforeEach(() => {
    requestMock.mockResolvedValue({} as never);
    repositoryPayloadMock.mockReturnValue({});
  });

  it('PATCHes /run-schedules/:id and keeps id out of the body', async () => {
    await updateSchedule({ ...args(), id: 'sch-1' });

    expect(requestMock).toHaveBeenCalledWith('/run-schedules/sch-1', {
      method: 'PATCH',
      headers: { 'Idempotency-Key': 'test-key' },
      body: expect.any(String),
    });
    expect(lastBody().id).toBeUndefined();
    expect(lastBody().cron_expr).toBe('*/5 * * * *');
  });
});
