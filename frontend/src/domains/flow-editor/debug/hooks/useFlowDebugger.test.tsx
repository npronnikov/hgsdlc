/**
 * Characterization-тест для useFlowDebugger.
 *
 * Предохранитель при разрезании god-хука на под-хуки (05-decision §2.1/R1): фиксирует
 * публичный контракт useFlowDebugger() и ключевые поведения (load flow/versions/projects,
 * run-draft). Должен оставаться зелёным после сплита — значит, контракт и поведение сохранены.
 *
 * Мокается транспорт (debug api, editor flow api) и useRunPolling (тестируется отдельно);
 * @shared/index-зависимости — стабы.
 */
import { describe, it, expect, vi, beforeEach } from 'vitest';
import { renderHook, act, waitFor } from '@testing-library/react';

vi.mock('../api/flowDebugApi', () => ({
  listProjectsForDebug: vi.fn(),
  loadDebugRuns: vi.fn(),
  startDebugRun: vi.fn(),
  retryRun: vi.fn(),
  stopRun: vi.fn(),
  recoverRun: vi.fn(),
  publishDraft: vi.fn(),
  applyVersionToDraft: vi.fn(),
}));

vi.mock('../../editor/api/flowApi', () => ({
  loadFlow: vi.fn(),
  fetchVersions: vi.fn(),
  fetchFlowVersion: vi.fn(),
}));

// useRunPolling тестируется отдельно; здесь — детерминированный стаб.
vi.mock('./useRunPolling', () => ({
  useRunPolling: vi.fn(() => ({
    run: null,
    nodeExecutions: [],
    gates: [],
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
import * as flowApi from '../../editor/api/flowApi';
import { useRunPolling } from './useRunPolling';
import { useFlowDebugger } from './useFlowDebugger';
import type { UseFlowDebuggerArgs } from './useFlowDebugger';

const EXPECTED_KEYS = [
  'flow', 'versions', 'rawVersions', 'debugRuns', 'projects', 'debugCanonicalName',
  'draftVersion', 'hasDraft', 'selectedProjectId', 'selectedRunId', 'setSelectedRunId',
  'run', 'nodeExecutions', 'isActive', 'refresh', 'loading', 'loadError', 'starting',
  'stopping', 'recovering', 'publishing', 'applyingVersion', 'runIsActive', 'runCompleted',
  'runFailed', 'hasPublicationRequest', 'publishLabel', 'releaseLabel', 'runDraftModalOpen',
  'setRunDraftModalOpen', 'runDraftRequiredEnvVars', 'runDraftForm', 'runDraftPublishMode',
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
    vi.mocked(debugApi.listProjectsForDebug).mockResolvedValue([
      { id: 'p1', name: 'Proj' },
    ] as never);
    vi.mocked(debugApi.loadDebugRuns).mockResolvedValue([
      { run_id: 'run-1', status: 'completed' },
    ] as never);
    vi.mocked(debugApi.startDebugRun).mockResolvedValue({ run_id: 'run-2' } as never);
    vi.mocked(debugApi.retryRun).mockResolvedValue(undefined);
    vi.mocked(debugApi.stopRun).mockResolvedValue(undefined);
    vi.mocked(debugApi.recoverRun).mockResolvedValue(undefined);
    vi.mocked(debugApi.publishDraft).mockResolvedValue(undefined as never);
    vi.mocked(debugApi.applyVersionToDraft).mockResolvedValue(undefined as never);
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
    expect(debugApi.listProjectsForDebug).toHaveBeenCalled();
    expect(result.current.flow).toMatchObject({ canonical_name: 'my-flow@1.0' });
    expect(result.current.versions).toHaveLength(2);
    expect(result.current.projects).toEqual([{ id: 'p1', name: 'Proj' }]);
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
      nodeExecutions: [], gates: [], isActive: false, loading: false, error: null, refresh,
    });
    const { result } = renderHook(() => useFlowDebugger(makeArgs()));
    await waitFor(() => expect(result.current.selectedRunId).toBe('run-1'));
    await act(async () => { await result.current.retryRunAction(); });
    expect(debugApi.retryRun).toHaveBeenCalledWith('run-1');
    expect(refresh).toHaveBeenCalled();
  });
});
