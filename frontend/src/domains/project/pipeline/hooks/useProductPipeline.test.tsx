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
import { MemoryRouter } from 'react-router-dom';

vi.mock('../api', () => ({
  loadProjectPipeline: vi.fn(),
  startRun: vi.fn(),
  cancelRun: vi.fn(),
  getRun: vi.fn(),
  getRunNodes: vi.fn(),
  submitGateInput: vi.fn(),
  approveGate: vi.fn(),
  // Синхронный хелпер (не async) — возвращает репозитории проекта.
  projectRepositories: vi.fn(() => []),
}));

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
import type { LoadProjectPipelineResult, PipelineProject, PipelineFlow, RunRecord } from '../api';
import { useProductPipeline } from './useProductPipeline';

// Публичный контракт: ровно эти ключи возвращает хук (источник — return-объект).
const EXPECTED_KEYS = [
  'state', 'task', 'setTask', 'projects', 'flows',
  'selectedProject', 'setSelectedProject', 'selectedFlow', 'setSelectedFlow',
  'activeRunId', 'activeRun', 'launching', 'stopping', 'composerDocked',
  'revealHeadlineOnStop', 'stageReady', 'stageGapHeight', 'isRunningFlow',
  'isRunLayoutActive', 'isStageVisible', 'isHeadlineHidden', 'keepHeadlineSpaceOnStop',
  'shouldRenderHeadline', 'shellRef', 'centerZoneRef', 'composerRef',
  'startRun', 'requestStopRun', 'recalcStageGapHeight', 'currentNodeTitle',
  'currentProjectName', 'statusText', 'elapsedRunTimeLabel', 'hasHumanGate',
  'showsInlineHumanInputPanel', 'showsInlineGatePanel', 'currentGate', 'loadRunRuntime',
  'canSubmitInput', 'canApproveGate', 'gatePermissionsError', 'gatePermissionsLoading', 'gateDraftIdentity', 'reloadGatePermissions',
  'encodeBase64Utf8', 'resolveGateActionLabel', 'formatGateAssigneeRoleCopy',
  'isFlowFinished', 'progressMessageIndex', 'selectedProjectRecord', 'selectedFlowRecord',
  'launchRepository', 'launchRepositories', 'setLaunchRepoAlias', 'launchConfirmOpen',
  'setLaunchConfirmOpen', 'openLaunchConfirmation', 'confirmLaunch',
];

const REPO = { alias: 'main', repo_url: 'git@x:/y.git', default_branch: 'main' };
const PROJECT: PipelineProject = { id: 'p1', name: 'Proj', repositories: [REPO] };
const FLOW: PipelineFlow = { flow_id: 'f1', canonical_name: 'flow@1', title: 'Flow' };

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
    vi.mocked(pipelineApi.startRun).mockResolvedValue({
      runResponse: { run_id: 'run-1' },
      flowDetails: { flow_yaml: null },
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

  it('loads catalog on mount and selects first project/flow', async () => {
    const { result } = renderHook(() => useProductPipeline(), { wrapper });
    await waitFor(() => expect(result.current.projects).toHaveLength(1));
    expect(result.current.flows).toEqual([FLOW]);
    expect(result.current.selectedProject).toBe('p1');
    expect(result.current.selectedFlow).toBe('f1');
    expect(result.current.selectedProjectRecord).toMatchObject({ id: 'p1' });
    expect(result.current.selectedFlowRecord).toMatchObject({ flow_id: 'f1' });
    // launchRepository — первый репозиторий выбранного проекта (паритет с v1).
    expect(result.current.launchRepository).toMatchObject({ alias: 'main' });
    expect(result.current.launchRepositories).toHaveLength(1);
  });

  it('startRun launches a run and flips into RUN_STARTED with activeRunId', async () => {
    const { result } = renderHook(() => useProductPipeline(), { wrapper });
    await waitFor(() => expect(result.current.selectedFlow).toBe('f1'));

    act(() => result.current.setTask('do the thing'));
    await act(async () => { await result.current.startRun(); });
    await flush();

    expect(pipelineApi.startRun).toHaveBeenCalledTimes(1);
    expect(result.current.activeRunId).toBe('run-1');
    expect(result.current.state).toBe('RUN_STARTED');
    expect(result.current.launching).toBe(false);
    // run-runtime подгружен после старта.
    expect(pipelineApi.getRun).toHaveBeenCalledWith('run-1');
    expect(pipelineApi.getRunNodes).toHaveBeenCalledWith('run-1');
  });

  it('openLaunchConfirmation opens the confirm modal when task+flow+repo are set', async () => {
    const { result } = renderHook(() => useProductPipeline(), { wrapper });
    await waitFor(() => expect(result.current.selectedFlow).toBe('f1'));
    act(() => result.current.setTask('do the thing'));
    act(() => result.current.openLaunchConfirmation());
    expect(result.current.launchConfirmOpen).toBe(true);
  });
});
