// Слитный сьют: 3 исходных файлов (рецепт merge-suites v2 + канонический мок-харнесс).

import type { ComponentType, JSX } from 'react';
import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { GraphCenterPanel } from './GraphCenterPanel';
import type { GraphCenterPanelProps } from './GraphCenterPanel';
import { RunDraftModal } from './RunDraftModal';
import type { RunDraftModalProps } from './RunDraftModal';
import { MemoryRouter, useLocation } from 'react-router-dom';
import * as debugApi from '../api/flowDebugApi';
import { buildFlowDebugChanges, derivePageContext } from '@domains/assistant/model';
import * as flowApi from '@domains/runtime/flow-editor/api/flowApi';
import * as runLaunchApi from '@domains/runtime/run-launch';
import * as runConsoleApi from '@domains/runtime/run-console';
import { useRunPolling } from '@domains/runtime/run-detail';
import { TESTIDS } from '@shared/index';
import { FlowDebuggerPage } from './FlowDebuggerPage';
import { FlowDebuggerHeader } from './FlowDebuggerHeader';
import type { FlowDebuggerHeaderProps } from './FlowDebuggerHeader';
import type { PolledRunLike as RunLike } from '@domains/runtime/run-detail';
import { Form, Modal } from 'antd';
import type { FlowDebugLaunchBlock, RunDraftRepoSelection } from '../hooks/useFlowDebugger';

// Канонический мок-харнесс flow-debug/ui (конфликтные модули исходников объединены).
// '@domains/runtime/run-detail' — union двух семантик исходников: стаб-компоненты
// HumanGatePanel/RunCodeEditor с keep-alive-пробами (GraphCenterPanel-сьют) +
// vi.fn(useRunPolling) с нейтральным run:null (FlowDebuggerPage-сьют через useFlowDebugger).
// GraphCenterPanel/RunDraftModal — сменные компоненты (holder-паттерн): по умолчанию
// заглушка для FlowDebuggerPage-сьюта; их собственные describe сбрасывают holder в null
// и рендерят настоящий компонент.

const keepAliveProbe = vi.hoisted(() => ({ humanGatePanelMounts: 0, consoleTabMounts: 0 }));
vi.mock('@domains/runtime/run-detail', async () => {
  const { useEffect, useState } = await import('react');
  return {
    HumanGatePanel: ({ runId, gateId }: { runId?: string | null; gateId?: string | null }) => {
      useEffect(() => {
        keepAliveProbe.humanGatePanelMounts += 1;
      }, []);
      // Локальный стейт как у useGateBuffer: keep-alive обязан сохранять его
      // между табами, а не только избегать ремоунта.
      const [draft, setDraft] = useState('');
      return (
        <div>
          <div>Human gate panel {String(gateId)}</div>
          <input
            aria-label="gate rework draft"
            value={draft}
            onChange={(event) => setDraft(event.target.value)}
          />
          <span data-testid="gate-run-id">{String(runId)}</span>
        </div>
      );
    },
    // ConsoleTab импортирует RunCodeEditor из того же модуля.
    RunCodeEditor: () => {
      useEffect(() => {
        keepAliveProbe.consoleTabMounts += 1;
      }, []);
      return <div>Run code editor</div>;
    },
    useRunPolling: vi.fn(() => ({
      run: null,
      nodeExecutions: [],
      isActive: false,
      loading: false,
      error: null,
      refresh: vi.fn(),
    })),
  };
});

const graphCenterMock = vi.hoisted(() => ({ Component: null as null | ComponentType<GraphCenterPanelProps> }));
vi.mock('./GraphCenterPanel', async () => {
  const actual = await vi.importActual<typeof import('./GraphCenterPanel')>('./GraphCenterPanel');
  return {
    ...actual,
    GraphCenterPanel: (props: GraphCenterPanelProps) => {
      const Stub = graphCenterMock.Component ?? actual.GraphCenterPanel;
      return <Stub {...props} />;
    },
  };
});

const runDraftModalMock = vi.hoisted(() => ({ Component: null as null | ComponentType<RunDraftModalProps> }));
vi.mock('./RunDraftModal', async () => {
  const actual = await vi.importActual<typeof import('./RunDraftModal')>('./RunDraftModal');
  return {
    ...actual,
    RunDraftModal: (props: RunDraftModalProps) => {
      const Stub = runDraftModalMock.Component ?? actual.RunDraftModal;
      return <Stub {...props} />;
    },
  };
});

beforeEach(() => {
  graphCenterMock.Component = () => <div>graph-center</div>;
  runDraftModalMock.Component = () => <div>run-draft-modal</div>;
});

vi.mock('../api/flowDebugApi', () => ({
  loadDebugRuns: vi.fn(),
  startDebugRun: vi.fn(),
  publishDraft: vi.fn(),
  applyVersionToDraft: vi.fn(),
  getDebugContinuationOptions: vi.fn(),
  getCurrentDebugContinuation: vi.fn(),
  postDebugContinuation: vi.fn(),
  retryDebugContinuation: vi.fn(),
}));
vi.mock('@domains/runtime/run-console', () => ({
  cancelRun: vi.fn(),
  retryRun: vi.fn(),
  recoverRun: vi.fn(),
}));
vi.mock('@domains/runtime/run-launch', () => ({
  fetchProjects: vi.fn(),
  useRunModelPreflight: () => ({ data: null, loading: false, error: null, ready: false, retry: vi.fn() }),
  useMcpPreflight: () => ({ issues: [], loading: false, error: null, ready: true }),
  useExternalGatePreflight: () => ({
    nodes: [], loading: false, error: null, resolvedFor: null, launchable: true, retry: vi.fn(),
  }),
  externalGateLaunchReady: () => true,
  ExternalGateSection: () => null,
  McpPreflightSection: () => null,
  UserFilesUploadControl: () => <div>file attachments</div>,
  userFilesValidator: () => ({ validator: async () => undefined }),
}));
vi.mock('@domains/runtime/flow-editor/api/flowApi', () => ({
  loadFlow: vi.fn(),
  fetchVersions: vi.fn(),
  fetchFlowVersion: vi.fn(),
}));
vi.mock('@app/shell', () => ({
  HeaderActionsPortal: ({ children }: { children: JSX.Element | JSX.Element[] }) => <>{children}</>,
  HeaderBreadcrumbChipsPortal: ({ children }: { children: JSX.Element | JSX.Element[] }) => <>{children}</>,
}));
vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  return {
    ...actual,
    useThemeMode: () => ({ isDark: false }),
    getMonacoThemeName: () => 'vs',
    useFullscreen: () => [false, vi.fn()],
    message: { ...actual.message, error: vi.fn(), warning: vi.fn(), success: vi.fn(), errorFrom: vi.fn() },
  };
});
vi.mock('./ExecutionInfoPanel', () => ({ ExecutionInfoPanel: () => <div>info-panel</div> }));
vi.mock('./TimelineSidePanel', () => ({ TimelineSidePanel: () => <div>timeline</div> }));
vi.mock('@domains/runtime/flow-graph', () => ({
  LiveGraph: () => <div>Live graph</div>,
}));
vi.mock('./DraftsTab', () => ({
  DraftsTab: () => <div>Drafts tab</div>,
}));
vi.mock('./RunDebugTab', () => ({
  RunDebugTab: () => <div>Run debug tab</div>,
}));

describe('FlowDebuggerPage.test', () => {
/**
 * FlowDebuggerPage — URL-синхронизация выбора run: клик пишет ?runId=
 * (replace, прочие params сохраняются).
 * Авто-выбор первого рана при загрузке URL не трогает.
 */


function LocationProbe({ captured }: { captured: { current: string | null } }): null {
  const location = useLocation();
  captured.current = location.search;
  return null;
}

function renderPage(initialEntry: string, captured: { current: string | null }): void {
  render(
    <MemoryRouter initialEntries={[initialEntry]}>
      <FlowDebuggerPage />
      <LocationProbe captured={captured} />
    </MemoryRouter>,
  );
}

function searchParam(captured: { current: string | null }, key: string): string | null {
  return new URLSearchParams(captured.current || '').get(key);
}

describe('FlowDebuggerPage — URL sync of panel selections', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    vi.mocked(useRunPolling).mockReset().mockReturnValue({
      run: null, nodeExecutions: [], isActive: false, loading: false, error: null, refresh: vi.fn(),
    } as never);
    vi.mocked(flowApi.loadFlow).mockResolvedValue({ canonical_name: 'my-flow@1.0' } as never);
    vi.mocked(flowApi.fetchVersions).mockResolvedValue([
      { version: '1.0', status: 'published', canonical_name: 'my-flow@1.0' },
      { version: '1.1', status: 'DRAFT', canonical_name: 'my-flow@1.1', publication_status: 'none' },
    ] as never);
    vi.mocked(flowApi.fetchFlowVersion).mockResolvedValue({ flow_yaml: '' } as never);
    vi.mocked(runLaunchApi.fetchProjects).mockResolvedValue([] as never);
    vi.mocked(debugApi.loadDebugRuns).mockResolvedValue([
      { run_id: 'run-1', status: 'completed' },
      { run_id: 'run-2', status: 'completed' },
    ] as never);
    vi.mocked(debugApi.getCurrentDebugContinuation).mockResolvedValue(null);
    vi.mocked(debugApi.getDebugContinuationOptions).mockResolvedValue({
      compatible: true, reason: null, changed_paths: [], draft_resource_version: 4, run_resource_version: 8,
    });
  });

  afterEach(() => { vi.restoreAllMocks(); });

  it('keeps the assistant URL context in sync with automatic and explicit run selection', async () => {
    const captured: { current: string | null } = { current: null };
    renderPage('/flow-debug?flowId=my-flow&keep=1', captured);
    const rows = await waitFor(() => screen.getAllByTestId(TESTIDS.flowDebug.runsRow));
    expect(rows).toHaveLength(2);
    await waitFor(() => expect(searchParam(captured, 'runId')).toBe('run-1'));
    await waitFor(() => expect(buildFlowDebugChanges(derivePageContext('/flow-debug', captured.current!))[0])
      .toMatchObject({ flowCanonicalName: 'my-flow@1.1', draftDirty: false }));
    expect(searchParam(captured, 'keep')).toBe('1');

    act(() => { rows[1]!.click(); });
    await waitFor(() => expect(searchParam(captured, 'runId')).toBe('run-2'));
    expect(searchParam(captured, 'keep')).toBe('1');
    expect(searchParam(captured, 'flowId')).toBe('my-flow');
  });

  it('restores the Run panel from an edge rail without remounting its content', async () => {
    renderPage('/flow-debug?flowId=my-flow', { current: null });
    const rows = await screen.findAllByTestId(TESTIDS.flowDebug.runsRow);
    fireEvent.click(screen.getByRole('button', { name: 'Collapse Run panel' }));
    expect(rows[0]).not.toBeVisible();
    const expand = screen.getByRole('button', { name: 'Expand Run panel' });
    expect(expand).toHaveFocus();
    fireEvent.click(expand);
    expect(screen.getAllByTestId(TESTIDS.flowDebug.runsRow)[0]).toBe(rows[0]);
    expect(rows[0]).toBeVisible();
  });

  it('clears a stale runId when the debugger has no runs', async () => {
    vi.mocked(debugApi.loadDebugRuns).mockResolvedValue([]);
    const captured: { current: string | null } = { current: null };
    renderPage('/flow-debug?flowId=my-flow&runId=deleted&keep=1', captured);
    await waitFor(() => expect(searchParam(captured, 'runId')).toBeNull());
    expect(searchParam(captured, 'keep')).toBe('1');
  });

  it('does not expose versions in Flow Debug', async () => {
    const captured: { current: string | null } = { current: null };
    renderPage('/flow-debug?flowId=my-flow', captured);
    await waitFor(() => screen.getAllByTestId(TESTIDS.flowDebug.runsRow));
    expect(document.querySelector('.debug-versions-card')).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /views/i })).not.toBeInTheDocument();
    expect(screen.queryByText('Versions')).not.toBeInTheDocument();
  });

  it('mounts with ?runId= preselected from URL', async () => {
    const captured: { current: string | null } = { current: null };
    renderPage('/flow-debug?flowId=my-flow&runId=run-2', captured);
    const rows = await waitFor(() => screen.getAllByTestId(TESTIDS.flowDebug.runsRow));
    expect(rows[1]!.className).toContain('debugger-run-item--selected');
    expect(rows[1]).toHaveClass('run-console-debug-exec-item', 'is-active');
    expect(rows[1]).toHaveAttribute('aria-pressed', 'true');
    expect(rows[0]).toHaveClass('run-console-debug-exec-item');
    expect(rows[0]).not.toHaveClass('is-active');
    expect(rows[0]).toHaveAttribute('aria-pressed', 'false');
    expect(document.querySelector('.debug-run-tabs-card .flow-debugger-panel-head')?.querySelectorAll('button')).toHaveLength(1);
    expect(searchParam(captured, 'runId')).toBe('run-2');
  });

  it('marks the Draft tab while its YAML has unsaved changes', async () => {
    graphCenterMock.Component = ({ tabs, onDraftDirtyChange }) => (
      <div>
        <div data-testid="draft-tab-label">{tabs.find((tab) => tab.key === 'edit')?.label}</div>
        <button onClick={() => onDraftDirtyChange(true)}>Edit YAML</button>
        <button onClick={() => onDraftDirtyChange(false)}>Confirm save</button>
      </div>
    );
    const captured: { current: string | null } = { current: null };
    renderPage('/flow-debug?flowId=my-flow', captured);
    await waitFor(() => screen.getByTestId('draft-tab-label'));
    expect(screen.getByTestId('draft-tab-label').querySelector('.debug-draft-unsaved-dot')).toBeNull();

    fireEvent.click(screen.getByRole('button', { name: 'Edit YAML' }));
    expect(screen.getByTestId('draft-tab-label').querySelector('.debug-draft-unsaved-dot')).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Confirm save' }));
    expect(screen.getByTestId('draft-tab-label').querySelector('.debug-draft-unsaved-dot')).toBeNull();
  });

  it('explains a saved incompatible draft from its tab badge', async () => {
    graphCenterMock.Component = ({ tabs }) => (
      <div data-testid="draft-tab-label">{tabs.find((tab) => tab.key === 'edit')?.label}</div>
    );
    vi.mocked(flowApi.fetchFlowVersion).mockResolvedValue({
      flow_yaml: 'nodes:\n  - id: A\n    title: Start\n    type: ai\n  - id: gate\n    title: Approval\n    type: external_gate\n  - id: B\n    title: Build\n    type: command\n',
    } as never);
    vi.mocked(useRunPolling).mockReturnValue({
      run: { run_id: 'run-1', status: 'cancelled', flow_snapshot: { nodes: [{ id: 'A', title: 'Start', type: 'ai' }] } },
      nodeExecutions: [], isActive: false, loading: false, error: null, refresh: vi.fn(),
    } as never);
    vi.mocked(debugApi.getDebugContinuationOptions).mockResolvedValue({
      compatible: false, reason: 'FLOW_CHANGED_NEW_RUN_REQUIRED',
      changed_paths: ['nodes[1]', 'nodes[2]', 'nodes[0].on_success.transition'],
      draft_resource_version: 5, run_resource_version: 8,
    });
    renderPage('/flow-debug?flowId=my-flow', { current: null });

    const badge = await screen.findByRole('button', { name: 'Why this draft is incompatible with the run' });
    expect(badge).toHaveTextContent('incompatible');
    fireEvent.click(badge);
    expect(await screen.findByText('Added external gates: Approval')).toBeInTheDocument();
    expect(screen.getByText('Added nodes: Build')).toBeInTheDocument();
    expect(screen.getByText('Transitions between nodes changed')).toBeInTheDocument();
    expect(screen.getByText('Technical details')).toBeInTheDocument();
    expect(screen.queryByText(/nodes\[1\], nodes\[2\]/)).not.toBeInTheDocument();
  });

  it('keeps panel visibility controls visually secondary to run actions', async () => {
    const captured: { current: string | null } = { current: null };
    renderPage('/flow-debug?flowId=my-flow', captured);
    await waitFor(() => screen.getAllByTestId(TESTIDS.flowDebug.runsRow));

    expect(screen.queryByRole('button', { name: /views/i })).not.toBeInTheDocument();
  });

  it('gives the right column to the execution timeline and switches the left panel to run details', async () => {
    const captured: { current: string | null } = { current: null };
    renderPage('/flow-debug?flowId=my-flow', captured);
    const rows = await waitFor(() => screen.getAllByTestId(TESTIDS.flowDebug.runsRow));
    const rightColumn = document.querySelector('.run-console-debug-right-column');
    expect(rightColumn?.textContent).toContain('timeline');
    expect(screen.getByRole('tab', { name: 'Runs' })).toHaveAttribute('aria-selected', 'true');

    fireEvent.click(rows[1]!);
    await waitFor(() => expect(screen.getByRole('tab', { name: 'Run' })).toHaveAttribute('aria-selected', 'true'));
    expect(document.querySelector('.run-console-debug-run-body')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('tab', { name: 'Runs' }));
    expect(screen.getAllByTestId(TESTIDS.flowDebug.runsRow)).toHaveLength(2);
  });

  it('opens the new run form directly when the selected run is inactive', async () => {
    runDraftModalMock.Component = ({ open }) => open ? <div data-testid="new-run-form" /> : null;
    const confirm = vi.spyOn(Modal, 'confirm');
    renderPage('/flow-debug?flowId=my-flow', { current: null });
    await waitFor(() => screen.getAllByTestId(TESTIDS.flowDebug.runsRow));

    fireEvent.click(screen.getByRole('button', { name: /Actions/i }));
    fireEvent.click(await screen.findByRole('menuitem', { name: /New run/i }));

    expect(await screen.findByTestId('new-run-form')).toBeInTheDocument();
    expect(confirm).not.toHaveBeenCalled();
  });

  it('stops an active run before opening the new run form', async () => {
    runDraftModalMock.Component = ({ open }) => open ? <div data-testid="new-run-form" /> : null;
    vi.mocked(debugApi.loadDebugRuns).mockResolvedValue([{ run_id: 'run-1', status: 'running' }] as never);
    vi.mocked(useRunPolling).mockReturnValue({
      run: { run_id: 'run-1', status: 'running' }, nodeExecutions: [], isActive: true,
      loading: false, error: null, refresh: vi.fn(),
    } as never);
    vi.mocked(runConsoleApi.cancelRun).mockResolvedValue(undefined);
    const confirm = vi.spyOn(Modal, 'confirm').mockReturnValue({ destroy: vi.fn(), update: vi.fn() } as never);
    renderPage('/flow-debug?flowId=my-flow', { current: null });
    await waitFor(() => screen.getByTestId(TESTIDS.flowDebug.runsRow));

    fireEvent.click(screen.getByRole('button', { name: /Actions/i }));
    fireEvent.click(await screen.findByRole('menuitem', { name: /New run/i }));

    expect(confirm).toHaveBeenCalledWith(expect.objectContaining({
      title: 'Stop the current run?',
      okText: 'Stop and start a new run',
    }));
    expect(runConsoleApi.cancelRun).not.toHaveBeenCalled();
    expect(screen.queryByTestId('new-run-form')).not.toBeInTheDocument();

    await act(async () => { await confirm.mock.calls[0]![0].onOk?.(); });
    expect(runConsoleApi.cancelRun).toHaveBeenCalledWith('run-1');
    expect(screen.getByTestId('new-run-form')).toBeInTheDocument();
  });

  it.each(['pending', 'failed'])('keeps the new run form closed when Stop is %s', async (outcome) => {
    runDraftModalMock.Component = ({ open }) => open ? <div data-testid="new-run-form" /> : null;
    vi.mocked(debugApi.loadDebugRuns).mockResolvedValue([{ run_id: 'run-1', status: 'running' }] as never);
    vi.mocked(useRunPolling).mockReturnValue({
      run: { run_id: 'run-1', status: 'running' }, nodeExecutions: [], isActive: true,
      loading: false, error: null, refresh: vi.fn(),
    } as never);
    const cancel = vi.mocked(runConsoleApi.cancelRun);
    if (outcome === 'pending') {
      cancel.mockResolvedValue({ status: 'stopping' });
    } else {
      cancel.mockRejectedValue(new Error('stop failed'));
    }
    const confirm = vi.spyOn(Modal, 'confirm').mockReturnValue({ destroy: vi.fn(), update: vi.fn() } as never);
    renderPage('/flow-debug?flowId=my-flow', { current: null });
    await waitFor(() => screen.getByTestId(TESTIDS.flowDebug.runsRow));

    fireEvent.click(screen.getByRole('button', { name: /Actions/i }));
    fireEvent.click(await screen.findByRole('menuitem', { name: /New run/i }));
    await act(async () => { await confirm.mock.calls[0]![0].onOk?.(); });

    expect(runConsoleApi.cancelRun).toHaveBeenCalledWith('run-1');
    expect(screen.queryByTestId('new-run-form')).not.toBeInTheDocument();
  });
});
});

it('disables continuation while the selected run is active', async () => {
  const onOpenRunDraft = vi.fn();
  const onStopRun = vi.fn();
  const onOpenContinuation = vi.fn();
  render(<MemoryRouter><FlowDebuggerHeader
    selectedProjectId="p1" selectedRunId="run-1" debugCanonicalName="my-flow" hasDraft
    baseFlowId="my-flow" draftPublishedEndState={false} runIsActive runCompleted={false}
    runFailed={false} runCrashed={false}
    canContinueFromNode starting={false} stopping={false} recovering={false} publishing={false}
    hasPublicationRequest={false} launchBlocked={false} launchBlockReason={null}
    publishLabel="Publish" releaseLabel="Release"
    onOpenRunDraft={onOpenRunDraft} onStopRun={onStopRun} onPublishDraft={vi.fn()}
    onRetryRun={vi.fn()} onRecoverRun={vi.fn()} onOpenContinuation={onOpenContinuation}
  /></MemoryRouter>);
  expect(screen.queryByRole('button', { name: 'Stop' })).not.toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: /Actions/i }));
  fireEvent.click(await screen.findByRole('menuitem', { name: /New run/i }));
  expect(onOpenRunDraft).toHaveBeenCalledOnce();
  fireEvent.click(screen.getByRole('button', { name: /Actions/i }));
  fireEvent.click(await screen.findByRole('menuitem', { name: /Stop/i }));
  expect(onStopRun).toHaveBeenCalledOnce();
  fireEvent.click(screen.getByRole('button', { name: /Actions/i }));
  const continueAction = await screen.findByRole('menuitem', { name: /Continue from selected node/i });
  expect(continueAction).toHaveAttribute('aria-disabled', 'true');
  fireEvent.click(continueAction);
  expect(onOpenContinuation).not.toHaveBeenCalled();
});

it('offers a new run inside Actions after the selected run stops', async () => {
  const onOpenRunDraft = vi.fn();
  const onOpenContinuation = vi.fn();
  render(<MemoryRouter><FlowDebuggerHeader
    selectedProjectId="p1" selectedRunId="run-1" debugCanonicalName="my-flow" hasDraft
    baseFlowId="my-flow" draftPublishedEndState={false} runIsActive={false} runCompleted={false}
    runFailed={false} runCrashed={false}
    canContinueFromNode starting={false} stopping={false} recovering={false} publishing={false}
    hasPublicationRequest={false} launchBlocked={false} launchBlockReason={null}
    publishLabel="Publish" releaseLabel="Release"
    onOpenRunDraft={onOpenRunDraft} onStopRun={vi.fn()} onPublishDraft={vi.fn()}
    onRetryRun={vi.fn()} onRecoverRun={vi.fn()} onOpenContinuation={onOpenContinuation}
  /></MemoryRouter>);
  expect(screen.queryByRole('button', { name: /New run/i })).not.toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: /Actions/i }));
  expect(await screen.findByRole('menuitem', { name: /Continue from selected node/i })).not.toHaveAttribute('aria-disabled', 'true');
  fireEvent.click(screen.getByRole('menuitem', { name: /New run/i }));
  expect(onOpenRunDraft).toHaveBeenCalledOnce();
  expect(onOpenContinuation).not.toHaveBeenCalled();
});

it('offers the first run through Actions when no run is selected', async () => {
  const onOpenRunDraft = vi.fn();
  render(<MemoryRouter><FlowDebuggerHeader
    selectedProjectId={null} selectedRunId={null} debugCanonicalName="my-flow" hasDraft
    baseFlowId="my-flow" draftPublishedEndState={false} runIsActive={false} runCompleted={false}
    runFailed={false} runCrashed={false}
    canContinueFromNode={false} starting={false} stopping={false} recovering={false} publishing={false}
    hasPublicationRequest={false} launchBlocked={false} launchBlockReason={null}
    publishLabel="Publish" releaseLabel="Release"
    onOpenRunDraft={onOpenRunDraft} onStopRun={vi.fn()} onPublishDraft={vi.fn()}
    onRetryRun={vi.fn()} onRecoverRun={vi.fn()} onOpenContinuation={vi.fn()}
  /></MemoryRouter>);
  fireEvent.click(screen.getByRole('button', { name: /Actions/i }));
  fireEvent.click(await screen.findByRole('menuitem', { name: /New run/i }));
  expect(onOpenRunDraft).toHaveBeenCalledOnce();
});

it('offers draft publication inside Actions only for a completed selected run', async () => {
  const onPublishDraft = vi.fn();
  const props: FlowDebuggerHeaderProps = {
    selectedProjectId: 'p1', selectedRunId: 'run-1', debugCanonicalName: 'my-flow',
    hasDraft: true, baseFlowId: 'my-flow', draftPublishedEndState: false,
    runIsActive: false, runCompleted: false, runFailed: false, runCrashed: false,
    canContinueFromNode: false, starting: false, stopping: false, recovering: false,
    publishing: false, hasPublicationRequest: false, launchBlocked: false,
    launchBlockReason: null,
    publishLabel: 'Publish minor version (1.1)',
    releaseLabel: 'Publish major version (2.0)',
    onOpenRunDraft: vi.fn(), onStopRun: vi.fn(), onPublishDraft,
    onRetryRun: vi.fn(), onRecoverRun: vi.fn(), onOpenContinuation: vi.fn(),
  };
  const { rerender } = render(<MemoryRouter><FlowDebuggerHeader {...props} /></MemoryRouter>);

  fireEvent.click(screen.getByRole('button', { name: /Actions/i }));
  expect(screen.queryByRole('menuitem', { name: /Publication/ })).not.toBeInTheDocument();

  rerender(<MemoryRouter><FlowDebuggerHeader {...props} runCompleted /></MemoryRouter>);
  const publishAction = await screen.findByRole('menuitem', { name: /Publication/ });
  fireEvent.mouseEnter(publishAction);
  fireEvent.click(await screen.findByRole('menuitem', { name: 'Publish minor version (1.1)' }));
  expect(onPublishDraft).toHaveBeenCalledWith({ release: false });

  fireEvent.click(screen.getByRole('button', { name: /Actions/i }));
  fireEvent.mouseEnter(await screen.findByRole('menuitem', { name: /Publication/ }));
  fireEvent.click(await screen.findByRole('menuitem', { name: 'Publish major version (2.0)' }));
  expect(onPublishDraft).toHaveBeenCalledWith({ release: true });

  rerender(<MemoryRouter><FlowDebuggerHeader {...props} runCompleted hasPublicationRequest /></MemoryRouter>);
  fireEvent.click(screen.getByRole('button', { name: /Actions/i }));
  expect(await screen.findByRole('menuitem', { name: /Publication requested/i })).toHaveAttribute('aria-disabled', 'true');
  rerender(<MemoryRouter><FlowDebuggerHeader {...props} draftPublishedEndState /></MemoryRouter>);
  expect(screen.getByRole('link', { name: /Open.*editor/i })).toHaveAttribute('href', '/flows/my-flow');
});

describe('GraphCenterPanel.test', () => {
// Keep-alive-проба: фактические монтирования панелей gate/code.


function buildRun(gateId: string | null): RunLike {
  return {
    run_id: 'run-1',
    status: 'waiting_gate',
    current_node_id: 'review',
    current_gate: gateId
      ? { gate_id: gateId, node_id: 'review', gate_kind: 'human_approval', status: 'awaiting_decision', payload: {} }
      : null,
    flow_snapshot: { nodes: [] },
    node_executions: [],
  } as unknown as RunLike;
}

function mountPanel(centerTab: GraphCenterPanelProps['centerTab']) {
  const baseProps: GraphCenterPanelProps = {
    graphPanelRef: { current: null },
    isGraphFullscreen: false,
    toggleGraphFullscreen: async () => {},
    centerTab,
    setCenterTab: () => {},
    tabs: [{ key: 'graph', label: 'Graph' }, { key: 'code', label: 'Code' }, { key: 'gate', label: 'Gate' }],
    run: buildRun('gate-1'),
    nodeExecutions: [],
    isActive: false,
    selectedRunId: 'run-1',
    onNodeClick: () => {},
    onRefreshAfterGateResolve: async () => {},
    baseFlowId: undefined,
    draftVersion: undefined,
    draftContentKey: '0',
    monacoTheme: 'vs',
    onDraftSaved: () => {},
    onDraftDirtyChange: () => {},
  };
  const view = render(<GraphCenterPanel {...baseProps} />);
  return {
    rerender: (nextTab: GraphCenterPanelProps['centerTab'], gateId: string | null = 'gate-1') => {
      view.rerender(
        <GraphCenterPanel
          {...baseProps}
          centerTab={nextTab}
          run={buildRun(gateId)}
        />,
      );
    },
  };
}

describe('GraphCenterPanel gate/code keep-alive', () => {
  beforeEach(() => {
    // Свои сьюты тестируют настоящий компонент: сбрасываем заглушку FlowDebuggerPage-сьюта.
    graphCenterMock.Component = null;
    keepAliveProbe.humanGatePanelMounts = 0;
    keepAliveProbe.consoleTabMounts = 0;
  });

  afterEach(() => {
    vi.clearAllMocks();
    document.body.innerHTML = '';
  });

  it('keeps the gate panel and its state alive across gate → code → gate switches', () => {
    const panel = mountPanel('gate');

    fireEvent.change(screen.getByLabelText('gate rework draft'), {
      target: { value: 'rework draft' },
    });

    panel.rerender('code');
    expect(screen.getByText('Run code editor')).toBeInTheDocument();

    panel.rerender('gate');

    expect(screen.getByText('Human gate panel gate-1')).toBeInTheDocument();
    expect(screen.getByLabelText('gate rework draft')).toHaveValue('rework draft');
    // Панели не размонтировались при смене таба — иначе гейт потерял бы rework-запросы.
    expect(keepAliveProbe.humanGatePanelMounts).toBe(1);
    expect(keepAliveProbe.consoleTabMounts).toBe(1);
  });

  it('remounts the gate panel when the gate changes', () => {
    const panel = mountPanel('gate');
    expect(screen.getByText('Human gate panel gate-1')).toBeInTheDocument();

    panel.rerender('gate', 'gate-2');

    // Новый gate_id — новый ключ панели: чистый ремоунт без стейта предыдущего гейта.
    expect(screen.getByText('Human gate panel gate-2')).toBeInTheDocument();
    expect(keepAliveProbe.humanGatePanelMounts).toBe(2);
  });
});
});

describe('RunDraftModal.test', () => {
/**
 * RunDraftModal — проект выбирается в модалке (селект с поиском, паритет со
 * страницей запуска); жёсткие блоки — алертом и гейтят OK вместе с мягкой
 * готовностью репо-выбора; репо-секция — только выбор репозиториев + сводка.
 */


const PROJECTS: RunDraftModalProps['projects'] = [
  { id: 'p1', name: 'Alpha Multi' },
  { id: 'p2', name: 'Beta Single' },
];

function makeRepoSelection(overrides: Partial<RunDraftRepoSelection> = {}): RunDraftRepoSelection {
  return {
    projectRepositoryAliases: ['a', 'b'],
    selectedRepositoryAliases: ['a', 'b'],
    onSelectedRepositoryAliasesChange: vi.fn(),
    draftIsMultirepository: false,
    draftFlowAliases: [],
    effectiveMapping: {},
    missingFlowAliases: [],
    duplicateTargets: [],
    contextOnlyAliases: [],
    ...overrides,
  };
}

function ModalHost({
  repoSelection,
  selectedProjectId = 'p1',
  launchBlock = null,
  reposReady = true,
  projects = PROJECTS,
  envVars = [],
  envFields,
}: {
  repoSelection?: RunDraftRepoSelection | null;
  selectedProjectId?: string | null;
  launchBlock?: FlowDebugLaunchBlock | null;
  reposReady?: boolean;
  projects?: RunDraftModalProps['projects'];
  envVars?: string[];
  envFields?: RunDraftModalProps['runDraftEnvFields'];
}): JSX.Element {
  const [form] = Form.useForm<{ feature_request: string; env: Record<string, string> }>();
  return (
    <RunDraftModal
      open
      starting={false}
      runDraftForm={form}
      runDraftRequiredEnvVars={envVars}
      runDraftEnvFields={envFields}
      projects={projects}
      selectedProjectId={selectedProjectId}
      onSelectedProjectIdChange={vi.fn()}
      launchBlock={launchBlock}
      reposReady={reposReady}
      repoSelection={repoSelection}
      flowName="my-flow"
      draftVersion="1.1"
      publicationStatus="none"
      onOk={vi.fn()}
      onCancel={vi.fn()}
    />
  );
}

describe('RunDraftModal — выбор проекта и репо-секция', () => {
  beforeEach(() => {
    // Свои сьюты тестируют настоящий компонент: сбрасываем заглушку FlowDebuggerPage-сьюта.
    runDraftModalMock.Component = null;
    vi.clearAllMocks();
  });

  it('проект выбирается в модалке: селект с опциями проектов и предвыбранным значением', () => {
    render(<ModalHost repoSelection={null} />);
    const dialog = screen.getByRole('dialog');
    expect(dialog).toHaveClass('debug-launch-modal');
    expect(dialog.querySelector('.debug-launch-context-grid')).toBeInTheDocument();
    expect(dialog).toHaveTextContent('my-flow');
    expect(dialog).toHaveTextContent('v1.1');
    expect(dialog).toHaveTextContent('Not requested');
    expect(dialog).toHaveTextContent('Local commit');
    expect(screen.getByTestId(TESTIDS.flowDebug.runDraftConfirm)).toHaveTextContent('Launch');
    expect(screen.getByRole('heading', { name: 'Execution' })).toBeInTheDocument();
    const taskHeading = screen.getByRole('heading', { name: 'User task' });
    const projectHeading = screen.getByRole('heading', { name: 'Project and repositories' });
    expect(taskHeading.compareDocumentPosition(projectHeading) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    const projectSelect = screen.getByTestId(TESTIDS.flowDebug.projectSelect);
    expect(projectSelect).toBeInTheDocument();
    expect(projectSelect).toHaveTextContent('Alpha Multi');
  });

  it('OK задизейблен, пока проект не выбран (reposReady=false)', () => {
    render(<ModalHost repoSelection={null} selectedProjectId={null} reposReady={false} />);
    expect(screen.getByTestId(TESTIDS.flowDebug.runDraftConfirm)).toBeDisabled();
    expect(screen.getByTestId(TESTIDS.flowDebug.projectSelect)).toBeInTheDocument();
    expect(screen.queryByText('Repositories to be used for this launch')).not.toBeInTheDocument();
  });

  it('shows env_fields titles and placeholder hints without a redundant missing-values warning', () => {
    render(<ModalHost envVars={['check_name', 'OTHER']} envFields={[
      { key: 'check_name', title: 'Название проверки', hint: 'Например, Проверка Jenkins' },
    ]} />);
    expect(screen.getByRole('textbox', { name: 'Название проверки' })).toHaveAttribute('id', 'env_check_name');
    expect(screen.getByRole('textbox', { name: 'Название проверки' })).toHaveAttribute('placeholder', 'Например, Проверка Jenkins');
    expect(screen.queryByText('Например, Проверка Jenkins')).not.toBeInTheDocument();
    expect(screen.queryByText(/Fill in required env values/)).not.toBeInTheDocument();
    expect(screen.getByRole('textbox', { name: 'env.OTHER' })).toBeInTheDocument();
  });

  it('shows launch environment variables as plain text inputs', () => {
    render(<ModalHost envVars={['API_URL']} />);
    const input = screen.getByRole('textbox', { name: 'env.API_URL' });
    expect(input).toHaveAttribute('type', 'text');
    fireEvent.change(input, { target: { value: 'https://example.com' } });
    expect(input).toHaveValue('https://example.com');
  });

  it('places branch overrides beside the project, before repository selection', () => {
    render(<ModalHost
      repoSelection={null}
      projects={[{ id: 'p1', name: 'Alpha', repositories: [{ alias: 'api', default_branch: 'develop' }] }]}
    />);
    const projectSelect = screen.getByTestId(TESTIDS.flowDebug.projectSelect);
    const branchButton = screen.getByRole('button', { name: 'Branch overrides' });
    const repositorySelect = screen.getByRole('combobox', { name: 'Repositories to be used for this launch' });
    expect(projectSelect.compareDocumentPosition(branchButton) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    expect(branchButton.compareDocumentPosition(repositorySelect) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    expect(repositorySelect).toBeDisabled();
    expect(repositorySelect.closest('.ant-select')).toHaveTextContent('api');
    expect(screen.queryByLabelText("Checkout branch override for repo 'api'")).not.toBeInTheDocument();
    fireEvent.click(branchButton);
    expect(branchButton).toHaveAttribute('aria-expanded', 'true');
    expect(screen.getByLabelText("Checkout branch override for repo 'api'")).toBeInTheDocument();
  });

  it('offers branch overrides for every project repository before selecting run repositories', () => {
    render(<ModalHost
      repoSelection={makeRepoSelection({ selectedRepositoryAliases: ['a'] })}
      projects={[{ id: 'p1', name: 'Alpha', repositories: [
        { alias: 'a', default_branch: 'main' },
        { alias: 'b', default_branch: 'develop' },
      ] }]}
    />);
    fireEvent.click(screen.getByRole('button', { name: 'Branch overrides' }));
    expect(screen.getByLabelText("Checkout branch override for repo 'a'")).toHaveAttribute('placeholder', 'main');
    expect(screen.getByLabelText("Checkout branch override for repo 'b'")).toHaveAttribute('placeholder', 'develop');
    expect(screen.getByTestId(TESTIDS.flowDebug.runDraftRepoSelect)).toHaveTextContent('a');
  });

  it('жёсткий блок: алерт с причиной и OK disabled', () => {
    render(<ModalHost
      repoSelection={null}
      launchBlock={{ key: 'flowDebug.hintMultirepoDraftNeedsMultirepoProject' }}
    />);
    expect(screen.getByTestId(TESTIDS.flowDebug.runDraftLaunchBlock)).toHaveTextContent(
      'A multirepository draft requires a project with multiple repositories',
    );
    expect(screen.getByTestId(TESTIDS.flowDebug.runDraftConfirm)).toBeDisabled();
  });

  it('single-repo драфт: только выбор репозиториев, без маппинга и сводки', () => {
    render(<ModalHost repoSelection={makeRepoSelection()} />);
    expect(screen.getByTestId(TESTIDS.flowDebug.runDraftRepoSelect)).toBeInTheDocument();
    expect(screen.getByRole('dialog').querySelector('.debug-launch-repository-select')).toHaveClass(
      'debug-launch-repository-select--split',
    );
    expect(screen.getByText('Artifacts repository')).toBeInTheDocument();
    expect(screen.queryByTestId(TESTIDS.flowDebug.runDraftMappingSummary)).toBeNull();
    expect(screen.queryByTestId(TESTIDS.flowDebug.runDraftMappingError)).toBeNull();
  });

  it('multirepo драфт: сводка «репозиторий → псевдоним» и запуск после ввода задачи', async () => {
    render(<ModalHost repoSelection={makeRepoSelection({
      draftIsMultirepository: true,
      draftFlowAliases: ['x', 'y'],
      effectiveMapping: { x: 'a', y: 'b' },
    })} />);
    const summary = screen.getByTestId(TESTIDS.flowDebug.runDraftMappingSummary);
    expect(summary).toHaveTextContent('a → x');
    expect(summary).toHaveTextContent('b → y');
    expect(screen.queryByTestId(TESTIDS.flowDebug.runDraftMappingError)).toBeNull();
    expect(screen.getByTestId(TESTIDS.flowDebug.runDraftConfirm)).toBeDisabled();
    fireEvent.change(screen.getByTestId(TESTIDS.flowDebug.runDraftFeatureRequest), {
      target: { value: 'Debug this flow' },
    });
    await waitFor(() => expect(screen.getByTestId(TESTIDS.flowDebug.runDraftConfirm)).toBeEnabled());
  });

  it('multirepo драфт: невыбранный в таргеты репо помечается «только контекст»', () => {
    render(<ModalHost repoSelection={makeRepoSelection({
      draftIsMultirepository: true,
      draftFlowAliases: ['x'],
      effectiveMapping: { x: 'a' },
      contextOnlyAliases: ['b'],
    })} />);
    expect(screen.getByTestId(TESTIDS.flowDebug.runDraftMappingSummary)).toHaveTextContent('b → context only');
  });

  it('не хватает репо на алиасы драфта: ошибка видна, OK disabled', () => {
    render(<ModalHost
      repoSelection={makeRepoSelection({
        draftIsMultirepository: true,
        draftFlowAliases: ['x', 'y'],
        effectiveMapping: { x: 'a' },
        missingFlowAliases: ['y'],
      })}
      reposReady={false}
    />);
    expect(screen.getByTestId(TESTIDS.flowDebug.runDraftMappingError)).toBeInTheDocument();
    expect(screen.getByTestId(TESTIDS.flowDebug.runDraftConfirm)).toBeDisabled();
  });
});
});
