// Слитный сьют: 2 исходных файлов (рецепт merge-suites v2 + канонический мок-харнесс).

import { describe, it, expect, vi, beforeEach } from 'vitest';
import { renderHook, act, waitFor } from '@testing-library/react';
import type { PropsWithChildren } from 'react';
import { streamSseEvents } from '@shared/api/sse';
import { RunEventSessionContext } from '@shared/auth/RunEventSessionContext';
import * as debugApi from '../api/flowDebugApi';
import type { DebugContinuationOperation } from '../api/flowDebugApi';
import * as flowApi from '@domains/runtime/flow-editor/api/flowApi';
import type { FlowApiResponse } from '@domains/runtime/flow-editor/api/flowApi';
import { useDraftYaml } from './useDraftYaml';
import * as runConsoleApi from '@domains/runtime/run-console';
import * as runLaunchApi from '@domains/runtime/run-launch';
import { useRunPolling } from '@domains/runtime/run-detail';
import { useFlowDebugger } from './useFlowDebugger';
import type { UseFlowDebuggerArgs } from './useFlowDebugger';
import { ApiRequestError, message } from '@shared/index';

// Канонический мок-харнесс flow-debug/hooks (конфликтные модули исходников объединены).
// '../api/flowDebugApi' — union голых vi.fn: saveFlow (useDraftYaml) + loadDebugRuns/
// startDebugRun/publishDraft/applyVersionToDraft (useFlowDebugger); других value-импортов
// из этого модуля в группе нет, семантику задаёт beforeEach каждого describe.
// flowApi — importActual-spread: buildDraftSaveBody обязан остаться настоящим
// (useDraftYaml пинит контракт save-body), loadFlow/fetchVersions/fetchFlowVersion — vi.fn.
// '@shared/index' — spread actual + message-заглушки + isFormValidationError: () => false
// (union обеих фабрик исходников; на plain Error реальная проверка тоже даёт false).

vi.mock('../api/flowDebugApi', () => ({
  saveFlow: vi.fn(),
  loadDebugRuns: vi.fn(),
  startDebugRun: vi.fn(),
  publishDraft: vi.fn(),
  applyVersionToDraft: vi.fn(),
  getDebugContinuationOptions: vi.fn(),
  getCurrentDebugContinuation: vi.fn(),
  postDebugContinuation: vi.fn(),
  retryDebugContinuation: vi.fn(),
}));
vi.mock('@shared/api/sse', async () => ({ ...await vi.importActual('@shared/api/sse'), streamSseEvents: vi.fn() }));

vi.mock('@domains/runtime/flow-editor/api/flowApi', async () => {
  const actual = await vi.importActual<typeof import('@domains/runtime/flow-editor/api/flowApi')>('@domains/runtime/flow-editor/api/flowApi');
  return {
    ...actual,
    loadFlow: vi.fn(),
    fetchVersions: vi.fn(),
    fetchFlowVersion: vi.fn(),
  };
});

vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  return {
    ...actual,
    message: { ...actual.message, error: vi.fn(), warning: vi.fn(), success: vi.fn(), errorFrom: vi.fn() },
    isFormValidationError: () => false,
  };
});

vi.mock('@domains/runtime/run-console', () => ({
  cancelRun: vi.fn(),
  retryRun: vi.fn(),
  recoverRun: vi.fn(),
}));
vi.mock('@domains/runtime/run-launch', () => ({
  fetchProjects: vi.fn(),
}));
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

describe('useDraftYaml.test', () => {
/**
 * Тест-пин контракта save-body (план 0.4): POST /flows/:id/save из DraftYamlEditor
 * обязан нести метаданные загруженной версии + base_version + resource_version —
 * иначе FlowService.save молча зануляет метаданные, а major-draft ловит 409.
 *
 * Мокается транспорт (debug api, editor flow api); @shared/index-зависимости — стабы.
 */


const versionResponse: FlowApiResponse = {
  flow_id: 'flow-1',
  flow_yaml: 'initial: yaml',
  coding_agent: 'claude',
  team_code: 'team-a',
  platform_code: 'hgsdlc',
  tags: ['infra'],
  flow_kind: 'build',
  risk_level: 'low',
  scope: 'team',
  lifecycle_status: 'draft',
  forked_from: 'flow-0@1.0',
  source_ref: 'main',
  source_path: 'flows/my-flow.yaml',
  version: '1.1',
  resource_version: 3,
};

describe('useDraftYaml — save-body contract', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    vi.mocked(flowApi.fetchFlowVersion).mockResolvedValue(versionResponse);
    vi.mocked(debugApi.saveFlow).mockResolvedValue(versionResponse);
  });

  it('save sends version metadata + base_version + resource_version in the POST body', async () => {
    const { result } = renderHook(() => useDraftYaml({
      baseFlowId: 'flow-1',
      draftVersion: { version: '1.1' },
    }));
    await waitFor(() => expect(result.current.loading).toBe(false));

    await act(async () => { await result.current.save(); });

    expect(debugApi.saveFlow).toHaveBeenCalledTimes(1);
    const [flowId, body] = vi.mocked(debugApi.saveFlow).mock.calls[0] ?? [];
    expect(flowId).toBe('flow-1');
    expect(body).toMatchObject({
      flow_id: 'flow-1',
      flow_yaml: 'initial: yaml',
      team_code: 'team-a',
      tags: ['infra'],
      risk_level: 'low',
      forked_from: 'flow-0@1.0',
      source_ref: 'main',
      source_path: 'flows/my-flow.yaml',
      base_version: '1.1',
      resource_version: 3,
      publish: false,
    });
  });

  it('second consecutive save posts the resource_version returned by the first save', async () => {
    vi.mocked(debugApi.saveFlow)
      .mockResolvedValueOnce({ ...versionResponse, resource_version: 4 })
      .mockResolvedValueOnce({ ...versionResponse, resource_version: 5 });
    const { result } = renderHook(() => useDraftYaml({
      baseFlowId: 'flow-1',
      draftVersion: { version: '1.1' },
    }));
    await waitFor(() => expect(result.current.loading).toBe(false));

    act(() => result.current.setYaml('edit-1'));
    await act(async () => { await result.current.save(); });
    act(() => result.current.setYaml('edit-2'));
    await act(async () => { await result.current.save(); });

    expect(debugApi.saveFlow).toHaveBeenCalledTimes(2);
    expect(vi.mocked(debugApi.saveFlow).mock.calls[0]?.[1]).toMatchObject({
      resource_version: 3,
      flow_yaml: 'edit-1',
    });
    expect(vi.mocked(debugApi.saveFlow).mock.calls[1]?.[1]).toMatchObject({
      resource_version: 4,
      flow_yaml: 'edit-2',
    });
  });

  it('keeps edits typed during save dirty and returns the confirmed version', async () => {
    let resolveSave!: (value: FlowApiResponse) => void;
    vi.mocked(debugApi.saveFlow).mockImplementationOnce(() => new Promise((resolve) => { resolveSave = resolve; }));
    const dirty = vi.fn();
    const { result } = renderHook(() => useDraftYaml({
      baseFlowId: 'flow-1', draftVersion: { version: '1.1' }, onDirtyChange: dirty,
    }));
    await waitFor(() => expect(result.current.loading).toBe(false));
    act(() => result.current.setYaml('submitted'));
    let saved!: Promise<unknown>;
    act(() => { saved = result.current.save(); });
    act(() => result.current.setYaml('later edit'));
    await act(async () => { resolveSave({ ...versionResponse, resource_version: 4 }); await saved; });
    expect(await saved).toEqual({ success: true, resourceVersion: 4 });
    expect(result.current.yaml).toBe('later edit');
    expect(result.current.savedYaml).toBe('submitted');
    expect(dirty).toHaveBeenLastCalledWith(true);
  });

  it('reports failed save without confirming draft', async () => {
    vi.mocked(debugApi.saveFlow).mockRejectedValueOnce(new Error('save failed'));
    const { result } = renderHook(() => useDraftYaml({ baseFlowId: 'flow-1', draftVersion: { version: '1.1' } }));
    await waitFor(() => expect(result.current.loading).toBe(false));
    let saved: unknown;
    await act(async () => { saved = await result.current.save(); });
    expect(saved).toEqual({ success: false });
  });

  it('save sends the edited yaml after setYaml', async () => {
    const { result } = renderHook(() => useDraftYaml({
      baseFlowId: 'flow-1',
      draftVersion: { version: '1.1' },
    }));
    await waitFor(() => expect(result.current.loading).toBe(false));

    act(() => result.current.setYaml('edited: yaml'));
    await act(async () => { await result.current.save(); });

    expect(vi.mocked(debugApi.saveFlow).mock.calls[0]?.[1]).toMatchObject({
      flow_yaml: 'edited: yaml',
    });
  });

  it('dirty-flag lifecycle: false after load, true on edit, false after save', async () => {
    const onDirtyChange = vi.fn();
    const { result } = renderHook(() => useDraftYaml({
      baseFlowId: 'flow-1',
      draftVersion: { version: '1.1' },
      onDirtyChange,
    }));
    await waitFor(() => expect(result.current.loading).toBe(false));
    await waitFor(() => expect(onDirtyChange).toHaveBeenLastCalledWith(false));

    act(() => result.current.setYaml('edited: yaml'));
    await waitFor(() => expect(onDirtyChange).toHaveBeenLastCalledWith(true));

    await act(async () => { await result.current.save(); });
    await waitFor(() => expect(onDirtyChange).toHaveBeenLastCalledWith(false));
  });

  it('failed save keeps the draft dirty', async () => {
    vi.mocked(debugApi.saveFlow).mockRejectedValueOnce(new Error('network down'));
    const onDirtyChange = vi.fn();
    const { result } = renderHook(() => useDraftYaml({
      baseFlowId: 'flow-1',
      draftVersion: { version: '1.1' },
      onDirtyChange,
    }));
    await waitFor(() => expect(result.current.loading).toBe(false));

    act(() => result.current.setYaml('edited: yaml'));
    await waitFor(() => expect(onDirtyChange).toHaveBeenLastCalledWith(true));

    await act(async () => { await result.current.save(); });
    expect(onDirtyChange).toHaveBeenLastCalledWith(true);
  });
});
});

describe('useFlowDebugger.test', () => {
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


// useRunPolling тестируется отдельно; здесь — детерминированный стаб.


const EXPECTED_KEYS = [
  'flow', 'versions', 'rawVersions', 'debugRuns', 'projects', 'debugCanonicalName',
  'draftVersion', 'hasDraft', 'selectedProjectId', 'selectedRunId', 'setSelectedRunId',
  'draftNodes', 'draftCompatibility',
  'run', 'nodeExecutions', 'isActive', 'refresh', 'loading', 'loadError', 'starting',
  'stopping', 'recovering', 'publishing', 'applyingVersion', 'runIsActive', 'runCompleted',
  'runFailed', 'runFailedNonRetryable', 'hasPublicationRequest', 'launchBlocked',
  'launchBlockReason', 'runDraftReposReady', 'runDraftRepoSelection',
  'publishLabel', 'releaseLabel', 'runDraftModalOpen',
  'setRunDraftModalOpen', 'runDraftRequiredEnvVars', 'runDraftEnvFields', 'runDraftForm',
  'selectedNodeId', 'setSelectedNodeId', 'selectedNodeExecutionId', 'setSelectedNodeExecutionId',
  'infoScope', 'setInfoScope', 'selectedNode', 'selectedNodeExec', 'latestNodeExecByNodeId',
  'setSelectedProjectId', 'projectNameById', 'breadcrumbProjectText', 'openRunDraftDialog',
  'confirmRunDraft', 'publishDraftAction', 'retryRunAction', 'stopRunAction', 'recoverRunAction',
  'refreshDebugRuns', 'handleVersionClick', 'handleNodeClick', 'handleTimelineSelectExec',
  'loadFlowData',
  'continuationNodeId', 'continuationOptions', 'continuationOperation', 'continuationLoading',
  'continuationSubmitting', 'openContinuation', 'closeContinuation', 'confirmContinuation',
  'retryContinuation', 'refreshContinuationOptions', 'draftSaveConfirmed',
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

/** Мультирепо-драфт: каждому алиасу — своя нода с project-путём «alias:docs/a.md». */
function multirepoDraftYaml(aliases: string[]): string {
  return [
    'multirepository: true',
    'nodes:',
    ...aliases.flatMap((alias, index) => [
      `  - id: n${index + 1}`,
      '    execution_context:',
      '      - scope: project',
      `        path: "${alias}:docs/a.md"`,
    ]),
  ].join('\n');
}

/** Активный проект с заданными репозиториями (по умолчанию двухрепо «Multi»). */
function makeProjects(aliases: string[] = ['a', 'b']): unknown[] {
  return [{
    id: 'p1',
    name: 'Multi',
    status: 'active',
    repositories: aliases.map((alias) => ({ alias })),
  }];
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
    vi.mocked(debugApi.getDebugContinuationOptions).mockResolvedValue({
      compatible: true, reason: null, changed_paths: [], draft_resource_version: 4,
      run_resource_version: 8, attempts: [],
    });
    vi.mocked(debugApi.getCurrentDebugContinuation).mockResolvedValue(null);
    vi.mocked(debugApi.postDebugContinuation).mockResolvedValue({
      operation_id: 'op-1', checkpoint_node_execution_id: 'attempt-a-2', status: 'COMMITTED', error: null,
    });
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

  it('refreshes the debug Run list in fallback and stops polling after the list snapshot', async () => {
    vi.useFakeTimers();
    let listConnection: Parameters<typeof streamSseEvents>[0] | undefined;
    let attempts = 0;
    vi.mocked(streamSseEvents).mockReset().mockImplementation((options) => {
      if (options.path.includes('debug_mode=true')) {
        if (++attempts === 1) return Promise.resolve('disabled');
        listConnection = options;
      }
      return new Promise((resolve) => options.signal.addEventListener('abort', () => resolve('closed'), { once: true }));
    });
    const wrapper = ({ children }: PropsWithChildren) => <RunEventSessionContext.Provider value="debug-list-session">{children}</RunEventSessionContext.Provider>;
    const { result, unmount } = renderHook(() => useFlowDebugger(makeArgs()), { wrapper });
    try {
      await act(async () => { await vi.advanceTimersByTimeAsync(0); });
      expect(result.current.debugRuns.map((run) => run.run_id)).toEqual(['run-1']);
      vi.mocked(debugApi.loadDebugRuns).mockResolvedValue([{ run_id: 'run-2', status: 'completed' }]);
      await act(async () => { await vi.advanceTimersByTimeAsync(10000); });
      expect(result.current.debugRuns.map((run) => run.run_id)).toEqual(['run-2']);
      expect(debugApi.loadDebugRuns).toHaveBeenLastCalledWith('my-flow@1.1', expect.any(AbortSignal));
      await act(async () => { await vi.advanceTimersByTimeAsync(62_000); });
      expect(listConnection).toBeDefined();
      act(() => listConnection!.onEvent({ event: 'run.snapshot', data: JSON.stringify({
        schemaVersion: 1, snapshotId: 'debug-snapshot', part: 0, complete: true, runs: [],
        counts: { total: 0, byStatus: {} },
      }) }));
      const calls = vi.mocked(debugApi.loadDebugRuns).mock.calls.length;
      expect(result.current.debugRuns).toEqual([]);
      await act(async () => { await vi.advanceTimersByTimeAsync(10_000); });
      expect(debugApi.loadDebugRuns).toHaveBeenCalledTimes(calls);
    } finally {
      unmount();
      vi.useRealTimers();
    }
  });

  it('posts the exact attempt after options load and restores current operation on mount', async () => {
    vi.mocked(debugApi.getCurrentDebugContinuation).mockResolvedValue({
      operation_id: 'op-0', checkpoint_node_execution_id: 'attempt-a-1', status: 'NEEDS_RESTORE', error: 'RESTORE_FAILED',
    });
    const { result } = renderHook(() => useFlowDebugger(makeArgs()));
    await waitFor(() => expect(result.current.selectedRunId).toBe('run-1'));
    await waitFor(() => expect(result.current.continuationOperation?.operation_id).toBe('op-0'));
    await act(async () => { await result.current.openContinuation('A'); });
    await act(async () => { await result.current.confirmContinuation('attempt-a-2'); });
    expect(debugApi.postDebugContinuation).toHaveBeenCalledWith('run-1', 'attempt-a-2', 4, 8);
  });

  it('checks compatibility after confirmed save version', async () => {
    const { result } = renderHook(() => useFlowDebugger(makeArgs()));
    await waitFor(() => expect(result.current.selectedRunId).toBe('run-1'));
    await act(async () => { await result.current.draftSaveConfirmed(5); });
    expect(debugApi.getDebugContinuationOptions).toHaveBeenCalledWith('run-1', undefined);
  });

  it('opens continuation only after an active run stops', async () => {
    vi.mocked(useRunPolling).mockReturnValue({
      run: { run_id: 'run-1', status: 'running' }, nodeExecutions: [], isActive: true,
      loading: false, error: null, refresh: vi.fn(),
    } as never);
    vi.mocked(debugApi.getDebugContinuationOptions)
      .mockResolvedValue({ compatible: true, reason: null, changed_paths: [], draft_resource_version: 4, run_resource_version: 8,
        attempts: [{ node_execution_id: 'a-1', attempt_no: 1, status: 'FAILED', started_at: null, pre_attempt_sha: 'abc', available: true, reason: null }],
      });
    const { result, rerender } = renderHook(() => useFlowDebugger(makeArgs()));
    await waitFor(() => expect(result.current.selectedRunId).toBe('run-1'));
    await act(async () => { await result.current.openContinuation('A'); });
    expect(result.current.continuationNodeId).toBeNull();
    expect(debugApi.getDebugContinuationOptions).not.toHaveBeenCalledWith('run-1', 'A');
    await act(async () => { await result.current.stopRunAction(); });
    vi.mocked(useRunPolling).mockReturnValue({
      run: { run_id: 'run-1', status: 'cancelled' }, nodeExecutions: [], isActive: false,
      loading: false, error: null, refresh: vi.fn(),
    } as never);
    rerender();
    await act(async () => { await result.current.openContinuation('A'); });
    await waitFor(() => expect(result.current.continuationOptions?.attempts?.[0]?.available).toBe(true));
    await act(async () => { await result.current.confirmContinuation('a-1'); });
    expect(debugApi.postDebugContinuation).toHaveBeenCalledWith('run-1', 'a-1', 4, 8);
  });

  it.each(['NEEDS_RESTORE', 'PREPARED', 'RESTORING', 'NEEDS_DISPATCH'] as const)('retries a reloaded %s operation ID without choosing another checkpoint', async (status) => {
    vi.mocked(debugApi.getCurrentDebugContinuation).mockResolvedValue({
      operation_id: 'op-1', checkpoint_node_execution_id: 'a-2', status, error: 'CHECKPOINT_INVALID',
    });
    vi.mocked(debugApi.retryDebugContinuation).mockResolvedValue({
      operation_id: 'op-1', checkpoint_node_execution_id: 'a-2', status: 'COMMITTED', error: null,
    });
    const { result } = renderHook(() => useFlowDebugger(makeArgs()));
    await waitFor(() => expect(result.current.continuationOperation?.status).toBe(status));
    await act(async () => { await result.current.retryContinuation(); });
    expect(debugApi.retryDebugContinuation).toHaveBeenCalledWith('run-1', 'op-1');
    expect(debugApi.postDebugContinuation).not.toHaveBeenCalled();
    expect(result.current.continuationOperation?.status).toBe('COMMITTED');
  });

  it('ignores a late current-operation poll from a previously selected run', async () => {
    vi.mocked(debugApi.loadDebugRuns).mockResolvedValue([
      { run_id: 'run-a', status: 'running' }, { run_id: 'run-b', status: 'failed' },
    ]);
    vi.mocked(useRunPolling).mockReturnValue({
      run: { run_id: 'run-a', status: 'running' }, nodeExecutions: [], isActive: true,
      loading: false, error: null, refresh: vi.fn(),
    } as never);
    let resolveOldPoll!: (value: DebugContinuationOperation | null) => void;
    vi.mocked(debugApi.getCurrentDebugContinuation)
      .mockResolvedValueOnce({ operation_id: 'op-a', checkpoint_node_execution_id: 'a-1', status: 'RESTORING', error: null })
      .mockImplementationOnce(() => new Promise((resolve) => { resolveOldPoll = resolve; }))
      .mockResolvedValueOnce({ operation_id: 'op-b', checkpoint_node_execution_id: 'b-1', status: 'NEEDS_RESTORE', error: null });
    const { result } = renderHook(() => useFlowDebugger(makeArgs()));
    await waitFor(() => expect(result.current.selectedRunId).toBe('run-a'));
    await waitFor(() => expect(result.current.continuationOperation?.status).toBe('RESTORING'));
    await waitFor(() => expect(debugApi.getCurrentDebugContinuation).toHaveBeenCalledTimes(2), { timeout: 3500 });
    await act(async () => { result.current.setSelectedRunId('run-b'); });
    await waitFor(() => expect(result.current.continuationOperation?.operation_id).toBe('op-b'));
    await act(async () => { resolveOldPoll({ operation_id: 'op-a', checkpoint_node_execution_id: 'a-1', status: 'RESTORING', error: null }); });
    expect(result.current.continuationOperation?.operation_id).toBe('op-b');
  }, 10000);

  it('keeps COMMITTED after an earlier RESTORING poll resolves late', async () => {
    vi.mocked(useRunPolling).mockReturnValue({
      run: { run_id: 'run-1', status: 'running' }, nodeExecutions: [], isActive: true,
      loading: false, error: null, refresh: vi.fn(),
    } as never);
    let resolveOldPoll!: (value: DebugContinuationOperation | null) => void;
    vi.mocked(debugApi.getCurrentDebugContinuation)
      .mockResolvedValueOnce({ operation_id: 'op-1', checkpoint_node_execution_id: 'attempt-a-2', status: 'RESTORING', error: null })
      .mockImplementationOnce(() => new Promise((resolve) => { resolveOldPoll = resolve; }));
    vi.mocked(debugApi.retryDebugContinuation).mockResolvedValue({
      operation_id: 'op-1', checkpoint_node_execution_id: 'attempt-a-2', status: 'COMMITTED', error: null,
    });
    const { result } = renderHook(() => useFlowDebugger(makeArgs()));
    await waitFor(() => expect(result.current.selectedRunId).toBe('run-1'));
    await waitFor(() => expect(result.current.continuationOperation?.status).toBe('RESTORING'));
    await waitFor(() => expect(debugApi.getCurrentDebugContinuation).toHaveBeenCalledTimes(2), { timeout: 3500 });
    await act(async () => { await result.current.retryContinuation(); });
    expect(result.current.continuationOperation?.status).toBe('COMMITTED');
    await act(async () => { resolveOldPoll({ operation_id: 'op-1', checkpoint_node_execution_id: 'attempt-a-2', status: 'RESTORING', error: null }); });
    expect(result.current.continuationOperation?.status).toBe('COMMITTED');
  }, 10000);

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

  it('loads fresh env_fields when opening the draft form and clears removed declarations', async () => {
    const { result } = renderHook(() => useFlowDebugger(makeArgs()));
    await waitFor(() => expect(result.current.loading).toBe(false));
    const flowYaml = 'nodes: [{id: work, type: ai, instruction: "Use env.check_name"}]\n';
    vi.mocked(flowApi.fetchFlowVersion).mockResolvedValue({
      flow_yaml: flowYaml + 'env_fields: [{key: check_name, title: Название проверки, hint: Пример}]\n',
    } as never);
    await act(async () => { await result.current.openRunDraftDialog(); });
    expect(result.current.runDraftRequiredEnvVars).toEqual(['check_name']);
    expect(result.current.runDraftEnvFields).toEqual([{ key: 'check_name', title: 'Название проверки', hint: 'Пример' }]);
    act(() => { result.current.setRunDraftModalOpen(false); });
    vi.mocked(flowApi.fetchFlowVersion).mockResolvedValue({ flow_yaml: flowYaml } as never);
    await act(async () => { await result.current.openRunDraftDialog(); });
    expect(result.current.runDraftEnvFields).toBeUndefined();
    expect(result.current.runDraftRequiredEnvVars).toEqual(['check_name']);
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

  it('launchBlocked: жёсткие блоки только по проектным данным, мультирепо-проект больше не блокирует', async () => {
    vi.mocked(runLaunchApi.fetchProjects).mockResolvedValue([
      { id: 'p1', name: 'Proj', status: 'active', repositories: [{ alias: 'main' }] },
      {
        id: 'p2', name: 'Multi', status: 'active',
        repositories: [{ alias: 'a' }, { alias: 'b' }],
      },
    ] as never);
    const { result } = renderHook(() => useFlowDebugger(makeArgs()));
    await waitFor(() => expect(result.current.loading).toBe(false));
    // без выбранного проекта жёсткого репо-блока нет (кнопку гейтит !selectedProjectId)
    expect(result.current.launchBlocked).toBe(false);
    expect(result.current.launchBlockReason).toBeNull();
    act(() => { result.current.setSelectedProjectId('p1'); });
    expect(result.current.launchBlocked).toBe(false);

    // multirepository-драфт в одноколоночном проекте → жёсткий блок
    vi.mocked(flowApi.fetchFlowVersion).mockResolvedValue({
      flow_yaml: multirepoDraftYaml(['x']),
    } as never);
    await act(async () => { await result.current.loadFlowData(); });
    expect(result.current.launchBlocked).toBe(true);
    expect(result.current.launchBlockReason?.key).toBe('flowDebug.hintMultirepoDraftNeedsMultirepoProject');

    // мультирепо-проект + multirepo-драфт с покрывающими алиасами → запуск открыт
    act(() => { result.current.setSelectedProjectId('p2'); });
    await act(async () => { });
    expect(result.current.launchBlocked).toBe(false);
    expect(result.current.runDraftReposReady).toBe(true);

    // алиасов драфта больше, чем репо у ПРОЕКТА → жёсткий блок с числом в values
    vi.mocked(flowApi.fetchFlowVersion).mockResolvedValue({
      flow_yaml: multirepoDraftYaml(['x', 'y', 'z']),
    } as never);
    await act(async () => { await result.current.loadFlowData(); });
    expect(result.current.launchBlocked).toBe(true);
    expect(result.current.launchBlockReason).toEqual({
      key: 'flowDebug.hintFlowAliasesExceedRepositories',
      values: { needed: 3 },
    });

    // single-repo драфт в мультирепо-проекте → не блокируется (главное изменение против D5)
    vi.mocked(flowApi.fetchFlowVersion).mockResolvedValue({ flow_yaml: 'multirepository: false\n' } as never);
    await act(async () => { await result.current.loadFlowData(); });
    expect(result.current.launchBlocked).toBe(false);
    expect(result.current.runDraftReposReady).toBe(true);
  });

  it('пустой выбор репо — мягкий блок: кнопка жива, модалка открывается и самолечится дефолтом', async () => {
    vi.mocked(runLaunchApi.fetchProjects).mockResolvedValue(makeProjects() as never);
    const { result } = renderHook(() => useFlowDebugger(makeArgs()));
    await waitFor(() => expect(result.current.loading).toBe(false));
    act(() => { result.current.setSelectedProjectId('p1'); });
    await act(async () => { });
    expect(result.current.launchBlocked).toBe(false);
    // пользователь снёс все репо в модалке и отменил — застрявшего жёсткого блока нет
    act(() => { result.current.runDraftRepoSelection!.onSelectedRepositoryAliasesChange([]); });
    expect(result.current.launchBlocked).toBe(false);
    expect(result.current.runDraftReposReady).toBe(false);
    expect(result.current.launchBlockReason).toBeNull();
    // повторное открытие модалки лечит пустой выбор дефолтом «все репо проекта»
    await act(async () => { await result.current.openRunDraftDialog(); });
    expect(result.current.runDraftModalOpen).toBe(true);
    await act(async () => { });
    expect(result.current.runDraftRepoSelection?.selectedRepositoryAliases).toEqual(['a', 'b']);
    expect(result.current.runDraftReposReady).toBe(true);
  });

  it('сужение ниже числа алиасов драфта — мягкий блок маппинга, а не жёсткий блок кнопки', async () => {
    vi.mocked(runLaunchApi.fetchProjects).mockResolvedValue(makeProjects() as never);
    vi.mocked(flowApi.fetchFlowVersion).mockResolvedValue({
      flow_yaml: multirepoDraftYaml(['x', 'y']),
    } as never);
    const { result } = renderHook(() => useFlowDebugger(makeArgs()));
    await waitFor(() => expect(result.current.loading).toBe(false));
    act(() => { result.current.setSelectedProjectId('p1'); });
    await act(async () => { });
    expect(result.current.launchBlocked).toBe(false);
    // сузили до одного репо — алиасу y не хватает таргета: мягкий блок, кнопка жива
    act(() => { result.current.runDraftRepoSelection!.onSelectedRepositoryAliasesChange(['a']); });
    await act(async () => { });
    expect(result.current.launchBlocked).toBe(false);
    expect(result.current.runDraftReposReady).toBe(false);
    expect(result.current.runDraftRepoSelection?.missingFlowAliases).toEqual(['y']);
  });

  it('deselect/reselect репо: автодефолт маппинга сходится без дублей таргетов', async () => {
    vi.mocked(runLaunchApi.fetchProjects).mockResolvedValue(makeProjects() as never);
    vi.mocked(flowApi.fetchFlowVersion).mockResolvedValue({
      flow_yaml: multirepoDraftYaml(['x', 'y']),
    } as never);
    const { result } = renderHook(() => useFlowDebugger(makeArgs()));
    await waitFor(() => expect(result.current.loading).toBe(false));
    act(() => { result.current.setSelectedProjectId('p1'); });
    await act(async () => { });
    expect(result.current.runDraftRepoSelection?.effectiveMapping).toEqual({ x: 'a', y: 'b' });
    // сузили до одного репо — алиасу y не хватает таргета
    act(() => { result.current.runDraftRepoSelection!.onSelectedRepositoryAliasesChange(['a']); });
    await act(async () => { });
    expect(result.current.runDraftRepoSelection?.effectiveMapping).toEqual({ x: 'a' });
    expect(result.current.runDraftRepoSelection?.missingFlowAliases).toEqual(['y']);
    // вернули оба — автодефолт заполняет пропуск, дублей таргетов нет
    act(() => { result.current.runDraftRepoSelection!.onSelectedRepositoryAliasesChange(['a', 'b']); });
    await act(async () => { });
    expect(result.current.runDraftRepoSelection?.effectiveMapping).toEqual({ x: 'a', y: 'b' });
    expect(result.current.runDraftRepoSelection?.duplicateTargets).toEqual([]);
    expect(result.current.runDraftReposReady).toBe(true);
  });

  it('перегрузка loadFlowData (save драфта) не сбрасывает пользовательское сужение выбора', async () => {
    vi.mocked(runLaunchApi.fetchProjects).mockResolvedValue(makeProjects() as never);
    const { result } = renderHook(() => useFlowDebugger(makeArgs()));
    await waitFor(() => expect(result.current.loading).toBe(false));
    act(() => { result.current.setSelectedProjectId('p1'); });
    await act(async () => { });
    act(() => { result.current.runDraftRepoSelection!.onSelectedRepositoryAliasesChange(['b']); });
    // save драфта → loadFlowData → СВЕЖИЙ identity массива projects (как реальный фетч);
    // состав репо не менялся — пользовательское сужение обязано выжить
    vi.mocked(runLaunchApi.fetchProjects).mockResolvedValueOnce(makeProjects() as never);
    await act(async () => { await result.current.loadFlowData(); });
    expect(result.current.runDraftRepoSelection?.selectedRepositoryAliases).toEqual(['b']);
    expect(result.current.runDraftReposReady).toBe(true);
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

  it('жёсткий блок (multirepo draft, single-repo project): модалка открывается — проект можно сменить внутри', async () => {
    vi.mocked(runLaunchApi.fetchProjects).mockResolvedValue([
      { id: 'p1', name: 'Proj', status: 'active', repositories: [{ alias: 'main' }] },
    ] as never);
    vi.mocked(flowApi.fetchFlowVersion).mockResolvedValue({
      flow_yaml: multirepoDraftYaml(['x']),
    } as never);
    const { result } = renderHook(() => useFlowDebugger(makeArgs()));
    await waitFor(() => expect(result.current.loading).toBe(false));
    act(() => { result.current.setSelectedProjectId('p1'); });
    expect(result.current.launchBlocked).toBe(true);
    await act(async () => { await result.current.openRunDraftDialog(); });
    // блок виден алертом в модалке и гейтит OK, но не закрывает модалку
    expect(result.current.runDraftModalOpen).toBe(true);
    expect(result.current.launchBlocked).toBe(true);
  });

  it('сбой загрузки меты драфта не маскирует мультирепо: open пере-детектит, блок виден в открытой модалке', async () => {
    vi.mocked(runLaunchApi.fetchProjects).mockResolvedValue([
      { id: 'p1', name: 'Proj', status: 'active', repositories: [{ alias: 'main' }] },
    ] as never);
    // loadFlowData: сбой фетча драфта → draftIsMultirepository молча false (мисклассификация)
    vi.mocked(flowApi.fetchFlowVersion).mockRejectedValueOnce(new Error('boom') as never);
    const { result } = renderHook(() => useFlowDebugger(makeArgs()));
    await waitFor(() => expect(result.current.loading).toBe(false));
    act(() => { result.current.setSelectedProjectId('p1'); });
    // кнопка выглядела живой: жёсткие гейты считались по протухшей мете
    expect(result.current.launchBlocked).toBe(false);
    // open: драфт реально мультирепо → блок по свежим данным виден в модалке
    vi.mocked(flowApi.fetchFlowVersion).mockResolvedValue({
      flow_yaml: multirepoDraftYaml(['x']),
    } as never);
    await act(async () => { await result.current.openRunDraftDialog(); });
    expect(result.current.runDraftModalOpen).toBe(true);
    // и мета закоммичена: рендер-гейты теперь тоже видят мультирепо-драфт
    expect(result.current.launchBlocked).toBe(true);
    expect(result.current.launchBlockReason?.key).toBe('flowDebug.hintMultirepoDraftNeedsMultirepoProject');
  });

  it('сбой загрузки меты драфта: после пере-детекта модалка даёт строки маппинга, а не single-repo UI', async () => {
    vi.mocked(runLaunchApi.fetchProjects).mockResolvedValue(makeProjects() as never);
    vi.mocked(flowApi.fetchFlowVersion).mockRejectedValueOnce(new Error('boom') as never);
    const { result } = renderHook(() => useFlowDebugger(makeArgs()));
    await waitFor(() => expect(result.current.loading).toBe(false));
    act(() => { result.current.setSelectedProjectId('p1'); });
    await act(async () => { });
    expect(result.current.runDraftRepoSelection?.draftIsMultirepository).toBe(false);
    // open: драфт реально мультирепо → модалка открывается с маппингом, не с flow_repository_alias
    vi.mocked(flowApi.fetchFlowVersion).mockResolvedValue({
      flow_yaml: multirepoDraftYaml(['x', 'y']),
    } as never);
    await act(async () => { await result.current.openRunDraftDialog(); });
    expect(result.current.runDraftModalOpen).toBe(true);
    await act(async () => { });
    expect(result.current.runDraftRepoSelection?.draftIsMultirepository).toBe(true);
    expect(result.current.runDraftRepoSelection?.draftFlowAliases).toEqual(['x', 'y']);
    expect(result.current.runDraftReposReady).toBe(true);
  });

  it('рейс save → loadFlowData: open не перетирает свежую мету драфта протухшей', async () => {
    vi.mocked(runLaunchApi.fetchProjects).mockResolvedValue(makeProjects() as never);
    vi.mocked(flowApi.fetchFlowVersion).mockResolvedValue({ flow_yaml: 'multirepository: false\n' } as never);
    const { result } = renderHook(() => useFlowDebugger(makeArgs()));
    await waitFor(() => expect(result.current.loading).toBe(false));
    act(() => { result.current.setSelectedProjectId('p1'); });
    await act(async () => { });
    expect(result.current.runDraftRepoSelection?.draftIsMultirepository).toBe(false);

    // save драфта: версии стали 1.2 (multirepo), волна loadFlowData висит на projects
    vi.mocked(flowApi.fetchVersions).mockResolvedValue([
      { version: '1.0', status: 'published', canonical_name: 'my-flow@1.0' },
      { version: '1.2', status: 'DRAFT', canonical_name: 'my-flow@1.2', publication_status: 'none' },
    ] as never);
    let releaseProjects!: (projects: unknown) => void;
    vi.mocked(runLaunchApi.fetchProjects).mockReturnValue(new Promise((resolve) => {
      releaseProjects = resolve;
    }) as never);
    // фетч open-клика зависает — отпустим его ПОСЛЕ коммита свежей волны loadFlowData
    let releaseOpenFetch!: (flow: unknown) => void;
    vi.mocked(flowApi.fetchFlowVersion).mockImplementationOnce(() => new Promise((resolve) => {
      releaseOpenFetch = resolve;
    }) as never);
    vi.mocked(flowApi.fetchFlowVersion).mockResolvedValue({
      flow_yaml: multirepoDraftYaml(['x', 'y']),
    } as never);
    // Оба промиса стартуют синхронно без act: недо-await'нутый act держал бы
    // act-очередь React и блокировал последующие waitFor/act.
    const reload = result.current.loadFlowData();
    const opening = result.current.openRunDraftDialog();

    // loadFlowData докручивается и коммитит v1.2: multirepo-драфт с алиасами x, y
    releaseProjects(makeProjects());
    await act(async () => { await reload; });
    expect(result.current.runDraftRepoSelection?.draftIsMultirepository).toBe(true);
    expect(result.current.runDraftRepoSelection?.draftFlowAliases).toEqual(['x', 'y']);

    // open-фетч (запрошен по протухшему closure v1.1, single-repo YAML) отпущен
    releaseOpenFetch({ flow_yaml: 'multirepository: false\n' } as never);
    await act(async () => { await opening; });

    // протухшая мета НЕ перетёрла свежую: модалка не открылась, юзер предупреждён
    expect(result.current.runDraftModalOpen).toBe(false);
    expect(message.warning).toHaveBeenCalledWith('The draft changed while the dialog opened — choose New run again');
    expect(result.current.runDraftRepoSelection?.draftIsMultirepository).toBe(true);
    expect(result.current.runDraftRepoSelection?.draftFlowAliases).toEqual(['x', 'y']);
  });

  it('confirmRunDraft starts a debug run with the selected project and single alias', async () => {
    vi.mocked(runLaunchApi.fetchProjects).mockResolvedValue([
      { id: 'p1', name: 'Proj', status: 'active', repositories: [{ alias: 'main' }] },
    ] as never);
    const { result } = renderHook(() => useFlowDebugger(makeArgs()));
    await waitFor(() => expect(result.current.loading).toBe(false));
    act(() => { result.current.setSelectedProjectId('p1'); });
    // antd-форма без смонтированного <Form> не хранит значения — пиним api-контракт запуска
    const catalog = { schema_version: 1, profile_key: 'v1:' + 'a'.repeat(64), catalog_revision: 3 } as const;
    await act(async () => {
      await result.current.confirmRunDraft({
        available_models: [{ model_id: 'model-a' }], selected_model: 'model-a',
        defaulted_node_ids: [], unavailable_model_nodes: [], catalog,
      });
    });
    expect(debugApi.startDebugRun).toHaveBeenCalledWith(expect.objectContaining({
      projectId: 'p1',
      flowCanonicalName: 'my-flow@1.1',
      repositoryAliases: ['main'],
      modelCatalogConfirmation: catalog,
    }));
    const startArgs = vi.mocked(debugApi.startDebugRun).mock.calls[0]![0] as unknown as Record<string, unknown>;
    expect(startArgs).not.toHaveProperty('publishMode');
    expect(startArgs).not.toHaveProperty('workBranch');
    // single-repo драфт: без маппинга; flow_repository_alias — скрытый автодефолт (первый выбранный)
    expect(startArgs.repositoryAliasMapping).toBeUndefined();
    expect(startArgs.flowRepositoryAlias).toBe('main');
    expect(result.current.selectedRunId).toBe('run-2');
  });

  it('refreshes model preflight after the server rejects an obsolete confirmation', async () => {
    vi.mocked(runLaunchApi.fetchProjects).mockResolvedValue([
      { id: 'p1', name: 'Proj', status: 'active', repositories: [{ alias: 'main' }] },
    ] as never);
    vi.mocked(debugApi.startDebugRun).mockRejectedValueOnce(
      new ApiRequestError('Catalog changed', 'RUN_MODEL_CONFIRMATION_STALE', [], 409),
    );
    const refreshModels = vi.fn();
    const { result } = renderHook(() => useFlowDebugger(makeArgs()));
    await waitFor(() => expect(result.current.loading).toBe(false));
    act(() => { result.current.setSelectedProjectId('p1'); });

    await act(async () => { await result.current.confirmRunDraft(null, refreshModels); });

    expect(refreshModels).toHaveBeenCalledOnce();
    expect(message.errorFrom).toHaveBeenCalled();
  });

  it('confirmRunDraft sends default alias mapping for a multirepo draft in a multirepo project', async () => {
    vi.mocked(runLaunchApi.fetchProjects).mockResolvedValue(makeProjects() as never);
    vi.mocked(flowApi.fetchFlowVersion).mockResolvedValue({
      flow_yaml: multirepoDraftYaml(['x', 'y']),
    } as never);
    const { result } = renderHook(() => useFlowDebugger(makeArgs()));
    await waitFor(() => expect(result.current.loading).toBe(false));
    act(() => { result.current.setSelectedProjectId('p1'); });
    await act(async () => { });
    expect(result.current.runDraftRepoSelection).not.toBeNull();
    expect(result.current.runDraftReposReady).toBe(true);
    await act(async () => { await result.current.confirmRunDraft(); });
    expect(debugApi.startDebugRun).toHaveBeenCalledWith(expect.objectContaining({
      projectId: 'p1',
      repositoryAliases: ['a', 'b'],
      // дефолтное назначение: flow alias → первый свободный репозиторий
      repositoryAliasMapping: { x: 'a', y: 'b' },
      flowRepositoryAlias: undefined,
    }));
  });

  it('confirmRunDraft sends flow_repository_alias (hidden default = first selected) for a single-repo draft', async () => {
    vi.mocked(runLaunchApi.fetchProjects).mockResolvedValue(makeProjects() as never);
    const { result } = renderHook(() => useFlowDebugger(makeArgs()));
    await waitFor(() => expect(result.current.loading).toBe(false));
    act(() => { result.current.setSelectedProjectId('p1'); });
    await act(async () => { });
    await act(async () => { await result.current.confirmRunDraft(); });
    expect(debugApi.startDebugRun).toHaveBeenCalledWith(expect.objectContaining({
      repositoryAliases: ['a', 'b'],
      repositoryAliasMapping: undefined,
      flowRepositoryAlias: 'a',
    }));
  });

  it('soft block: пустой выбор репозиториев держит запуск с ошибкой и не стартует ран', async () => {
    vi.mocked(runLaunchApi.fetchProjects).mockResolvedValue(makeProjects() as never);
    const { result } = renderHook(() => useFlowDebugger(makeArgs()));
    await waitFor(() => expect(result.current.loading).toBe(false));
    act(() => { result.current.setSelectedProjectId('p1'); });
    await act(async () => { });
    expect(result.current.launchBlocked).toBe(false);
    act(() => { result.current.runDraftRepoSelection!.onSelectedRepositoryAliasesChange([]); });
    expect(result.current.runDraftReposReady).toBe(false);
    await act(async () => { await result.current.confirmRunDraft(); });
    expect(message.error).toHaveBeenCalledWith('Fix the repository selection before starting');
    expect(debugApi.startDebugRun).not.toHaveBeenCalled();
  });

  it('project switch resets the repository selection', async () => {
    vi.mocked(runLaunchApi.fetchProjects).mockResolvedValue([
      { id: 'p1', name: 'Multi', status: 'active', repositories: [{ alias: 'a' }, { alias: 'b' }] },
      { id: 'p2', name: 'Other', status: 'active', repositories: [{ alias: 'c' }] },
    ] as never);
    const { result } = renderHook(() => useFlowDebugger(makeArgs()));
    await waitFor(() => expect(result.current.loading).toBe(false));
    act(() => { result.current.setSelectedProjectId('p1'); });
    await act(async () => { });
    // сузили выбор до одного репозитория
    act(() => { result.current.runDraftRepoSelection!.onSelectedRepositoryAliasesChange(['b']); });
    expect(result.current.runDraftRepoSelection?.selectedRepositoryAliases).toEqual(['b']);
    act(() => { result.current.setSelectedProjectId('p2'); });
    await act(async () => { });
    expect(result.current.runDraftRepoSelection).toBeNull(); // p2 одноколоночный — секции нет
    expect(result.current.launchBlocked).toBe(false);
    expect(result.current.runDraftReposReady).toBe(true);
    act(() => { result.current.setSelectedProjectId('p1'); });
    await act(async () => { });
    expect(result.current.runDraftRepoSelection?.selectedRepositoryAliases).toEqual(['a', 'b']);
  });

  it('single-repo драфт, сужение до 1 репо: payload берёт выбранный репозиторий', async () => {
    vi.mocked(runLaunchApi.fetchProjects).mockResolvedValue(makeProjects() as never);
    const { result } = renderHook(() => useFlowDebugger(makeArgs()));
    await waitFor(() => expect(result.current.loading).toBe(false));
    act(() => { result.current.setSelectedProjectId('p1'); });
    await act(async () => { });
    act(() => { result.current.runDraftRepoSelection!.onSelectedRepositoryAliasesChange(['b']); });
    await act(async () => { });
    expect(result.current.runDraftReposReady).toBe(true);
    await act(async () => { await result.current.confirmRunDraft(); });
    expect(debugApi.startDebugRun).toHaveBeenCalledWith(expect.objectContaining({
      repositoryAliases: ['b'],
      repositoryAliasMapping: undefined,
      flowRepositoryAlias: 'b',
    }));
  });

  it('смена состава репо проекта (тот же id) сбрасывает выбор на полный набор', async () => {
    vi.mocked(runLaunchApi.fetchProjects).mockResolvedValue(makeProjects() as never);
    const { result } = renderHook(() => useFlowDebugger(makeArgs()));
    await waitFor(() => expect(result.current.loading).toBe(false));
    act(() => { result.current.setSelectedProjectId('p1'); });
    await act(async () => { });
    act(() => { result.current.runDraftRepoSelection!.onSelectedRepositoryAliasesChange(['b']); });
    // проекту добавили репозиторий 'c': сигнатура сменилась → выбор сброшен дефолтом
    vi.mocked(runLaunchApi.fetchProjects).mockResolvedValue(makeProjects(['a', 'b', 'c']) as never);
    await act(async () => { await result.current.loadFlowData(); });
    await act(async () => { });
    expect(result.current.runDraftRepoSelection?.selectedRepositoryAliases).toEqual(['a', 'b', 'c']);
    expect(result.current.runDraftReposReady).toBe(true);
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

  it('syncs both automatic and explicit run selections to URL', async () => {
    const syncRunIdToUrl = vi.fn();
    const { result } = renderHook(() => useFlowDebugger({ ...makeArgs(), syncRunIdToUrl }));
    await waitFor(() => expect(result.current.loading).toBe(false));
    expect(result.current.selectedRunId).toBe('run-1');
    expect(syncRunIdToUrl).toHaveBeenCalledWith('run-1');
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
});
