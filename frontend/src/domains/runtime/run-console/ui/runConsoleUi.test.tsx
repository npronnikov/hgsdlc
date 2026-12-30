// Слитный сьют: 2 исходных файла (рецепт merge-suites v2 + канонический мок-харнесс).

import {
  afterEach, beforeEach, describe, expect, it, vi,
} from 'vitest';
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import i18next from 'i18next';
import type { ComponentType, JSX } from 'react';
import type { NavigateFunction } from 'react-router-dom';
import { MemoryRouter, useLocation } from 'react-router-dom';
import { apiRequest } from '@shared/api/request';
import type { StatusTagProps } from '@shared/index';
import { formatStatusLabel, useAuth, useFullscreen } from '@shared/index';
import type { LiveGraphProps } from '@domains/runtime/flow-graph';
import { NOTIFIED_GATES_STORAGE_KEY } from '@domains/runtime/lib/notifiedGates';
import { fetchRunCreators, fetchRunListCounts, fetchProjects, fetchRuns } from '../api';
import { RunConsolePage } from './RunConsolePage';
import { RunDetailView } from './RunDetailView';
import { RunListView } from './RunListView';

// Канонический мок-харнесс run-console-ui: чужие модули (@app/shell, run-detail,
// flow-graph, '../api') — importActual-spread с точечными дублями; @shared/index —
// spread с перегружаемыми StatusTag/formatStatusLabel/useAuth/useFullscreen
// (RunDetailView- и RunListView-сьюты держат разную семантику — см. инсталляторы ниже).

const graphRequests = vi.hoisted(() => [] as Array<LiveGraphProps['focusRequest']>);
// Keep-alive-проба: фактические монтирования панелей code/gate (регресс на потерю
// rework-стейта при размонтировании HumanGatePanel сменой таба).
const keepAliveProbe = vi.hoisted(() => ({ humanGatePanelMounts: 0, runCodeEditorMounts: 0 }));

vi.mock('@shared/api/request', async () => {
  const actual = await vi.importActual<typeof import('@shared/api/request')>('@shared/api/request');
  return {
    ...actual,
    apiRequest: vi.fn(),
  };
});

vi.mock('@app/shell', async () => {
  const actual = await vi.importActual<typeof import('@app/shell')>('@app/shell');
  return {
    ...actual,
    HeaderActionsPortal: ({ children }: { children: JSX.Element | JSX.Element[] }) => <>{children}</>,
    HeaderBreadcrumbChipsPortal: ({ children }: { children: JSX.Element | JSX.Element[] }) => <>{children}</>,
  };
});

const sharedUi = vi.hoisted(() => ({
  actual: {
    StatusTag: null as null | ComponentType<StatusTagProps>,
    formatStatusLabel: null as null | typeof import('@shared/index')['formatStatusLabel'],
    useAuth: null as null | typeof import('@shared/index')['useAuth'],
    useFullscreen: null as null | typeof import('@shared/index')['useFullscreen'],
  },
  statusTagStub: null as null | ComponentType<StatusTagProps>,
}));
vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  sharedUi.actual.StatusTag = actual.StatusTag;
  sharedUi.actual.formatStatusLabel = actual.formatStatusLabel;
  sharedUi.actual.useAuth = actual.useAuth;
  sharedUi.actual.useFullscreen = actual.useFullscreen;
  return {
    ...actual,
    message: { ...actual.message, info: vi.fn() },
    // useFullscreen здесь не используется в тестах напрямую, но реальный компонент его зовёт —
    // держим перегружаемую заглушку, чтобы не зависеть от jsdom fullscreen API.
    StatusTag: (props: StatusTagProps) => {
      const Stub = sharedUi.statusTagStub ?? sharedUi.actual.StatusTag!;
      return <Stub {...props} />;
    },
    formatStatusLabel: vi.fn(),
    useAuth: vi.fn(),
    useFullscreen: vi.fn(),
  };
});

vi.mock('@domains/runtime/run-detail', async () => {
  const actual = await vi.importActual<typeof import('@domains/runtime/run-detail')>('@domains/runtime/run-detail');
  const { useEffect, useState } = await import('react');
  return {
    ...actual,
    RunCodeEditor: () => {
      useEffect(() => {
        keepAliveProbe.runCodeEditorMounts += 1;
      }, []);
      return <div>Run code editor<input aria-label="editor draft" /></div>;
    },
    HumanGatePanel: ({
      onTakeoverStarted, gateId, onDraftChange, onDraftSubmitted,
    }: {
      onTakeoverStarted?: (result: { mode: 'local' | 'ide' }) => void;
      gateId: string;
      onDraftChange?: (id: string, fields: Record<string, string>) => void;
      onDraftSubmitted?: (id: string, fields: Record<string, string>, commandId?: string) => void;
    }) => {
      useEffect(() => {
        keepAliveProbe.humanGatePanelMounts += 1;
      }, []);
      // Локальный стейт как у useGateBuffer: keep-alive обязан сохранять его
      // между табами, а не только избегать ремоунта.
      const [draft, setDraft] = useState('');
      const [comment, setComment] = useState('');
      const fields = (text: string, generalBody: string) => ({
        ...(text ? { 'rework:instruction': text } : {}), ...(generalBody ? { generalBody } : {}),
      });
      return (
        <div>
          <div>Human gate panel</div>
          <input
            aria-label="gate rework draft"
            value={draft}
            onChange={(event) => {
              setDraft(event.target.value);
              onDraftChange?.(gateId, fields(event.target.value, comment));
            }}
          />
          <button type="button" onClick={() => onDraftSubmitted?.(gateId, fields(draft, ''), 'our-command')}>Submit test draft</button>
          <input aria-label="general comment" value={comment} onChange={event => {
            setComment(event.target.value);
            onDraftChange?.(gateId, fields(draft, event.target.value));
          }} />
          <button type="button" onClick={() => onTakeoverStarted?.({ mode: 'local' })}>
            Start local takeover
          </button>
          <button type="button" onClick={() => onTakeoverStarted?.({ mode: 'ide' })}>
            Start IDE takeover
          </button>
        </div>
      );
    },
    NodeDetailPanel: ({ nodeModel, nodeExecution, activeTabKey }: {
      nodeModel: { id?: string } | null;
      nodeExecution?: { node_execution_id?: string };
      activeTabKey?: string;
    }) => (
      <div data-testid="node-details" data-execution={nodeExecution?.node_execution_id} data-tab={activeTabKey}>
        Node detail panel: {nodeModel?.id || 'none'}
      </div>
    ),
    NodeExecDuration: () => <span>0s</span>,
  };
});

vi.mock('@domains/runtime/flow-graph', async () => {
  const actual = await vi.importActual<typeof import('@domains/runtime/flow-graph')>('@domains/runtime/flow-graph');
  return {
    ...actual,
    LiveGraph: ({ initialDirection, focusRequest, onNodeClick }: LiveGraphProps) => {
      graphRequests.push(focusRequest);
      return (
        <div data-testid="live-graph" data-initial-direction={initialDirection || ''}
          data-focus-node={focusRequest?.nodeId} data-focus-request={focusRequest?.requestId}>
          Live graph
          <button onClick={() => onNodeClick?.({ id: 'done' })}>Select graph node</button>
        </div>
      );
    },
  };
});

// '../api': RunListView-сьют мокал 4 списочные функции голой фабрикой; RunDetailView
// гоняет настоящий api-адаптер через замоканный apiRequest — поэтому spread +
// делегирование реалу по умолчанию, describe'ы RunListView переопределяют mockResolvedValue.
const apiActual = vi.hoisted(() => ({
  fetchRuns: null as null | typeof import('../api')['fetchRuns'],
  fetchRunListCounts: null as null | typeof import('../api')['fetchRunListCounts'],
  fetchRunCreators: null as null | typeof import('../api')['fetchRunCreators'],
  fetchProjects: null as null | typeof import('../api')['fetchProjects'],
}));
vi.mock('../api', async () => {
  const actual = await vi.importActual<typeof import('../api')>('../api');
  apiActual.fetchRuns = actual.fetchRuns;
  apiActual.fetchRunListCounts = actual.fetchRunListCounts;
  apiActual.fetchRunCreators = actual.fetchRunCreators;
  apiActual.fetchProjects = actual.fetchProjects;
  return {
    ...actual,
    fetchRuns: vi.fn(),
    fetchRunListCounts: vi.fn(),
    fetchRunCreators: vi.fn(),
    fetchProjects: vi.fn(),
  };
});

const fetchRunsMock = vi.mocked(fetchRuns);
const fetchRunListCountsMock = vi.mocked(fetchRunListCounts);
const fetchRunCreatorsMock = vi.mocked(fetchRunCreators);
const fetchProjectsMock = vi.mocked(fetchProjects);

// Дефолт каждого теста — настоящие реализации (mockReset не восстанавливает — см. рунбук).
beforeEach(() => {
  sharedUi.statusTagStub = null;
  vi.mocked(formatStatusLabel).mockImplementation((...args) => sharedUi.actual.formatStatusLabel!(...args));
  vi.mocked(useAuth).mockImplementation((...args) => sharedUi.actual.useAuth!(...args));
  vi.mocked(useFullscreen).mockImplementation((...args) => sharedUi.actual.useFullscreen!(...args));
  fetchRunsMock.mockImplementation((...args) => apiActual.fetchRuns!(...args));
  fetchRunListCountsMock.mockImplementation((...args) => apiActual.fetchRunListCounts!(...args));
  fetchRunCreatorsMock.mockImplementation((...args) => apiActual.fetchRunCreators!(...args));
  fetchProjectsMock.mockImplementation((...args) => apiActual.fetchProjects!(...args));
});

// Семантика исходного RunDetailView-сьюта: StatusTag-заглушка, identity formatStatusLabel,
// стаб useFullscreen (useAuth остаётся настоящим — RunDetailView его не зовёт).
function useDetailViewSharedSemantics(): void {
  sharedUi.statusTagStub = ({ value }: StatusTagProps) => <span>{value}</span>;
  vi.mocked(formatStatusLabel).mockImplementation((value: string | null | undefined) => value ?? '');
  vi.mocked(useFullscreen).mockImplementation(() => [false, vi.fn()]);
}

// Семантика исходного RunListView-сьюта: пользователь TEAM_MEMBER без AuthProvider
// (настоящий useAuth кидает вне провайдера).
function useListViewSharedSemantics(): void {
  vi.mocked(useAuth).mockImplementation(
    () => ({ user: { username: 'test', roles: ['TEAM_MEMBER'] } }) as unknown as ReturnType<typeof useAuth>,
  );
}

// defineProperty с undefined оставляет ключ в window ('Notification' in window === true),
// а guard в компоненте проверяет наличие ключа — поэтому отсутствующий исходник удаляем
function restoreNotification(original: typeof Notification | undefined): void {
  if (original === undefined) {
    Reflect.deleteProperty(window, 'Notification');
    return;
  }
  Object.defineProperty(window, 'Notification', {
    configurable: true,
    value: original,
  });
}

function buildRunResponse(): Record<string, unknown> {
  return {
    run_id: 'run-1',
    project_id: 'project-1',
    team_id: 'team-1',
    team_name: 'Platform Team',
    status: 'completed',
    current_node_id: 'done',
    flow_canonical_name: 'idea-to-dev@1.0',
    target_branch: 'main',
    workspace_root: '/tmp/workspace/run-1',
    token_usage: null,
    current_gate: null,
    flow_snapshot: { nodes: [] },
  };
}

function buildGateRunResponse(): Record<string, unknown> {
  return {
    ...buildRunResponse(),
    status: 'waiting_gate',
    current_node_id: 'review',
    current_gate: {
      gate_id: 'gate-1',
      node_id: 'review',
      gate_kind: 'human_approval',
      status: 'awaiting_decision',
      payload: {},
    },
  };
}

function LocationProbe({ captured }: { captured: { current: string | null } }): null {
  const location = useLocation();
  captured.current = `${location.pathname}${location.search}`;
  return null;
}

function renderView(navigatedTo?: { current: string | null }): void {
  render(
    <MemoryRouter>
      <RunDetailView runId="run-1" />
      {navigatedTo ? <LocationProbe captured={navigatedTo} /> : null}
    </MemoryRouter>,
  );
}

function mockGateRunApi(): void {
  vi.mocked(apiRequest).mockImplementation(async (path) => {
    if (path === '/runs/run-1') return buildGateRunResponse();
    if (path === '/runs/run-1/nodes') return [];
    if (path === '/settings/runtime') return { workspace_root: '/tmp/workspace' };
    if (path === '/runs/run-1/audit/count') return { count: 0 };
    throw new Error(`Unexpected API path: ${String(path)}`);
  });
}

// Действия рана упакованы в выпадашку «Actions» — открываем её перед поиском пунктов меню.
async function openRunActions(): Promise<void> {
  fireEvent.click(await screen.findByRole('button', { name: /actions/i }));
  await screen.findByRole('menu');
}

// Триггерит один цикл фонового поллинга RunDetailView (интервал 5с).
async function load5sPoll(): Promise<void> {
  await act(async () => {
    await new Promise((resolve) => {
      setTimeout(resolve, 5100);
    });
  });
}

function mockListApi(runs: unknown[] = [], total = runs.length): void {
  fetchRunsMock.mockResolvedValue(runs);
  fetchRunListCountsMock.mockResolvedValue({ count: total, by_status: {} });
  fetchRunCreatorsMock.mockResolvedValue([]);
  fetchProjectsMock.mockResolvedValue([]);
}

function renderListView(): NavigateFunction {
  const navigate = vi.fn() as unknown as NavigateFunction;
  // MemoryRouter: первичная ячейка строки — настоящий <Link>, без роутер-контекста не рендерится
  render(
    <MemoryRouter>
      <RunListView navigate={navigate} />
    </MemoryRouter>,
  );
  return navigate;
}

describe('RunDetailView timeline graph navigation', () => {
  beforeEach(() => {
    useDetailViewSharedSemantics();
    vi.mocked(apiRequest).mockReset();
    window.localStorage.removeItem('runConsole.hiddenPanels');
    graphRequests.length = 0;
  });

  afterEach(() => {
    vi.clearAllMocks();
    window.localStorage.removeItem('runConsole.hiddenPanels');
  });

  function mockTimeline(run = buildRunResponse()): void {
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      if (/^\/runs\/run-[12]$/.test(path)) return { ...run, run_id: path.split('/').pop() };
      if (/^\/runs\/run-[12]\/nodes$/.test(path)) return [
        { node_execution_id: 'attempt-1', node_id: 'start', node_kind: 'ai', attempt_no: 1,
          status: 'failed', started_at: '2026-09-18T10:00:00Z' },
        { node_execution_id: 'attempt-2', node_id: 'start', node_kind: 'ai', attempt_no: 2,
          status: 'succeeded', started_at: '2026-09-18T10:01:00Z' },
      ];
      if (path.endsWith('/audit/count')) return { count: 0 };
      if (path === '/settings/runtime') return {};
      if (path.startsWith('/projects')) return [];
      throw new Error(`Unexpected API path: ${path}`);
    });
  }

  it('updates the timeline from workspace preparation to the first node as the run is polled', async () => {
    let status = 'created';
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      if (path === '/runs/run-1') return { ...buildRunResponse(), status, current_node_id: null };
      if (path === '/runs/run-1/nodes') return status === 'running' ? [{
        node_execution_id: 'attempt-1', node_id: 'start', node_kind: 'ai', attempt_no: 1,
        status: 'running', started_at: '2026-09-18T10:00:00Z',
      }] : [];
      if (path.endsWith('/audit/count')) return { count: 0 };
      if (path === '/settings/runtime') return {};
      if (path.startsWith('/projects')) return [];
      throw new Error(`Unexpected API path: ${path}`);
    });

    vi.useFakeTimers();
    try {
      await act(async () => { renderView(); });
      expect(screen.getByRole('status')).toHaveTextContent('Preparing workspace and checking out repositories');

      status = 'queued';
      await act(async () => { await vi.advanceTimersByTimeAsync(2000); });
      expect(screen.getByRole('status')).toHaveTextContent('Waiting for the first node');

      status = 'running';
      await act(async () => { await vi.advanceTimersByTimeAsync(2000); });
      expect(screen.queryByRole('status')).not.toBeInTheDocument();
      expect(screen.getByRole('button', { name: /start.*#1/ })).toBeVisible();
    } finally {
      vi.useRealTimers();
    }
  });

  it('requests focus on every click and keeps the selected attempt and detail tab', async () => {
    mockTimeline();
    renderView();
    const failed = await screen.findByRole('button', { name: /start.*#1/ });
    fireEvent.click(failed);
    expect(screen.getByTestId('live-graph')).toHaveAttribute('data-focus-node', 'start');
    const firstRequest = screen.getByTestId('live-graph').getAttribute('data-focus-request');
    expect(screen.getByTestId('node-details')).toHaveAttribute('data-execution', 'attempt-1');
    expect(screen.getByTestId('node-details')).toHaveAttribute('data-tab', 'audit');
    fireEvent.click(failed);
    expect(screen.getByTestId('live-graph').getAttribute('data-focus-request')).not.toBe(firstRequest);
    fireEvent.click(screen.getByRole('button', { name: /start.*#2/ }));
    expect(screen.getByTestId('node-details')).toHaveAttribute('data-execution', 'attempt-2');
    expect(screen.getByTestId('node-details')).toHaveAttribute('data-tab', 'log');
    expect(screen.getByTestId('live-graph')).toHaveAttribute('data-focus-node', 'start');
  });

  it('keeps the console available with legacy hidden graph preferences', async () => {
    window.localStorage.setItem('runConsole.hiddenPanels', JSON.stringify(['graph']));
    mockTimeline();
    renderView();
    const entry = await screen.findByRole('button', { name: /start.*#1/ });
    expect(screen.getByTestId('live-graph')).toBeVisible();
    expect(screen.queryByRole('button', { name: /hide.*graph/i })).not.toBeInTheDocument();
    fireEvent.click(entry);
    expect(screen.getByTestId('live-graph')).toHaveAttribute('data-focus-node', 'start');
  });

  it('restores collapsed panels directly and retains the Info selection and DOM', async () => {
    mockTimeline();
    renderView();
    fireEvent.click(await screen.findByRole('button', { name: /start.*#1/ }));
    const details = screen.getByTestId('node-details');
    fireEvent.click(screen.getByRole('button', { name: 'Collapse Information panel' }));
    expect(details).not.toBeVisible();
    expect(screen.queryByRole('button', { name: /fullscreen.*Information/i })).not.toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Expand Information panel' }));
    expect(screen.getByTestId('node-details')).toBe(details);
    expect(details).toBeVisible();
    expect(details).toHaveAttribute('data-execution', 'attempt-1');
    expect(details).toHaveAttribute('data-tab', 'audit');
    for (const name of ['Run', 'Execution Timeline']) {
      fireEvent.click(screen.getByRole('button', { name: `Collapse ${name} panel` }));
      const restore = screen.getByRole('button', { name: `Expand ${name} panel` });
      expect(restore).toHaveFocus();
      fireEvent.click(restore);
      expect(screen.getByRole('button', { name: `Collapse ${name} panel` })).toBeVisible();
    }
  });

  it.each(['code', 'gate'])('opens graph from the %s tab on execution selection', async (tab) => {
    mockTimeline(tab === 'gate' ? buildGateRunResponse() : buildRunResponse());
    renderView();
    const entry = await screen.findByRole('button', { name: /start.*#1/ });
    if (tab === 'code') fireEvent.click(screen.getByTestId('run-center-tab-code'));
    expect(screen.queryByTestId('live-graph')).not.toBeInTheDocument();
    fireEvent.click(entry);
    expect(screen.getByTestId('live-graph')).toHaveAttribute('data-focus-node', 'start');
  });

  it('clears manual focus on graph click without losing node selection', async () => {
    mockTimeline();
    renderView();
    fireEvent.click(await screen.findByRole('button', { name: /start.*#1/ }));
    fireEvent.click(screen.getByRole('button', { name: 'Select graph node' }));
    expect(screen.getByTestId('live-graph')).not.toHaveAttribute('data-focus-node');
    expect(screen.getByTestId('node-details')).toHaveTextContent('Node detail panel: done');
    expect(screen.getByTestId('node-details')).toHaveAttribute('data-tab', 'info');
  });

  it('does not replay an old timeline request after leaving and reopening the graph', async () => {
    mockTimeline();
    renderView();
    fireEvent.click(await screen.findByRole('button', { name: /start.*#1/ }));
    fireEvent.click(screen.getByTestId('run-center-tab-code'));
    fireEvent.click(screen.getByTestId('run-center-tab-graph'));
    expect(screen.getByTestId('live-graph')).not.toHaveAttribute('data-focus-node');
    fireEvent.click(screen.getByRole('button', { name: /start.*#1/ }));
    expect(screen.getByTestId('live-graph')).toHaveAttribute('data-focus-node', 'start');
  });

  it('does not forward the previous run request when the run changes', async () => {
    mockTimeline();
    const { rerender } = render(<MemoryRouter><RunDetailView runId="run-1" /></MemoryRouter>);
    fireEvent.click(await screen.findByRole('button', { name: /start.*#1/ }));
    expect(screen.getByTestId('live-graph')).toHaveAttribute('data-focus-node', 'start');
    graphRequests.length = 0;
    rerender(<MemoryRouter><RunDetailView runId="run-2" /></MemoryRouter>);
    await screen.findByTestId('live-graph');
    expect(graphRequests.every((request) => !request)).toBe(true);
  });

  it('keeps execution details available without a snapshot', async () => {
    mockTimeline({ ...buildRunResponse(), flow_snapshot: null });
    renderView();
    fireEvent.click(await screen.findByRole('button', { name: /start.*#1/ }));
    expect(screen.queryByTestId('live-graph')).not.toBeInTheDocument();
    expect(screen.getByTestId('node-details')).toHaveAttribute('data-execution', 'attempt-1');
    expect(screen.getByTestId('node-details')).toHaveAttribute('data-tab', 'audit');
  });
});

describe('RunDetailView takeover navigation', () => {
  beforeEach(() => {
    useDetailViewSharedSemantics();
    vi.mocked(apiRequest).mockReset();
    keepAliveProbe.humanGatePanelMounts = 0;
    keepAliveProbe.runCodeEditorMounts = 0;
  });

  afterEach(() => {
    vi.clearAllMocks();
    document.body.innerHTML = '';
  });

  it('replaces completed results with code and restores the expanded steps when closed', async () => {
    vi.mocked(apiRequest).mockImplementation(async path => {
      if (path === '/runs/run-1') return {
        ...buildRunResponse(), feature_request: 'Generate CSV', publish_mode: 'branch', repositories: [{ alias: 'service' }],
      };
      if (path === '/runs/run-1/nodes') return Array.from({ length: 6 }, (_, index) => ({
        node_id: 'step-' + index, node_execution_id: 'attempt-' + index, status: 'succeeded', node_kind: 'command',
      }));
      return [];
    });
    render(<MemoryRouter><RunDetailView runId="run-1" simple /></MemoryRouter>);
    fireEvent.click(await screen.findByTestId('simple-toggle-steps'));
    expect(screen.getByText('step-0')).toBeVisible();
    expect(screen.getByTestId('simple-publication')).toHaveTextContent('service');
    fireEvent.click(screen.getByRole('button', { name: 'Show changes' }));
    expect(screen.getByTestId('simple-request')).toHaveTextContent('Generate CSV');
    expect(screen.getByTestId('simple-task')).toBeVisible();
    expect(screen.queryByTestId('simple-summary')).toBeNull();
    expect(screen.queryByTestId('simple-done')).toBeNull();
    expect(screen.getByTestId('simple-publication')).not.toBeVisible();
    expect(screen.getByLabelText('editor draft')).toBeVisible();
    expect(screen.queryByTestId('simple-toggle-gate')).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'Collapse' }));
    expect(screen.getByLabelText('editor draft')).not.toBeVisible();
    expect(screen.getByTestId('simple-publication')).toBeVisible();
    expect(screen.getByTestId('simple-toggle-steps')).toHaveAttribute('aria-expanded', 'true');
    expect(screen.getByText('step-0')).toBeVisible();
    fireEvent.click(screen.getByRole('button', { name: 'Show changes' }));
    expect(screen.getByLabelText('editor draft')).toBeVisible();
    expect(keepAliveProbe.runCodeEditorMounts).toBe(1);
  });

  it('retains the same editor on a direct Simple entry and round trip through Classic', async () => {
    vi.mocked(apiRequest).mockImplementation(async path => {
      if (path === '/runs/run-1') return { ...buildGateRunResponse(), status: 'human_takeover' };
      if (path === '/runs/run-1/nodes') return [];
      return [];
    });
    const view = (simple: boolean) => <MemoryRouter><RunDetailView runId="run-1" simple={simple} /></MemoryRouter>;
    const { rerender } = render(view(true));
    fireEvent.click(await screen.findByRole('button', { name: /show changes/i }));
    fireEvent.change(screen.getByLabelText('editor draft'), { target: { value: 'keep me' } });
    fireEvent.click(screen.getByRole('button', { name: 'Open review materials' }));
    expect(await screen.findByText('Human gate panel')).toBeVisible();
    rerender(view(false));
    rerender(view(true));
    fireEvent.click(await screen.findByRole('button', { name: /show changes/i }));
    expect(screen.getByLabelText('editor draft')).toHaveValue('keep me');
    expect(keepAliveProbe.runCodeEditorMounts).toBe(1);
  });

  it('keeps a simple review draft hidden during a refresh and unmounts the panel on denial', async () => {
    vi.useFakeTimers();
    try {
      let access = { can_open: true, event_payload_pending: false };
      vi.mocked(apiRequest).mockImplementation(async path => path === '/runs/run-1' ? {
        ...buildGateRunResponse(),
        current_gate: { gate_id: 'gate-1', gate_kind: 'human_approval', ...access },
      } : []);
      render(<MemoryRouter><RunDetailView runId="run-1" simple canOperate={false} /></MemoryRouter>);
      await act(() => vi.advanceTimersByTimeAsync(10));
      fireEvent.click(screen.getByRole('button', { name: 'Open review materials' }));
      const field = screen.getByLabelText('general comment');
      fireEvent.change(field, { target: { value: 'review note' } });
      access = { can_open: true, event_payload_pending: true };
      await act(() => vi.advanceTimersByTimeAsync(5100));
      expect(field).toBeInTheDocument();
      expect(field).not.toBeVisible();
      expect(screen.queryByTestId('simple-toggle-gate')).toBeNull();
      access = { can_open: true, event_payload_pending: false };
      await act(() => vi.advanceTimersByTimeAsync(5100));
      expect(field).toBeVisible();
      expect(field).toHaveValue('review note');
      expect(keepAliveProbe.humanGatePanelMounts).toBe(1);
      access = { can_open: false, event_payload_pending: false };
      await act(() => vi.advanceTimersByTimeAsync(5100));
      expect(field).not.toBeInTheDocument();
      expect(screen.queryByTestId('simple-toggle-gate')).toBeNull();
    } finally { vi.useRealTimers(); }
  });

  it('keeps confirmed steps during a temporary nodes failure', async () => {
    vi.useFakeTimers();
    try {
      let available = true;
      vi.mocked(apiRequest).mockImplementation(async path => {
        if (path === '/runs/run-1') return { ...buildRunResponse(), status: 'running', current_node_id: 'new-node' };
        if (path === '/runs/run-1/nodes') {
          if (!available) throw { status: 503 };
          return [{ node_id: 'old-node', status: 'succeeded', node_kind: 'command', node_execution_id: 'old-1', current_line: true }];
        }
        return [];
      });
      render(<MemoryRouter><RunDetailView runId="run-1" simple /></MemoryRouter>);
      await act(() => vi.advanceTimersByTimeAsync(10));
      expect(screen.getByText('old-node')).toBeInTheDocument();
      available = false;
      await act(() => vi.advanceTimersByTimeAsync(5100));
      expect(screen.getByText('old-node')).toBeInTheDocument();
      expect(screen.getByRole('alert')).toBeInTheDocument();
      available = true;
      await act(() => vi.advanceTimersByTimeAsync(5100));
      expect(screen.queryByRole('alert')).toBeNull();
    } finally { vi.useRealTimers(); }
  });

  it.each(['conflict', 'invalid', 'cancelled', 'applied'])('dismisses only the visible comment before %s', async finalStatus => {
    vi.useFakeTimers();
    try {
      let open = true;
      let status = 'accepted';
      vi.mocked(apiRequest).mockImplementation(async path => {
        if (path === '/runs/run-1') return open ? buildGateRunResponse() : { ...buildRunResponse(), status: 'running' };
        if (path === '/gates/gate-1/commands/our-command') return { gate_id: 'gate-1', command_id: 'our-command', status };
        return [];
      });
      render(<MemoryRouter><RunDetailView runId="run-1" simple /></MemoryRouter>);
      await act(() => vi.advanceTimersByTimeAsync(10));
      fireEvent.click(screen.getByRole('button', { name: 'Open review materials' }));
      fireEvent.change(screen.getByLabelText('gate rework draft'), { target: { value: 'submitted' } });
      fireEvent.change(screen.getByLabelText('general comment'), { target: { value: 'independent' } });
      fireEvent.click(screen.getByText('Submit test draft'));
      open = false;
      await act(() => vi.advanceTimersByTimeAsync(5100));
      await act(() => vi.advanceTimersByTimeAsync(10));
      expect(screen.getByDisplayValue('independent')).toHaveAttribute('readonly');
      fireEvent.click(document.querySelector('.ant-alert-close-icon')!);
      status = finalStatus;
      await act(() => vi.advanceTimersByTimeAsync(5100));
      expect(screen.queryByDisplayValue('independent')).toBeNull();
      if (status === 'applied') expect(screen.queryByDisplayValue('submitted')).toBeNull();
      else expect(screen.getByDisplayValue('submitted')).toHaveAttribute('readonly');
    } finally { vi.useRealTimers(); }
  });

  it.each(['applied', 'conflict', 'new-edit', 'new-comment', 'accepted'])('tracks the exact submitted Gate draft after closure: %s', async state => {
    vi.useFakeTimers();
    try {
      let open = true;
      vi.mocked(apiRequest).mockImplementation(async path => {
        if (path === '/runs/run-1') return open ? buildGateRunResponse() : { ...buildRunResponse(), status: 'running' };
        if (path === '/gates/gate-1/commands/our-command') {
          return { gate_id: 'gate-1', command_id: 'our-command', status: state === 'new-comment' || state === 'new-edit' ? 'applied' : state };
        }
        return [];
      });
      render(<MemoryRouter><RunDetailView runId="run-1" simple /></MemoryRouter>);
      await act(() => vi.advanceTimersByTimeAsync(10));
      fireEvent.click(screen.getByRole('button', { name: 'Open review materials' }));
      const field = screen.getByLabelText('gate rework draft');
      fireEvent.change(field, { target: { value: 'rework note' } });
      const other = screen.getByLabelText('general comment');
      if (state === 'accepted') fireEvent.change(other, { target: { value: 'independent' } });
      fireEvent.click(screen.getByText('Submit test draft'));
      if (state === 'new-comment') fireEvent.change(other, { target: { value: 'independent' } });
      if (state === 'new-edit') fireEvent.change(field, { target: { value: 'later change' } });
      open = false;
      await act(() => vi.advanceTimersByTimeAsync(5100));
      await act(() => vi.advanceTimersByTimeAsync(5));
      if (state !== 'new-edit') expect(vi.mocked(apiRequest).mock.calls
        .filter(([path]) => path.endsWith('/commands/our-command'))).toHaveLength(1);
      expect(screen.queryByLabelText('gate rework draft')).toBeNull();
      if (state === 'applied') expect(screen.queryByDisplayValue('rework note')).toBeNull();
      else if (state === 'new-comment' || state === 'accepted') expect(screen.getByDisplayValue('independent')).toHaveAttribute('readonly');
      else expect(screen.getByDisplayValue(state === 'new-edit' ? 'later change' : 'rework note')).toHaveAttribute('readonly');
    } finally { vi.useRealTimers(); }
  });

  it('keeps unsent text after external resolution and clears the whole view on revocation', async () => {
    vi.useFakeTimers();
    try {
      let state = 'human_takeover';
      vi.mocked(apiRequest).mockImplementation(async path => {
        if (path !== '/runs/run-1') return [];
        if (state === 'denied') throw Object.assign(new Error('denied'), { status: 403 });
        return state === 'human_takeover' ? { ...buildGateRunResponse(), status: state } : { ...buildRunResponse(), status: state };
      });
      render(<MemoryRouter><RunDetailView runId="run-1" simple /></MemoryRouter>);
      await act(() => vi.advanceTimersByTimeAsync(10));
      fireEvent.click(screen.getByRole('button', { name: /show changes/i }));
      fireEvent.change(screen.getByLabelText('editor draft'), { target: { value: 'code edit' } });
      fireEvent.click(screen.getByRole('button', { name: 'Open review materials' }));
      fireEvent.change(screen.getByLabelText('gate rework draft'), { target: { value: 'rework note' } });
      state = 'running';
      await act(() => vi.advanceTimersByTimeAsync(5100));
      expect(screen.queryByLabelText('gate rework draft')).toBeNull();
      expect(screen.getByDisplayValue('rework note')).toHaveAttribute('readonly');
      fireEvent.click(screen.getByRole('button', { name: /show changes/i }));
      expect(screen.getByLabelText('editor draft')).toHaveValue('code edit');
      state = 'denied';
      await act(() => vi.advanceTimersByTimeAsync(5100));
      expect(screen.getByText('Run removed or access denied')).toBeVisible();
      expect(screen.queryByDisplayValue('rework note')).toBeNull();
      expect(screen.queryByDisplayValue('code edit')).toBeNull();
      expect(screen.queryByTestId('simple-run')).toBeNull();
    } finally { vi.useRealTimers(); }
  });

  it('keeps the result without the code editor for a product owner, including after permissions change', async () => {
    vi.mocked(apiRequest).mockImplementation(async path => path === '/runs/run-1'
      ? { ...buildRunResponse(), publish_mode: 'local', repositories: [{ alias: 'service' }] } : []);
    const page = (run_console: boolean) => {
      vi.mocked(useAuth).mockReturnValue({
        user: { username: 'owner', permissions: { run_list: true, product_launch: true, run_console } },
      } as ReturnType<typeof useAuth>);
      return <MemoryRouter initialEntries={['/run-console?runId=run-1&view=classic']}><RunConsolePage /></MemoryRouter>;
    };
    const { rerender } = render(page(false));
    expect(await screen.findByTestId('simple-publication')).toHaveTextContent('service');
    expect(screen.queryByTestId('simple-toggle-code')).toBeNull();
    expect(keepAliveProbe.runCodeEditorMounts).toBe(0);

    rerender(page(true));
    fireEvent.click(screen.getByTestId('simple-toggle-code'));
    expect(screen.getByLabelText('editor draft')).toBeVisible();
    rerender(page(false));
    expect(screen.queryByLabelText('editor draft')).toBeNull();
    expect(screen.queryByTestId('simple-toggle-code')).toBeNull();
    expect(screen.getByTestId('simple-summary')).toBeVisible();
    expect(screen.getByTestId('simple-publication')).toBeVisible();
    rerender(page(true));
    expect(screen.getByTestId('simple-toggle-code')).toHaveAttribute('aria-expanded', 'false');
  });

  it('allows run_list viewers to see an uncertain delivery but reserves retry for run_console', async () => {
    vi.mocked(apiRequest).mockImplementation(async path => {
      if (path === '/runs/run-1') return { ...buildRunResponse(), current_node_id: 'check', status: 'waiting_external_gate' };
      if (path === '/runs/run-1/nodes') return [{ node_id: 'check', node_execution_id: 'attempt', node_kind: 'external_gate' }];
      if (path.includes('/external-gates?')) return [{ id: 'check-id', status: 'delivery_unknown' }];
      return [];
    });
    const page = (run_console: boolean) => {
      vi.mocked(useAuth).mockReturnValue({ user: { permissions: { run_list: true, run_console } } } as ReturnType<typeof useAuth>);
      return <MemoryRouter initialEntries={['/run-console?runId=run-1&view=simple']}><RunConsolePage /></MemoryRouter>;
    };
    const { rerender } = render(page(false));
    await screen.findByText('delivery_unknown');
    expect(screen.queryByTestId('external-gate-retry-dispatch')).toBeNull();
    rerender(page(true));
    expect(screen.getByTestId('external-gate-retry-dispatch')).toBeEnabled();
  });

  it('uses the Russian disjunction when one of the eligible assignees can approve', async () => {
    const language = i18next.language;
    await i18next.changeLanguage('ru');
    try {
      const roles = ['участника команды', 'разработчика', 'тестировщика', 'системного аналитика'];
      vi.mocked(useAuth).mockReturnValue({
        user: { permissions: { run_list: true, product_launch: true, run_console: false } },
        roleCatalog: { roles: roles.map((approvalLabel, index) => ({ id: String(index), approvalLabel })) },
      } as ReturnType<typeof useAuth>);
      vi.mocked(apiRequest).mockImplementation(async path => path === '/runs/run-1' ? {
        ...buildRunResponse(), status: 'waiting_gate',
        current_gate: { gate_id: 'g1', gate_kind: 'human_approval', status: 'awaiting_assignee_decision',
          can_open: false, waiting_roles: ['0', '1', '2', '3'] },
      } : []);
      render(<MemoryRouter initialEntries={['/run-console?runId=run-1']}><RunConsolePage /></MemoryRouter>);
      expect(await screen.findByTestId('simple-gate-waiting')).toHaveTextContent(
        'Требуется согласование участника команды, разработчика, тестировщика или системного аналитика',
      );
    } finally {
      await i18next.changeLanguage(language);
    }
  });

  it('shows the remaining approvers without opening a gate assigned to another role', async () => {
    vi.mocked(useAuth).mockReturnValue({
      user: { permissions: { run_list: true, product_launch: true, run_console: false } },
      roleCatalog: { roles: [{ id: 'dev', label: 'Developer' }, { id: 'qa', label: 'Tester' }] },
    } as ReturnType<typeof useAuth>);
    vi.mocked(apiRequest).mockImplementation(async path => {
      if (path === '/runs/run-1') return {
        ...buildRunResponse(), status: 'waiting_gate',
        current_gate: { gate_id: 'g1', gate_kind: 'human_approval', status: 'review_in_progress', can_open: false, waiting_roles: ['dev', 'qa'] },
      };
      return [];
    });
    render(<MemoryRouter initialEntries={['/run-console?runId=run-1&view=classic']}><RunConsolePage /></MemoryRouter>);
    expect(await screen.findByTestId('simple-gate-waiting')).toHaveTextContent('Approval required from Developer and Tester');
    expect(screen.queryByTestId('simple-toggle-gate')).toBeNull();
    expect(vi.mocked(apiRequest).mock.calls.some(([path]) => path.includes('/gates/g1/'))).toBe(false);
  });

  it('does not request the external check or journal while Simple is hidden', async () => {
    vi.useFakeTimers();
    try {
      vi.mocked(apiRequest).mockImplementation(async path => {
        if (path === '/runs/run-1') return { ...buildRunResponse(), current_node_id: 'check', status: 'waiting_external_gate' };
        if (path === '/runs/run-1/nodes') return [{ node_id: 'check', node_execution_id: 'attempt', node_kind: 'external_gate' }];
        if (path.includes('/external-gates?')) return [{ id: 'check-id', status: 'WAITING' }];
        return [];
      });
      const reads = () => vi.mocked(apiRequest).mock.calls.filter(([path]) => path.includes('/external-gates'));
      const view = (simple: boolean) => <MemoryRouter><RunDetailView runId="run-1" simple={simple} /></MemoryRouter>;
      const { rerender } = render(view(false));
      await act(() => vi.advanceTimersByTimeAsync(10));
      expect(reads()).toHaveLength(0);
      rerender(view(true));
      await act(() => vi.advanceTimersByTimeAsync(10));
      expect(reads().map(([path]) => path)).toEqual([
        '/runs/run-1/external-gates?nodeExecutionId=attempt', '/external-gates/executions/check-id/exchanges',
      ]);
      rerender(view(false));
      await act(() => vi.advanceTimersByTimeAsync(20_000));
      expect(reads()).toHaveLength(2);
      rerender(view(true));
      await act(() => vi.advanceTimersByTimeAsync(10));
      expect(reads()).toHaveLength(4);
    } finally { vi.useRealTimers(); }
  });

  it('opens the existing Code tab after local takeover starts', async () => {
    mockGateRunApi();
    renderView();

    fireEvent.click(await screen.findByRole('button', { name: 'Start local takeover' }));

    expect(await screen.findByText('Run code editor')).toBeInTheDocument();
  });

  it('keeps the Gate tab open after IDE takeover starts', async () => {
    mockGateRunApi();
    renderView();

    fireEvent.click(await screen.findByRole('button', { name: 'Start IDE takeover' }));

    expect(screen.getByText('Human gate panel')).toBeInTheDocument();
    expect(screen.queryByText('Run code editor')).not.toBeInTheDocument();
  });

  it('keeps the gate panel and its state when switching between gate and code tabs', async () => {
    mockGateRunApi();
    renderView();

    await screen.findByText('Human gate panel');
    fireEvent.change(screen.getByLabelText('gate rework draft'), {
      target: { value: 'rework draft' },
    });
    fireEvent.click(screen.getByTestId('run-center-tab-code'));
    expect(await screen.findByText('Run code editor')).toBeInTheDocument();
    fireEvent.click(screen.getByTestId('run-center-tab-gate'));

    expect(screen.getByText('Human gate panel')).toBeInTheDocument();
    expect(screen.getByLabelText('gate rework draft')).toHaveValue('rework draft');
    // Панели не размонтировались при смене таба — иначе гейт потерял бы rework-запросы.
    expect(keepAliveProbe.humanGatePanelMounts).toBe(1);
    expect(keepAliveProbe.runCodeEditorMounts).toBe(1);
  });
});

describe('RunDetailView run summary', () => {
  beforeEach(() => {
    useDetailViewSharedSemantics();
    vi.mocked(apiRequest).mockReset();
  });

  afterEach(() => {
    vi.clearAllMocks();
    document.body.innerHTML = '';
  });

  it('shows the assigned worker without substituting the global workspace root', async () => {
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      if (path === '/runs/run-1') return { ...buildRunResponse(), workspace_root: null, worker_id: 'worker_solo' };
      if (path === '/runs/run-1/nodes') return [];
      if (path === '/settings/runtime') return { workspace_root: '/legacy-workspace' };
      if (path === '/runs/run-1/audit/count') return { count: 0 };
      throw new Error(`Unexpected API path: ${String(path)}`);
    });

    renderView();

    expect(await screen.findByText('Worker owner')).toBeInTheDocument();
    expect(screen.getByText('Worker Solo')).toBeInTheDocument();
    expect(screen.queryByText('/legacy-workspace')).not.toBeInTheDocument();
  });

  it('shows team from runtime api instead of publish status', async () => {
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      if (path === '/runs/run-1') {
        return buildRunResponse();
      }
      if (path === '/runs/run-1/nodes') {
        return [];
      }
      if (path === '/settings/runtime') {
        return { workspace_root: '/tmp/workspace' };
      }
      if (path === '/runs/run-1/audit/count') {
        return { count: 0 };
      }
      throw new Error(`Unexpected API path: ${String(path)}`);
    });

    renderView();

    expect(await screen.findByText('Team')).toBeInTheDocument();
    expect(await screen.findByText('Platform Team')).toBeInTheDocument();
    expect(screen.queryByText('Publish Status')).not.toBeInTheDocument();
  });

  it('hides stop action when the run is not active', async () => {
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      if (path === '/runs/run-1') {
        return buildRunResponse();
      }
      if (path === '/runs/run-1/nodes') {
        return [];
      }
      if (path === '/settings/runtime') {
        return { workspace_root: '/tmp/workspace' };
      }
      if (path === '/runs/run-1/audit/count') {
        return { count: 0 };
      }
      throw new Error(`Unexpected API path: ${String(path)}`);
    });

    renderView();

    expect(await screen.findByText('Team')).toBeInTheDocument();
    await openRunActions();
    expect(screen.queryByRole('menuitem', { name: /stop/i })).not.toBeInTheDocument();
  });

  it('hides retry action when backend retryable codes exclude failed error', async () => {
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      if (path === '/runs/run-1/diagnosis') return { retryable: false, recoverable: false };
      if (path === '/runs/run-1') {
        return {
          ...buildRunResponse(),
          status: 'failed',
          error_code: 'ACP_REQUEST_FAILED',
          current_node_id: 'terminal-complete',
          retryable_node_error_codes: ['ACP_TIMEOUT'],
        };
      }
      if (path === '/runs/run-1/nodes') {
        return [{
          node_execution_id: 'node-exec-1',
          node_id: 'ai-clarifying-questions',
          node_kind: 'ai',
          attempt_no: 1,
          status: 'failed',
          started_at: '2026-07-29T11:36:31.467132Z',
          error_code: 'ACP_REQUEST_FAILED',
        }];
      }
      if (path === '/settings/runtime') {
        return { workspace_root: '/tmp/workspace', retryable_node_error_codes: ['ACP_TIMEOUT'] };
      }
      if (path === '/runs/run-1/audit/count') {
        return { count: 0 };
      }
      throw new Error(`Unexpected API path: ${String(path)}`);
    });

    renderView();

    expect(await screen.findByText('Team')).toBeInTheDocument();
    await openRunActions();
    expect(screen.queryByRole('menuitem', { name: /retry from failed node/i })).not.toBeInTheDocument();
  });

  it('opens the run flow graph in top-bottom direction', async () => {
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      if (path === '/runs/run-1') {
        return buildRunResponse();
      }
      if (path === '/runs/run-1/nodes') {
        return [];
      }
      if (path === '/settings/runtime') {
        return { workspace_root: '/tmp/workspace' };
      }
      if (path === '/runs/run-1/audit/count') {
        return { count: 0 };
      }
      throw new Error(`Unexpected API path: ${String(path)}`);
    });

    renderView();

    expect(await screen.findByTestId('live-graph')).toHaveAttribute('data-initial-direction', 'TB');
  });
});

describe('RunDetailView active node auto-select', () => {
  beforeEach(() => {
    useDetailViewSharedSemantics();
    vi.mocked(apiRequest).mockReset();
  });

  afterEach(() => {
    vi.clearAllMocks();
    document.body.innerHTML = '';
  });

  function buildFlowSnapshot(): Record<string, unknown> {
    return {
      nodes: [
        { id: 'nodeA', title: 'Node A' },
        { id: 'nodeB', title: 'Node B' },
      ],
    };
  }

  it('auto-selects the active node and follows current_node_id changes', async () => {
    let currentNodeId = 'nodeA';
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      if (path === '/runs/run-1') {
        return {
          ...buildRunResponse(),
          status: 'running',
          current_node_id: currentNodeId,
          flow_snapshot: buildFlowSnapshot(),
        };
      }
      if (path === '/runs/run-1/nodes') {
        return [];
      }
      if (path === '/settings/runtime') {
        return { workspace_root: '/tmp/workspace' };
      }
      if (path === '/runs/run-1/audit/count') {
        return { count: 0 };
      }
      throw new Error(`Unexpected API path: ${String(path)}`);
    });

    renderView();

    expect(await screen.findByText('Node detail panel: nodeA')).toBeInTheDocument();

    currentNodeId = 'nodeB';
    vi.mocked(apiRequest).mockClear();
    await load5sPoll();

    expect(await screen.findByText('Node detail panel: nodeB')).toBeInTheDocument();
  }, 10000);
});

describe('RunDetailView repeat run', () => {
  beforeEach(() => {
    useDetailViewSharedSemantics();
    vi.mocked(apiRequest).mockReset();
  });

  afterEach(() => {
    vi.clearAllMocks();
    document.body.innerHTML = '';
  });

  function mockRunApi(run: Record<string, unknown>): void {
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      if (path === '/runs/run-1/diagnosis') return { retryable: false, recoverable: false, republishable: true };
      if (path === '/runs/run-1') return run;
      if (path === '/runs/run-1/nodes') return [];
      if (path === '/settings/runtime') return { workspace_root: '/tmp/workspace' };
      if (path === '/runs/run-1/audit/count') return { count: 0 };
      throw new Error(`Unexpected API path: ${String(path)}`);
    });
  }

  it('navigates to run launch prefill for a terminal run', async () => {
    mockRunApi(buildRunResponse());
    const navigatedTo: { current: string | null } = { current: null };
    renderView(navigatedTo);

    await openRunActions();
    expect(await screen.findByRole('link', { name: /repeat run/i })).toHaveAttribute('href', '/run-launch?retryRunId=run-1');
    fireEvent.click(await screen.findByRole('link', { name: /repeat run/i }));

    expect(navigatedTo.current).toBe('/run-launch?retryRunId=run-1');
  });

  it('shows navbar actions without the removed Panels dropdown', async () => {
    mockRunApi(buildRunResponse());
    renderView();

    const actions = await screen.findByRole('button', { name: /actions/i });
    expect(actions).toHaveClass('ant-btn-primary');
    expect(screen.queryByRole('button', { name: /views/i })).not.toBeInTheDocument();
  });

  it('keeps navbar actions green while a run waits at a gate', async () => {
    mockRunApi(buildGateRunResponse());
    renderView();

    const actions = await screen.findByRole('button', { name: /actions/i });
    expect(actions).toHaveClass('ant-btn-primary');
    await openRunActions();
    expect(screen.getByRole('menuitem', { name: /stop/i })).toBeInTheDocument();
  });

  it('hides repeat run action for an active run', async () => {
    mockRunApi(buildGateRunResponse());
    renderView();

    expect(await screen.findByText('Team')).toBeInTheDocument();
    await openRunActions();
    expect(screen.queryByRole('menuitem', { name: /repeat run/i })).not.toBeInTheDocument();
  });

  it('hides repeat run action for publish_failed run', async () => {
    mockRunApi({ ...buildRunResponse(), status: 'publish_failed' });
    renderView();

    expect(await screen.findByText('Team')).toBeInTheDocument();
    await openRunActions();
    expect(screen.queryByRole('menuitem', { name: /repeat run/i })).not.toBeInTheDocument();
    const retryPublish = screen.getByRole('menuitem', { name: /retry publish/i });
    expect(retryPublish.querySelector('.ant-dropdown-menu-item-icon svg')).not.toBeNull();
  });

  it('hides repeat run action for a debug run', async () => {
    mockRunApi({ ...buildRunResponse(), debug_mode: true });
    renderView();

    expect(await screen.findByText('Team')).toBeInTheDocument();
    // доступных действий нет — выпадашка «Actions» не рендерится вовсе
    expect(screen.queryByRole('button', { name: /actions/i })).not.toBeInTheDocument();
    expect(screen.queryByTestId('repeat-run')).not.toBeInTheDocument();
  });
});

describe('RunDetailView browser notification ownership', () => {
  beforeEach(() => {
    useDetailViewSharedSemantics();
    vi.mocked(apiRequest).mockReset();
    window.sessionStorage.removeItem(NOTIFIED_GATES_STORAGE_KEY);
  });

  afterEach(() => {
    vi.clearAllMocks();
    document.body.innerHTML = '';
  });

  it('does not show a delayed gate notification after navigating to another run', async () => {
    let resolvePermission!: (permission: NotificationPermission) => void;
    const permission = new Promise<NotificationPermission>((resolve) => {
      resolvePermission = resolve;
    });
    const notificationConstructor = vi.fn();
    class FakeNotification {
      static permission: NotificationPermission = 'default';
      static requestPermission = vi.fn(() => permission);

      constructor(title: string, options?: NotificationOptions) {
        notificationConstructor(title, options);
      }
    }
    const originalNotification = window.Notification;
    Object.defineProperty(window, 'Notification', {
      configurable: true,
      value: FakeNotification,
    });
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      if (path === '/runs/run-1') return buildGateRunResponse();
      if (path === '/runs/run-1/nodes') return [];
      if (path === '/runs/run-2') return { ...buildRunResponse(), run_id: 'run-2' };
      if (path === '/runs/run-2/nodes') return [];
      if (path === '/settings/runtime') return { workspace_root: '/tmp/workspace' };
      if (path === '/runs/run-1/audit/count' || path === '/runs/run-2/audit/count') return { count: 0 };
      throw new Error(`Unexpected API path: ${String(path)}`);
    });
    const { rerender, unmount } = render(
      <MemoryRouter>
        <RunDetailView runId="run-1" />
      </MemoryRouter>,
    );
    await screen.findByText('Human gate panel');
    expect(FakeNotification.requestPermission).toHaveBeenCalledTimes(1);

    rerender(
      <MemoryRouter>
        <RunDetailView runId="run-2" />
      </MemoryRouter>,
    );
    await screen.findByText('Team');
    await act(async () => {
      resolvePermission('granted');
      await permission;
    });

    expect(notificationConstructor).not.toHaveBeenCalled();
    unmount();
    restoreNotification(originalNotification);
  });

  it('keeps a delayed notification owned when polling refreshes the same gate', async () => {
    let resolvePermission!: (permission: NotificationPermission) => void;
    const permission = new Promise<NotificationPermission>((resolve) => {
      resolvePermission = resolve;
    });
    const notificationConstructor = vi.fn();
    class FakeNotification {
      static permission: NotificationPermission = 'default';
      static requestPermission = vi.fn(() => permission);

      constructor(title: string, options?: NotificationOptions) {
        notificationConstructor(title, options);
      }
    }
    const originalNotification = window.Notification;
    Object.defineProperty(window, 'Notification', {
      configurable: true,
      value: FakeNotification,
    });
    let runFetches = 0;
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      if (path === '/runs/run-1') {
        runFetches += 1;
        return { ...buildGateRunResponse(), updated_at: `poll-${runFetches}` };
      }
      if (path === '/runs/run-1/nodes') return [];
      if (path === '/settings/runtime') return { workspace_root: '/tmp/workspace' };
      if (path === '/runs/run-1/audit/count') return { count: 0 };
      throw new Error(`Unexpected API path: ${String(path)}`);
    });
    const { unmount } = render(
      <MemoryRouter>
        <RunDetailView runId="run-1" />
      </MemoryRouter>,
    );
    await screen.findByText('Human gate panel');
    await vi.waitFor(() => expect(runFetches).toBeGreaterThanOrEqual(2));

    await act(async () => {
      resolvePermission('granted');
      await permission;
    });

    expect(notificationConstructor).toHaveBeenCalledTimes(1);
    unmount();
    restoreNotification(originalNotification);
  });
});

describe('RunDetailView cleared run', () => {
  beforeEach(() => {
    useDetailViewSharedSemantics();
    vi.mocked(apiRequest).mockReset();
  });

  afterEach(() => {
    vi.clearAllMocks();
    document.body.innerHTML = '';
  });

  it('shows the cleared badge, disables node retry, and keeps the full-flow restart', async () => {
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      if (path === '/runs/run-1/diagnosis') return { retryable: false, recoverable: false };
      if (path === '/runs/run-1') {
        return {
          ...buildRunResponse(),
          status: 'failed',
          current_node_id: 'ai-node',
          error_code: 'AGENT_EXECUTION_FAILED',
          retryable_node_error_codes: ['AGENT_EXECUTION_FAILED'],
          cleared_at: '2026-09-01T00:00:00Z',
        };
      }
      if (path === '/runs/run-1/nodes') {
        return [{
          node_execution_id: 'ne-1',
          run_id: 'run-1',
          node_id: 'ai-node',
          node_kind: 'ai',
          attempt_no: 1,
          status: 'failed',
          error_code: 'AGENT_EXECUTION_FAILED',
          started_at: '2026-08-31T00:00:00Z',
          finished_at: '2026-08-31T00:01:00Z',
        }];
      }
      if (path === '/settings/runtime') return { workspace_root: '/tmp/workspace' };
      if (path === '/runs/run-1/audit/count') return { count: 0 };
      throw new Error(`Unexpected API path: ${String(path)}`);
    });
    renderView();

    expect(await screen.findByTestId('run-cleared-tag')).toBeInTheDocument();
    expect(screen.getByTestId('run-cleared-tag')).toHaveTextContent('Cleared');
    await openRunActions();
    expect(screen.queryByRole('menuitem', { name: /retry from failed node/i })).not.toBeInTheDocument();
    expect(screen.getByTestId('repeat-run')).toBeInTheDocument();
  });

  it('keeps node retry enabled for a non-cleared failed run', async () => {
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      if (path === '/runs/run-1/diagnosis') return { retryable: true, recoverable: false, code: 'AGENT_EXECUTION_FAILED' };
      if (path === '/runs/run-1') {
        return {
          ...buildRunResponse(),
          status: 'failed',
          current_node_id: 'ai-node',
          error_code: 'AGENT_EXECUTION_FAILED',
          retryable_node_error_codes: ['AGENT_EXECUTION_FAILED'],
          failure_snapshot_available: true,
        };
      }
      if (path === '/runs/run-1/nodes') {
        return [{
          node_execution_id: 'ne-1',
          run_id: 'run-1',
          node_id: 'ai-node',
          node_kind: 'ai',
          attempt_no: 1,
          status: 'failed',
          error_code: 'AGENT_EXECUTION_FAILED',
          started_at: '2026-08-31T00:00:00Z',
          finished_at: '2026-08-31T00:01:00Z',
        }];
      }
      if (path === '/settings/runtime') return { workspace_root: '/tmp/workspace' };
      if (path === '/runs/run-1/audit/count') return { count: 0 };
      throw new Error(`Unexpected API path: ${String(path)}`);
    });
    renderView();

    await openRunActions();
    expect(await screen.findByRole('menuitem', { name: /retry from failed node/i })).toBeInTheDocument();
    expect(screen.getByRole('menuitem', { name: /push to git/i })).toBeInTheDocument();
    expect(screen.queryByTestId('run-cleared-tag')).not.toBeInTheDocument();
  });
});

describe('RunDetailView cleared run actions', () => {
  beforeEach(() => {
    useDetailViewSharedSemantics();
    vi.mocked(apiRequest).mockReset();
    window.sessionStorage.removeItem(NOTIFIED_GATES_STORAGE_KEY);
    if ('Notification' in window && window.Notification === undefined) {
      delete (window as { Notification?: unknown }).Notification;
    }
  });

  afterEach(() => {
    vi.clearAllMocks();
    document.body.innerHTML = '';
  });

  function mockClearedRunApi(run: Record<string, unknown>): void {
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      if (path === '/runs/run-1/diagnosis') return { retryable: false, recoverable: false, republishable: false };
      if (path === '/runs/run-1') return run;
      if (path === '/runs/run-1/nodes') return [];
      if (path === '/settings/runtime') return { workspace_root: '/tmp/workspace' };
      if (path === '/runs/run-1/audit/count') return { count: 0 };
      throw new Error(`Unexpected API path: ${String(path)}`);
    });
  }

  function postedPathsContaining(fragment: string): string[] {
    return vi.mocked(apiRequest).mock.calls
      .map(([path]) => String(path))
      .filter((path) => path.includes(fragment));
  }

  it('hides recover for a crashed cleared run and posts nothing', async () => {
    mockClearedRunApi({ ...buildRunResponse(), status: 'crashed', cleared_at: '2026-09-01T00:00:00Z' });
    renderView();

    await openRunActions();
    expect(screen.queryByRole('menuitem', { name: /recover run/i })).not.toBeInTheDocument();

    expect(postedPathsContaining('/recover')).toHaveLength(0);
  });

  it('hides retry publish for a publish_failed cleared run and posts nothing', async () => {
    mockClearedRunApi({ ...buildRunResponse(), status: 'publish_failed', cleared_at: '2026-09-01T00:00:00Z' });
    renderView();

    expect(await screen.findByText('Team')).toBeInTheDocument();
    // publish_failed активен — остаются Stop; повтор публикации недоступен
    await openRunActions();
    expect(screen.queryByRole('menuitem', { name: /retry publish/i })).not.toBeInTheDocument();

    expect(postedPathsContaining('/publish/retry')).toHaveLength(0);
  });

  it('shows the failure snapshot for an eligible unknown-error run and lists each repository', async () => {
    mockClearedRunApi({
      ...buildRunResponse(),
      status: 'failed',
      error_code: 'UNKNOWN_FAILURE',
      failure_snapshot_available: true,
      repositories: [{ alias: 'main', repo_url: 'https://example.com/main.git' },
        { alias: 'api', repo_url: 'https://example.com/api.git' }],
    });
    renderView();

    await openRunActions();
    const snapshot = await screen.findByRole('menuitem', { name: /push to git/i });
    fireEvent.click(snapshot);

    expect((await screen.findAllByText('Save failed run files to the remote?')).length).toBeGreaterThan(0);
    expect(screen.getByText('main → failure/run-1')).toBeInTheDocument();
    expect(screen.getByText('api → failure/run-1')).toBeInTheDocument();
    const field = screen.getByRole('textbox', { name: /branch .*optional/i });
    expect(field).toHaveAccessibleDescription(/leave this field empty to push to the default branch/i);
    expect(screen.getByText('Default')).toBeInTheDocument();
    fireEvent.change(field, { target: { value: 'feature/71' } });
    expect(screen.queryByText('Default')).not.toBeInTheDocument();
    expect(screen.getByText('main → feature/71')).toBeInTheDocument();
    expect(screen.getByText('api → feature/71')).toBeInTheDocument();
    fireEvent.change(field, { target: { value: '  ' } });
    expect(screen.getByText('Default')).toBeInTheDocument();
    expect(screen.getByText('main → failure/run-1')).toBeInTheDocument();
    expect(postedPathsContaining('/failure-snapshots')).toHaveLength(0);
    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
    expect(postedPathsContaining('/failure-snapshots')).toHaveLength(0);
  });

  it('shows a disabled snapshot action while the Run worker is offline', async () => {
    mockClearedRunApi({ ...buildRunResponse(), status: 'failed', failure_snapshot_available: null });
    renderView();

    await openRunActions();
    const snapshot = screen.getByRole('menuitem', { name: /save to git .*run worker unavailable/i });
    expect(snapshot).toHaveAttribute('aria-disabled', 'true');
    fireEvent.click(snapshot);
    expect(postedPathsContaining('/failure-snapshots')).toHaveLength(0);
  });

  it('hides the failure snapshot for a cleared run and does not use legacy flag', async () => {
    mockClearedRunApi({
      ...buildRunResponse(),
      status: 'failed',
      error_code: 'AGENT_EXECUTION_FAILED',
      cleared_at: '2026-09-01T00:00:00Z',
      force_publish_available: true,
    });
    renderView();

    await openRunActions();
    expect(screen.queryByRole('menuitem', { name: /push to git/i })).not.toBeInTheDocument();

    expect(postedPathsContaining('/publish/force')).toHaveLength(0);
  });

  it('hides the failure snapshot when the server flag is absent in local mode', async () => {
    mockClearedRunApi({
      ...buildRunResponse(),
      status: 'failed',
      publish_mode: 'local',
      force_publish_available: true,
    });
    renderView();

    await openRunActions();
    expect(screen.queryByRole('menuitem', { name: /push to git/i })).not.toBeInTheDocument();
    expect(postedPathsContaining('/failure-snapshots')).toHaveLength(0);
  });

  it('uses the server availability flag as the sole snapshot menu condition', async () => {
    mockClearedRunApi({
      ...buildRunResponse(),
      status: 'failed',
      publish_mode: 'local',
      failure_snapshot_available: true,
    });
    renderView();

    await openRunActions();
    expect(screen.getByRole('menuitem', { name: /push to git/i })).toBeInTheDocument();
    expect(postedPathsContaining('/failure-snapshots')).toHaveLength(0);
  });

  it('shows the cleared-run alert instead of the human gate panel on the Gate tab', async () => {
    mockClearedRunApi({ ...buildGateRunResponse(), cleared_at: '2026-09-01T00:00:00Z' });
    renderView();

    expect(await screen.findByText(
      'Run workspace was cleaned: node retry is unavailable, only a full flow restart is possible',
    )).toBeInTheDocument();
    expect(screen.queryByText('Human gate panel')).not.toBeInTheDocument();
  });
});

describe('RunListView search debounce', () => {
  beforeEach(() => {
    useListViewSharedSemantics();
    vi.clearAllMocks();
    mockListApi();
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.clearAllMocks();
    document.body.innerHTML = '';
  });

  it('sends the typed search once after 300ms with page reset to 0', async () => {
    vi.useFakeTimers();
    renderListView();
    expect(fetchRunsMock).toHaveBeenCalledTimes(1);

    const search = screen.getByPlaceholderText('Search run id, flow, branch, node');
    fireEvent.change(search, { target: { value: 'f' } });
    fireEvent.change(search, { target: { value: 'fe' } });
    fireEvent.change(search, { target: { value: 'fea' } });

    await act(async () => { await vi.advanceTimersByTimeAsync(299); });
    expect(fetchRunsMock).toHaveBeenCalledTimes(1);

    await act(async () => { await vi.advanceTimersByTimeAsync(1); });
    expect(fetchRunsMock).toHaveBeenCalledTimes(2);
    expect(fetchRunsMock).toHaveBeenLastCalledWith({
      page: 0,
      size: 10,
      debugMode: false,
      createdBy: null,
      projectId: null,
      statuses: null,
      search: 'fea',
    }, expect.any(AbortSignal));
  });

  it('fetches exactly once on mount without search input, even past the debounce window', async () => {
    vi.useFakeTimers();
    renderListView();

    await act(async () => { await vi.advanceTimersByTimeAsync(400); });

    expect(fetchRunsMock).toHaveBeenCalledTimes(1);
    expect(fetchRunsMock).toHaveBeenCalledWith({
      page: 0,
      size: 10,
      debugMode: false,
      createdBy: null,
      projectId: null,
      statuses: null,
      search: null,
    }, expect.any(AbortSignal));
  });
});

describe('RunListView pagination', () => {
  beforeEach(() => {
    useListViewSharedSemantics();
    vi.clearAllMocks();
    mockListApi([{ run_id: 'run-1', project_id: 'p-1', flow_canonical_name: 'idea-to-dev@1.0' }], 25);
  });

  afterEach(() => {
    vi.clearAllMocks();
    document.body.innerHTML = '';
  });

  it('requests the second server page when antd page 2 is clicked', async () => {
    renderListView();

    expect(await screen.findByText('idea-to-dev@1.0')).toBeInTheDocument();
    fireEvent.click(screen.getByTitle('2'));

    await waitFor(() => expect(fetchRunsMock).toHaveBeenLastCalledWith(
      expect.objectContaining({ page: 1 }), expect.any(AbortSignal),
    ));
  });
});

describe('RunListView cleared runs', () => {
  beforeEach(() => {
    useListViewSharedSemantics();
    vi.clearAllMocks();
    mockListApi([
      { run_id: 'run-1', project_id: 'p-1', flow_canonical_name: 'flow-a@1.0' },
      {
        run_id: 'run-2',
        project_id: 'p-1',
        flow_canonical_name: 'flow-b@1.0',
        status: 'failed',
        cleared_at: '2026-09-01T00:00:00Z',
      },
    ]);
  });

  afterEach(() => {
    vi.clearAllMocks();
    document.body.innerHTML = '';
  });

  it('marks only the cleared run with the cleared icon', async () => {
    renderListView();

    expect(await screen.findAllByTestId('run-cleared-icon')).toHaveLength(1);
  });
});

describe('RunListView approval phases', () => {
  beforeEach(() => {
    useListViewSharedSemantics();
  });

  afterEach(() => { document.body.innerHTML = ''; });

  it('shows all current approval phases with an actionable status tone', async () => {
    mockListApi([
      { run_id: 'r1', status: 'waiting_gate', current_gate: { status: 'awaiting_assignee_decision' } },
      { run_id: 'r2', status: 'waiting_gate', current_gate: { status: 'review_in_progress' } },
      { run_id: 'r3', status: 'waiting_gate', current_gate: { status: 'awaiting_final_assignee_decision' } },
    ]);
    renderListView();
    for (const label of ['Awaiting Assignee Decision', 'Review In Progress', 'Awaiting Final Assignee Decision']) {
      const tag = await screen.findByText(label);
      expect(tag).toHaveClass('status-chip-warn');
    }
  });
});

describe('RunListView row navigation', () => {
  beforeEach(() => {
    useListViewSharedSemantics();
    vi.clearAllMocks();
    mockListApi();
  });

  afterEach(() => { document.body.innerHTML = ''; });

  const run = {
    run_id: 'run-1',
    project_id: 'project-1',
    status: 'completed',
    flow_canonical_name: 'idea-to-dev@1.0',
    target_branch: 'main',
  };

  it('renders the primary cell as a link for native middle-click and open-in-new-tab', async () => {
    mockListApi([run]);
    renderListView();
    const link = await screen.findByTestId('run-list-row-link');
    // TEAM_MEMBER → run-console (getRunDetailPath); в приложении HashRouter
    // добавит '#' к href, MemoryRouter рендерит путь как есть
    expect(link.getAttribute('href')).toBe('/run-console?runId=run-1');
  });

  it('middle-click on a row opens the run in a new tab without in-app navigation', async () => {
    const openSpy = vi.spyOn(window, 'open').mockReturnValue(null);
    mockListApi([run]);
    const navigate = renderListView();
    const row = await screen.findByText('idea-to-dev@1.0');
    // fireEvent.auxClick недоступен в этой версии testing-library — диспатчим нативно
    fireEvent(
      row.closest('tr') as HTMLElement,
      new MouseEvent('auxclick', { bubbles: true, button: 1 }),
    );
    expect(openSpy).toHaveBeenCalledWith(
      '/run-console?runId=run-1',
      '_blank', 'noopener',
    );
    expect(navigate).not.toHaveBeenCalled();
    openSpy.mockRestore();
  });

  it('middle-click on the nested link does not also open through the row', async () => {
    const open = vi.spyOn(window, 'open').mockReturnValue(null);
    mockListApi([run]);
    const navigate = renderListView();
    const link = await screen.findByTestId('run-list-row-link');
    fireEvent(link, new MouseEvent('auxclick', { bubbles: true, button: 1 }));
    expect(open).not.toHaveBeenCalled();
    expect(navigate).not.toHaveBeenCalled();
    open.mockRestore();
  });

  it('left-click on the link does not double-navigate through the row handler', async () => {
    mockListApi([run]);
    const navigate = renderListView();
    const link = await screen.findByTestId('run-list-row-link');
    fireEvent.click(link);
    // stopPropagation в Link: клик уходит в роутер, а не в row onClick
    expect(navigate).not.toHaveBeenCalled();
  });

  it('cmd+click anywhere on the row opens the run in a new tab', async () => {
    const openSpy = vi.spyOn(window, 'open').mockReturnValue(null);
    mockListApi([run]);
    const navigate = renderListView();
    const row = await screen.findByText('idea-to-dev@1.0');
    fireEvent.click(row.closest('tr') as HTMLElement, { metaKey: true });
    expect(openSpy).toHaveBeenCalledWith(
      '/run-console?runId=run-1',
      '_blank', 'noopener',
    );
    expect(navigate).not.toHaveBeenCalled();
    openSpy.mockRestore();
  });
});
