/**
 * Characterization-тест для useFlowDebugger.
 *
 * Предохранитель при разрезании god-хука на под-хуки (05-decision §2.1/R1): фиксирует
 * публичный контракт useFlowDebugger() и ключевые поведения (load flow/versions/projects,
 * run-draft). Должен оставаться зелёным после сплита — значит, контракт и поведение сохранены.
 *
 * Мокается транспорт (debug api, editor flow api, run-management из run-console,
 * проекты из run-launch) и useRunPolling (тестируется отдельно);
 * @shared/index-зависимости — стабы.
 */
import { describe, it, expect, vi, beforeEach } from 'vitest';
import { renderHook, act, waitFor } from '@testing-library/react';

vi.mock('../api/flowDebugApi', () => ({
  loadDebugRuns: vi.fn(),
  startDebugRun: vi.fn(),
  publishDraft: vi.fn(),
  applyVersionToDraft: vi.fn(),
}));

vi.mock('@domains/runtime/run-console', () => ({
  cancelRun: vi.fn(),
  retryRun: vi.fn(),
  recoverRun: vi.fn(),
}));

vi.mock('@domains/runtime/run-launch', () => ({
  fetchProjects: vi.fn(),
}));

vi.mock('@domains/runtime/flow-editor/api/flowApi', () => ({
  loadFlow: vi.fn(),
  fetchVersions: vi.fn(),
  fetchFlowVersion: vi.fn(),
}));

// useRunPolling тестируется отдельно; здесь — детерминированный стаб.
vi.mock('@domains/runtime/run-detail', () => ({
  useRunPolling: vi.fn(() => ({
    run: null,
    nodeExecutions: [],
    isActive: false,
    loading: false,
    error: null,
    refresh: vi.fn(),
  })),
}));

vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  return {
    ...actual,
    message: { error: vi.fn(), warning: vi.fn(), success: vi.fn(), errorFrom: vi.fn() },
    isFormValidationError: () => false,
  };
});

import * as debugApi from '../api/flowDebugApi';
import * as runConsoleApi from '@domains/runtime/run-console';
import * as runLaunchApi from '@domains/runtime/run-launch';
import * as flowApi from '@domains/runtime/flow-editor/api/flowApi';
import { useRunPolling } from '@domains/runtime/run-detail';
import { useFlowDebugger } from './useFlowDebugger';
import type { UseFlowDebuggerArgs } from './useFlowDebugger';
import { message } from '@shared/index';

const EXPECTED_KEYS = [
  'flow', 'versions', 'rawVersions', 'debugRuns', 'projects', 'debugCanonicalName',
  'draftVersion', 'hasDraft', 'selectedProjectId', 'selectedRunId', 'setSelectedRunId',
  'run', 'nodeExecutions', 'isActive', 'refresh', 'loading', 'loadError', 'starting',
  'stopping', 'recovering', 'publishing', 'applyingVersion', 'runIsActive', 'runCompleted',
  'runFailed', 'runFailedNonRetryable', 'hasPublicationRequest', 'launchBlocked',
  'publishLabel', 'releaseLabel', 'runDraftModalOpen',
  'setRunDraftModalOpen', 'runDraftRequiredEnvVars', 'runDraftForm',
  'selectedNodeId', 'setSelectedNodeId', 'selectedNodeExecutionId', 'setSelectedNodeExecutionId',
  'infoScope', 'setInfoScope', 'selectedNode', 'selectedNodeExec', 'latestNodeExecByNodeId',
  'setSelectedProjectId', 'projectNameById', 'breadcrumbProjectText', 'openRunDraftDialog',
  'confirmRunDraft', 'publishDraftAction', 'retryRunAction', 'stopRunAction', 'recoverRunAction',
  'refreshDebugRuns', 'handleVersionClick', 'handleNodeClick', 'handleTimelineSelectExec',
  'loadFlowData',
];

function makeArgs(): UseFlowDebuggerArgs {
  return {
    route: {
      flowParam: 'my-flow',
      preferredRunId: null,
      baseFlowId: 'flow-1',
      flowIdIsCanonical: false,
    },
    centerTab: 'graph',
    setCenterTab: vi.fn(),
    isDraftDirty: false,
    setIsDraftDirty: vi.fn(),
  };
}

describe('useFlowDebugger — characterization', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    vi.mocked(flowApi.loadFlow).mockResolvedValue({ canonical_name: 'my-flow@1.0' } as never);
    vi.mocked(flowApi.fetchVersions).mockResolvedValue([
      { version: '1.0', status: 'published', canonical_name: 'my-flow@1.0' },
      { version: '1.1', status: 'DRAFT', canonical_name: 'my-flow@1.1', publication_status: 'none' },
    ] as never);
    vi.mocked(flowApi.fetchFlowVersion).mockResolvedValue({ flow_yaml: '' } as never);
    vi.mocked(runLaunchApi.fetchProjects).mockResolvedValue([
      { id: 'p1', name: 'Proj', status: 'active' },
    ] as never);
    vi.mocked(debugApi.loadDebugRuns).mockResolvedValue([
      { run_id: 'run-1', status: 'completed' },
    ] as never);
    vi.mocked(debugApi.startDebugRun).mockResolvedValue({ run_id: 'run-2' } as never);
    vi.mocked(runConsoleApi.retryRun).mockResolvedValue(undefined);
    vi.mocked(runConsoleApi.cancelRun).mockResolvedValue(undefined);
    vi.mocked(runConsoleApi.recoverRun).mockResolvedValue(undefined);
    vi.mocked(debugApi.publishDraft).mockResolvedValue(undefined as never);
    vi.mocked(debugApi.applyVersionToDraft).mockResolvedValue(undefined as never);
    // clearAllMocks не сбрасывает mockReturnValue: каждый тест стартует с нейтрального run:null
    vi.mocked(useRunPolling).mockReset().mockReturnValue({
      run: null, nodeExecutions: [], isActive: false, loading: false, error: null, refresh: vi.fn(),
    } as never);
  });

  it('exposes exactly the public contract (keys set is stable)', async () => {
    const { result } = renderHook(() => useFlowDebugger(makeArgs()));
    await waitFor(() => expect(result.current.loading).toBe(false));
    expect(Object.keys(result.current).sort()).toEqual([...EXPECTED_KEYS].sort());
  });

  it('actions/functions are functions', async () => {
    const { result } = renderHook(() => useFlowDebugger(makeArgs()));
    await waitFor(() => expect(result.current.loading).toBe(false));
    const r = result.current;
    for (const fn of [
      'setSelectedRunId', 'refresh', 'openRunDraftDialog', 'confirmRunDraft',
      'publishDraftAction', 'retryRunAction', 'stopRunAction', 'recoverRunAction',
      'refreshDebugRuns', 'handleVersionClick', 'handleNodeClick', 'handleTimelineSelectExec',
      'loadFlowData',
    ] as const) {
      expect(typeof r[fn]).toBe('function');
    }
  });

  it('loads flow/versions/projects on mount and resolves canonical name + draft', async () => {
    const { result } = renderHook(() => useFlowDebugger(makeArgs()));
    await waitFor(() => expect(result.current.loading).toBe(false));
    expect(flowApi.loadFlow).toHaveBeenCalledWith('flow-1');
    expect(flowApi.fetchVersions).toHaveBeenCalledWith('flow-1');
    expect(runLaunchApi.fetchProjects).toHaveBeenCalled();
    expect(result.current.flow).toMatchObject({ canonical_name: 'my-flow@1.0' });
    expect(result.current.versions).toHaveLength(2);
    expect(result.current.projects).toEqual([{ id: 'p1', name: 'Proj', status: 'active' }]);
    // DRAFT-версия детектится.
    expect(result.current.hasDraft).toBe(true);
    expect(result.current.draftVersion?.version).toBe('1.1');
    expect(result.current.debugRuns).toEqual([{ run_id: 'run-1', status: 'completed' }]);
    expect(result.current.selectedRunId).toBe('run-1');
    expect(result.current.loadError).toBeNull();
  });

  it('retryRunAction delegates to the run poller + api', async () => {
    const refresh = vi.fn();
    vi.mocked(useRunPolling).mockReturnValue({
      run: { run_id: 'run-1', status: 'failed', error_code: 'AGENT_EXECUTION_FAILED' } as never,
      nodeExecutions: [], isActive: false, loading: false, error: null, refresh,
    });
    const { result } = renderHook(() => useFlowDebugger(makeArgs()));
    await waitFor(() => expect(result.current.selectedRunId).toBe('run-1'));
    await act(async () => { await result.current.retryRunAction(); });
    expect(runConsoleApi.retryRun).toHaveBeenCalledWith('run-1');
    expect(refresh).toHaveBeenCalled();
  });

  it('launchBlocked follows selected project repo count + draft multirepository', async () => {
    vi.mocked(runLaunchApi.fetchProjects).mockResolvedValue([
      { id: 'p1', name: 'Proj', status: 'active', repositories: [{ alias: 'main' }] },
    ] as never);
    const { result } = renderHook(() => useFlowDebugger(makeArgs()));
    await waitFor(() => expect(result.current.loading).toBe(false));
    // без выбранного проекта репозиториев 0 → блок
    expect(result.current.launchBlocked).toBe(true);
    act(() => { result.current.setSelectedProjectId('p1'); });
    expect(result.current.launchBlocked).toBe(false);

    // multirepository-драфт блокирует даже при одном репо
    vi.mocked(flowApi.fetchFlowVersion).mockResolvedValue({ flow_yaml: 'multirepository: true\n' } as never);
    await act(async () => { await result.current.loadFlowData(); });
    expect(result.current.launchBlocked).toBe(true);

    // два репо в проекте → блок
    vi.mocked(flowApi.fetchFlowVersion).mockResolvedValue({ flow_yaml: 'multirepository: false\n' } as never);
    vi.mocked(runLaunchApi.fetchProjects).mockResolvedValue([
      { id: 'p1', name: 'Proj', status: 'active', repositories: [{ alias: 'main' }, { alias: 'extra' }] },
    ] as never);
    await act(async () => { await result.current.loadFlowData(); });
    expect(result.current.launchBlocked).toBe(true);
  });

  it('runFailedNonRetryable mirrors failed status with non-retryable error_code', async () => {
    vi.mocked(useRunPolling).mockReturnValue({
      run: {
        run_id: 'run-1',
        status: 'failed',
        error_code: 'AGENT_EXECUTION_FAILED',
        retryable_node_error_codes: [],
      } as never,
      nodeExecutions: [], isActive: false, loading: false, error: null, refresh: vi.fn(),
    });
    const { result } = renderHook(() => useFlowDebugger(makeArgs()));
    await waitFor(() => expect(result.current.selectedRunId).toBe('run-1'));
    expect(result.current.runFailed).toBe(false);
    expect(result.current.runFailedNonRetryable).toBe(true);
  });

  it('openRunDraftDialog warns and stays closed while launchBlocked', async () => {
    vi.mocked(runLaunchApi.fetchProjects).mockResolvedValue([
      { id: 'p1', name: 'Proj', status: 'active', repositories: [{ alias: 'a' }, { alias: 'b' }] },
    ] as never);
    const { result } = renderHook(() => useFlowDebugger(makeArgs()));
    await waitFor(() => expect(result.current.loading).toBe(false));
    act(() => { result.current.setSelectedProjectId('p1'); });
    expect(result.current.launchBlocked).toBe(true);
    await act(async () => { await result.current.openRunDraftDialog(); });
    expect(message.warning).toHaveBeenCalled();
    expect(result.current.runDraftModalOpen).toBe(false);
  });

  it('confirmRunDraft starts a debug run with the selected project and single alias', async () => {
    vi.mocked(runLaunchApi.fetchProjects).mockResolvedValue([
      { id: 'p1', name: 'Proj', status: 'active', repositories: [{ alias: 'main' }] },
    ] as never);
    const { result } = renderHook(() => useFlowDebugger(makeArgs()));
    await waitFor(() => expect(result.current.loading).toBe(false));
    act(() => { result.current.setSelectedProjectId('p1'); });
    // antd-форма без смонтированного <Form> не хранит значения — пиним api-контракт запуска
    await act(async () => { await result.current.confirmRunDraft(); });
    expect(debugApi.startDebugRun).toHaveBeenCalledWith(expect.objectContaining({
      projectId: 'p1',
      flowCanonicalName: 'my-flow@1.1',
      repositoryAliases: ['main'],
    }));
    const startArgs = vi.mocked(debugApi.startDebugRun).mock.calls[0]![0] as unknown as Record<string, unknown>;
    expect(startArgs).not.toHaveProperty('publishMode');
    expect(startArgs).not.toHaveProperty('workBranch');
    expect(result.current.selectedRunId).toBe('run-2');
  });

  it('filters archived projects out of the selector', async () => {
    vi.mocked(runLaunchApi.fetchProjects).mockResolvedValue([
      { id: 'p1', name: 'Active', status: 'active', repositories: [] },
      { id: 'p2', name: 'Archived', status: 'archived', repositories: [] },
    ] as never);
    const { result } = renderHook(() => useFlowDebugger(makeArgs()));
    await waitFor(() => expect(result.current.loading).toBe(false));
    expect(result.current.projects).toEqual([
      { id: 'p1', name: 'Active', status: 'active', repositories: [] },
    ]);
  });

  it('toasts once on active → terminal transition and not on poll ticks', async () => {
    vi.mocked(useRunPolling).mockReturnValue({
      run: { run_id: 'run-1', status: 'running' } as never,
      nodeExecutions: [], isActive: true, loading: false, error: null, refresh: vi.fn(),
    });
    const { result, rerender } = renderHook(() => useFlowDebugger(makeArgs()));
    await waitFor(() => expect(result.current.selectedRunId).toBe('run-1'));
    expect(message.success).not.toHaveBeenCalled();

    vi.mocked(useRunPolling).mockReturnValue({
      run: { run_id: 'run-1', status: 'completed' } as never,
      nodeExecutions: [], isActive: false, loading: false, error: null, refresh: vi.fn(),
    });
    rerender();
    expect(message.success).toHaveBeenCalledTimes(1);
    expect(message.success).toHaveBeenCalledWith('Debug run completed');

    rerender();
    expect(message.success).toHaveBeenCalledTimes(1);
  });

  it('does not toast when a run lands already terminal (selection/switch)', async () => {
    vi.mocked(useRunPolling).mockReturnValue({
      run: { run_id: 'run-9', status: 'crashed' } as never,
      nodeExecutions: [], isActive: false, loading: false, error: null, refresh: vi.fn(),
    });
    const { result } = renderHook(() => useFlowDebugger(makeArgs()));
    await waitFor(() => expect(result.current.loading).toBe(false));
    expect(message.warning).not.toHaveBeenCalled();
    expect(message.success).not.toHaveBeenCalled();
  });

  it('warns on running → crashed transition', async () => {
    vi.mocked(useRunPolling).mockReturnValue({
      run: { run_id: 'run-1', status: 'running' } as never,
      nodeExecutions: [], isActive: true, loading: false, error: null, refresh: vi.fn(),
    });
    const { result, rerender } = renderHook(() => useFlowDebugger(makeArgs()));
    await waitFor(() => expect(result.current.selectedRunId).toBe('run-1'));

    vi.mocked(useRunPolling).mockReturnValue({
      run: { run_id: 'run-1', status: 'crashed' } as never,
      nodeExecutions: [], isActive: false, loading: false, error: null, refresh: vi.fn(),
    });
    rerender();
    expect(message.warning).toHaveBeenCalledTimes(1);
    expect(message.warning).toHaveBeenCalledWith('Debug run failed');
  });

  it('setSelectedRunId syncs explicit selection to URL, auto-select does not', async () => {
    const syncRunIdToUrl = vi.fn();
    const { result } = renderHook(() => useFlowDebugger({ ...makeArgs(), syncRunIdToUrl }));
    await waitFor(() => expect(result.current.loading).toBe(false));
    expect(result.current.selectedRunId).toBe('run-1');
    expect(syncRunIdToUrl).not.toHaveBeenCalled();
    act(() => { result.current.setSelectedRunId('run-2'); });
    expect(result.current.selectedRunId).toBe('run-2');
    expect(syncRunIdToUrl).toHaveBeenCalledWith('run-2');
  });

  it('starting a debug run syncs the new run id to URL', async () => {
    vi.mocked(runLaunchApi.fetchProjects).mockResolvedValue([
      { id: 'p1', name: 'Proj', status: 'active', repositories: [{ alias: 'main' }] },
    ] as never);
    const syncRunIdToUrl = vi.fn();
    const { result } = renderHook(() => useFlowDebugger({ ...makeArgs(), syncRunIdToUrl }));
    await waitFor(() => expect(result.current.loading).toBe(false));
    act(() => { result.current.setSelectedProjectId('p1'); });
    await act(async () => { await result.current.confirmRunDraft(); });
    expect(result.current.selectedRunId).toBe('run-2');
    expect(syncRunIdToUrl).toHaveBeenCalledWith('run-2');
  });

  it('preferredRunId from URL selects the matching run once the list loads', async () => {
    vi.mocked(debugApi.loadDebugRuns).mockResolvedValue([
      { run_id: 'run-1', status: 'completed' },
      { run_id: 'run-2', status: 'completed' },
    ] as never);
    const { result } = renderHook(() => useFlowDebugger({
      ...makeArgs(),
      route: { flowParam: 'my-flow', preferredRunId: 'run-2', baseFlowId: 'flow-1', flowIdIsCanonical: false },
    }));
    await waitFor(() => expect(result.current.loading).toBe(false));
    expect(result.current.selectedRunId).toBe('run-2');
  });

  it('external preferredRunId change re-selects the run without refetching flow data', async () => {
    vi.mocked(debugApi.loadDebugRuns).mockResolvedValue([
      { run_id: 'run-1', status: 'completed' },
      { run_id: 'run-2', status: 'completed' },
    ] as never);
    const args = makeArgs();
    const { result, rerender } = renderHook(
      ({ route }: { route: UseFlowDebuggerArgs['route'] }) => useFlowDebugger({ ...args, route }),
      { initialProps: { route: args.route } },
    );
    await waitFor(() => expect(result.current.loading).toBe(false));
    expect(result.current.selectedRunId).toBe('run-1');
    rerender({ route: { ...args.route, preferredRunId: 'run-2' } });
    await waitFor(() => expect(result.current.selectedRunId).toBe('run-2'));
    expect(flowApi.loadFlow).toHaveBeenCalledTimes(1);
  });
});
