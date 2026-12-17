/**
 * Characterization-тест для useProductPipeline.
 *
 * Назначение — предохранитель при разрезании god-хука на под-хуки (см. 05-decision):
 * фиксирует публичный контракт useProductPipeline() (набор и форма возвращаемых полей)
 * и ключевые поведения (initial state, загрузка каталога на mount, запуск run).
 * Тест пишется против текущей реализации и должен оставаться зелёным после сплита —
 * значит, контракт и поведение сохранены.
 *
 * Транспорт (доменный ../api) и @shared/index-зависимости мокаются; остальное реально.
 */
import { describe, it, expect, vi, beforeEach } from 'vitest';
import { renderHook, act, waitFor } from '@testing-library/react';
import type { ReactNode } from 'react';
import { MemoryRouter, useNavigate } from 'react-router-dom';

vi.mock('../api', () => ({
  loadProjectPipeline: vi.fn(),
  startRun: vi.fn(),
  startProfileRun: vi.fn(),
  cancelRun: vi.fn(),
  getRun: vi.fn(),
  getRunNodes: vi.fn(),
  submitGateInput: vi.fn(),
  approveGate: vi.fn(),
  // Синхронный хелпер (не async) — возвращает репозитории проекта.
  projectRepositories: vi.fn(() => []),
}));

vi.mock('@domains/runtime/run-launch/api/launchProfilesApi', async () => {
  const actual = await vi.importActual<typeof import('@domains/runtime/run-launch/api/launchProfilesApi')>(
    '@domains/runtime/run-launch/api/launchProfilesApi');
  return { ...actual, fetchProjectLaunchProfiles: vi.fn() };
});

vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  return {
    ...actual,
    useAuth: () => ({ user: { roles: ['PRODUCT_OWNER'] }, loading: false }),
    isPlatformOperator: () => true,
    writeLastRunId: vi.fn(),
    message: { errorFrom: vi.fn(), warning: vi.fn(), success: vi.fn() },
  };
});

import * as pipelineApi from '../api';
import { fetchProjectLaunchProfiles } from '@domains/runtime/run-launch/api/launchProfilesApi';
import type { LoadProjectPipelineResult, PipelineProject, PipelineFlow, RunRecord } from '../api';
import { useProductPipeline } from './useProductPipeline';

// Публичный контракт: ровно эти ключи возвращает хук (источник — return-объект).
const EXPECTED_KEYS = [
  'state', 'task', 'setTask', 'projects', 'flows',
  'selectedProject', 'setSelectedProject', 'profiles', 'profilesLoading', 'profilesError',
  'selectedProfileId', 'setSelectedProfileId', 'selectedProfile',
  'activeRunId', 'activeRun', 'launching', 'stopping', 'composerDocked',
  'revealHeadlineOnStop', 'stageReady', 'stageGapHeight', 'isRunningFlow',
  'isRunLayoutActive', 'isStageVisible', 'isHeadlineHidden', 'keepHeadlineSpaceOnStop',
  'shouldRenderHeadline', 'shellRef', 'centerZoneRef', 'composerRef',
  'startRun', 'requestStopRun', 'recalcStageGapHeight', 'currentNodeTitle',
  'currentProjectName', 'statusText', 'elapsedRunTimeLabel', 'hasHumanGate',
  'showsInlineHumanInputPanel', 'showsInlineGatePanel', 'currentGate', 'loadRunRuntime',
  'canSubmitInput', 'canApproveGate', 'gatePermissionsError', 'gatePermissionsLoading', 'gateDraftIdentity', 'reloadGatePermissions',
  'encodeBase64Utf8', 'resolveGateActionLabel', 'formatGateAssigneeRoleCopy',
  'isFlowFinished', 'progressMessageIndex', 'selectedProjectRecord',
  'launchRepository', 'launchConfirmOpen',
  'setLaunchConfirmOpen', 'openLaunchConfirmation', 'confirmLaunch',
];

const REPO = { alias: 'main', repo_url: 'git@x:/y.git', default_branch: 'main' };
const PROJECT: PipelineProject = { id: 'p1', name: 'Proj', repositories: [REPO] };
const FLOW: PipelineFlow = { flow_id: 'f1', canonical_name: 'flow@1', title: 'Flow' };
const PROFILE = { id: 'profile-1', project_id: 'p1', name: 'Ready', flow_canonical_name: 'flow@1',
  product_owner_repository_alias: 'main', publish_mode: 'pr', gate_mode: 'skip_all_gates',
  resource_version: 2, shared_with_product_owner: true };

function makeCatalog(): LoadProjectPipelineResult {
  return { projects: [PROJECT], flows: [FLOW], loadError: null };
}

function wrapper({ children }: { children: ReactNode }): ReactNode {
  return <MemoryRouter>{children}</MemoryRouter>;
}

async function flush(): Promise<void> {
  await act(async () => {
    await Promise.resolve();
    await Promise.resolve();
  });
}

describe('useProductPipeline — characterization', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    vi.mocked(pipelineApi.loadProjectPipeline).mockResolvedValue(makeCatalog());
    vi.mocked(pipelineApi.projectRepositories).mockReturnValue([REPO]);
    vi.mocked(fetchProjectLaunchProfiles).mockReset().mockResolvedValue([PROFILE] as never);
    vi.mocked(pipelineApi.startProfileRun).mockResolvedValue({
      runResponse: { run_id: 'run-1' }, flowDetails: { flow_yaml: null },
    } as never);
    vi.mocked(pipelineApi.getRun).mockResolvedValue({
      run_id: 'run-1', status: 'running', project_id: 'p1',
    } as RunRecord);
    vi.mocked(pipelineApi.getRunNodes).mockResolvedValue([]);
    vi.mocked(pipelineApi.cancelRun).mockResolvedValue(undefined);
  });

  it('exposes exactly the public contract (keys set is stable)', () => {
    const { result } = renderHook(() => useProductPipeline(), { wrapper });
    expect(Object.keys(result.current).sort()).toEqual([...EXPECTED_KEYS].sort());
  });

  it('functions in the contract are functions, refs are refs', () => {
    const { result } = renderHook(() => useProductPipeline(), { wrapper });
    const r = result.current;
    expect(typeof r.setTask).toBe('function');
    expect(typeof r.startRun).toBe('function');
    expect(typeof r.requestStopRun).toBe('function');
    expect(typeof r.loadRunRuntime).toBe('function');
    expect(typeof r.confirmLaunch).toBe('function');
    expect(typeof r.openLaunchConfirmation).toBe('function');
    expect(r.shellRef).toHaveProperty('current');
  });

  it('initial state before mount-load resolves', () => {
    const { result } = renderHook(() => useProductPipeline(), { wrapper });
    const r = result.current;
    expect(r.state).toBe('IDLE');
    expect(r.task).toBe('');
    expect(r.projects).toEqual([]);
    expect(r.flows).toEqual([]);
    expect(r.launching).toBe(false);
    expect(r.stopping).toBe(false);
    expect(r.activeRunId).toBeNull();
    expect(r.activeRun).toBeNull();
    expect(r.launchConfirmOpen).toBe(false);
  });

  it('loads opened configurations for the selected project without choosing one', async () => {
    const { result } = renderHook(() => useProductPipeline(), { wrapper });
    await waitFor(() => expect(result.current.projects).toHaveLength(1));
    expect(result.current.flows).toEqual([FLOW]);
    expect(result.current.selectedProject).toBe('p1');
    await waitFor(() => expect(result.current.profiles).toHaveLength(1));
    expect(result.current.selectedProfileId).toBeNull();
    expect(result.current.selectedProjectRecord).toMatchObject({ id: 'p1' });
    expect(result.current.launchRepository).toBeNull();
  });

  it('startRun launches a run and flips into RUN_STARTED with activeRunId', async () => {
    const { result } = renderHook(() => useProductPipeline(), { wrapper });
    await waitFor(() => expect(result.current.profiles).toHaveLength(1));

    act(() => { result.current.setTask('do the thing'); result.current.setSelectedProfileId('profile-1'); });
    await act(async () => { await result.current.startRun(); });
    await flush();

    expect(pipelineApi.startProfileRun).toHaveBeenCalledWith(expect.objectContaining({
      projectId: 'p1', profile: PROFILE, task: 'do the thing',
    }));
    expect(result.current.activeRunId).toBe('run-1');
    expect(result.current.state).toBe('RUN_STARTED');
    expect(result.current.launching).toBe(false);
    // run-runtime подгружен после старта.
    expect(pipelineApi.getRun).toHaveBeenCalledWith('run-1', expect.any(AbortSignal));
    expect(pipelineApi.getRunNodes).toHaveBeenCalledWith('run-1', expect.any(AbortSignal));
  });

  it('openLaunchConfirmation requires an opened configuration', async () => {
    const { result } = renderHook(() => useProductPipeline(), { wrapper });
    await waitFor(() => expect(result.current.profiles).toHaveLength(1));
    act(() => result.current.setTask('do the thing'));
    act(() => result.current.openLaunchConfirmation());
    expect(result.current.launchConfirmOpen).toBe(false);
    act(() => result.current.setSelectedProfileId('profile-1'));
    act(() => result.current.openLaunchConfirmation());
    expect(result.current.launchConfirmOpen).toBe(true);
  });

  it('clears the selected configuration when project changes', async () => {
    const { result } = renderHook(() => useProductPipeline(), { wrapper });
    await waitFor(() => expect(result.current.profiles).toHaveLength(1));
    act(() => result.current.setSelectedProfileId('profile-1'));
    act(() => result.current.setSelectedProject('p2'));
    expect(result.current.selectedProfileId).toBeNull();
    await waitFor(() => expect(fetchProjectLaunchProfiles).toHaveBeenCalledWith('p2'));
  });

  it('keeps the selected run when an old request finishes or an old callback reloads it', async () => {
    const runA = { run_id: 'run-a', status: 'completed', project_id: 'p1' } as RunRecord;
    const runB = { run_id: 'run-b', status: 'completed', project_id: 'p1' } as RunRecord;
    const nodesA = [{ node_id: 'node-a', title: 'Step A', status: 'completed' }];
    const nodesB = [{ node_id: 'node-b', title: 'Step B', status: 'completed' }];
    vi.mocked(pipelineApi.getRun).mockImplementation(async (id) => id === 'run-a' ? runA : runB);
    vi.mocked(pipelineApi.getRunNodes).mockImplementation(async (id) => id === 'run-a' ? nodesA : nodesB);
    const { result } = renderHook(() => ({ pipeline: useProductPipeline(), navigate: useNavigate() }), {
      wrapper: ({ children }) => <MemoryRouter initialEntries={['/?runId=run-a']}>{children}</MemoryRouter>,
    });
    await waitFor(() => expect(result.current.pipeline.currentNodeTitle).toBe('Step A'));
    await flush();
    // This is the completion callback captured by the approval panel for A.
    const { loadRunRuntime } = result.current.pipeline;
    const reloadA = () => loadRunRuntime('run-a');
    let finishRun!: (run: RunRecord) => void;
    let finishNodes!: (nodes: typeof nodesA) => void;
    vi.mocked(pipelineApi.getRun).mockReturnValueOnce(new Promise((resolve) => { finishRun = resolve; }));
    vi.mocked(pipelineApi.getRunNodes).mockReturnValueOnce(new Promise((resolve) => { finishNodes = resolve; }));
    let pending!: Promise<void>;
    act(() => { pending = reloadA(); });
    act(() => { result.current.navigate('/?runId=run-b'); });
    await waitFor(() => expect(result.current.pipeline.currentNodeTitle).toBe('Step B'));

    // A's request started before navigation and returns after B has loaded.
    await act(async () => {
      finishRun(runA);
      finishNodes(nodesA);
      await pending;
    });
    expect.soft(result.current.pipeline.activeRunId).toBe('run-b');
    expect.soft(result.current.pipeline.activeRun?.run_id).toBe('run-b');
    expect.soft(result.current.pipeline.currentNodeTitle).toBe('Step B');

    // A's approval completes even later and initiates another stale reload.
    await act(async () => { await reloadA(); });
    expect(result.current.pipeline.activeRunId).toBe('run-b');
    expect(result.current.pipeline.activeRun?.run_id).toBe('run-b');
    expect(result.current.pipeline.currentNodeTitle).toBe('Step B');
  });
});
