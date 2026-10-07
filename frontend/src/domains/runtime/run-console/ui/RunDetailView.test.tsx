import {
  afterEach, beforeEach, describe, expect, it, vi,
} from 'vitest';
import { act, fireEvent, render, screen } from '@testing-library/react';
import type { LiveGraphProps } from '@domains/runtime/flow-graph';
import type { JSX } from 'react';
import { MemoryRouter, useLocation } from 'react-router-dom';
import { RunDetailView } from './RunDetailView';
import { apiRequest } from '@shared/api/request';
import { NOTIFIED_GATES_STORAGE_KEY } from '@domains/runtime/lib/notifiedGates';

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

vi.mock('@app/shell', () => ({
  HeaderActionsPortal: ({ children }: { children: JSX.Element | JSX.Element[] }) => <>{children}</>,
  HeaderBreadcrumbChipsPortal: ({ children }: { children: JSX.Element | JSX.Element[] }) => <>{children}</>,
}));

vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  return {
    ...actual,
    StatusTag: ({ value }: { value: string }) => <span>{value}</span>,
    formatStatusLabel: (value: string) => value,
    message: { ...actual.message, info: vi.fn() },
    // useFullscreen здесь не используется в тестах, но реальный компонент его зовёт —
    // возвращаем стабильную заглушку, чтобы не зависеть от jsdom fullscreen API.
    useFullscreen: () => [false, vi.fn()],
  };
});

vi.mock('@domains/runtime/run-detail', async () => {
  const { useEffect, useState } = await import('react');
  return {
    RunCodeEditor: () => {
      useEffect(() => {
        keepAliveProbe.runCodeEditorMounts += 1;
      }, []);
      return <div>Run code editor</div>;
    },
    HumanGatePanel: ({
      onTakeoverStarted,
    }: {
      onTakeoverStarted?: (result: { mode: 'local' | 'ide' }) => void;
    }) => {
      useEffect(() => {
        keepAliveProbe.humanGatePanelMounts += 1;
      }, []);
      // Локальный стейт как у useGateBuffer: keep-alive обязан сохранять его
      // между табами, а не только избегать ремоунта.
      const [draft, setDraft] = useState('');
      return (
        <div>
          <div>Human gate panel</div>
          <input
            aria-label="gate rework draft"
            value={draft}
            onChange={(event) => setDraft(event.target.value)}
          />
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

vi.mock('@domains/runtime/flow-graph', () => ({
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
}));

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

describe('RunDetailView timeline graph navigation', () => {
  beforeEach(() => {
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

  it('opens a hidden graph when an execution is selected', async () => {
    window.localStorage.setItem('runConsole.hiddenPanels', JSON.stringify(['graph']));
    mockTimeline();
    renderView();
    const entry = await screen.findByRole('button', { name: /start.*#1/ });
    expect(screen.queryByTestId('live-graph')).not.toBeInTheDocument();
    fireEvent.click(entry);
    expect(screen.getByTestId('live-graph')).toHaveAttribute('data-focus-node', 'start');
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

// Действия рана упакованы в выпадашку «Actions» — открываем её перед поиском пунктов меню.
async function openRunActions(): Promise<void> {
  fireEvent.click(await screen.findByRole('button', { name: /actions/i }));
  await screen.findByRole('menu');
}

describe('RunDetailView takeover navigation', () => {
  beforeEach(() => {
    vi.mocked(apiRequest).mockReset();
    keepAliveProbe.humanGatePanelMounts = 0;
    keepAliveProbe.runCodeEditorMounts = 0;
  });

  afterEach(() => {
    vi.clearAllMocks();
    document.body.innerHTML = '';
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
    vi.mocked(apiRequest).mockReset();
  });

  afterEach(() => {
    vi.clearAllMocks();
    document.body.innerHTML = '';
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
    expect(screen.queryByRole('menuitem', { name: /retry node/i })).not.toBeInTheDocument();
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
    await load2sPoll();

    expect(await screen.findByText('Node detail panel: nodeB')).toBeInTheDocument();
  });
});

// Триггерит один цикл фонового поллинга RunDetailView (интервал 2с).
async function load2sPoll(): Promise<void> {
  await act(async () => {
    await new Promise((resolve) => {
      setTimeout(resolve, 2100);
    });
  });
}

describe('RunDetailView repeat run', () => {
  beforeEach(() => {
    vi.mocked(apiRequest).mockReset();
  });

  afterEach(() => {
    vi.clearAllMocks();
    document.body.innerHTML = '';
  });

  function mockRunApi(run: Record<string, unknown>): void {
    vi.mocked(apiRequest).mockImplementation(async (path) => {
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
    fireEvent.click(await screen.findByRole('menuitem', { name: /repeat run/i }));

    expect(navigatedTo.current).toBe('/run-launch?retryRunId=run-1');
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
    vi.mocked(apiRequest).mockReset();
  });

  afterEach(() => {
    vi.clearAllMocks();
    document.body.innerHTML = '';
  });

  it('shows the cleared badge, disables node retry, and keeps the full-flow restart', async () => {
    vi.mocked(apiRequest).mockImplementation(async (path) => {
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
    expect(screen.queryByRole('menuitem', { name: /retry node/i })).not.toBeInTheDocument();
    expect(screen.getByTestId('repeat-run')).toBeInTheDocument();
  });

  it('keeps node retry enabled for a non-cleared failed run', async () => {
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      if (path === '/runs/run-1') {
        return {
          ...buildRunResponse(),
          status: 'failed',
          current_node_id: 'ai-node',
          error_code: 'AGENT_EXECUTION_FAILED',
          retryable_node_error_codes: ['AGENT_EXECUTION_FAILED'],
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
    expect(await screen.findByRole('menuitem', { name: /retry node/i })).toBeInTheDocument();
    expect(screen.queryByTestId('run-cleared-tag')).not.toBeInTheDocument();
  });
});

describe('RunDetailView cleared run actions', () => {
  beforeEach(() => {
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

  it('shows force publish for an eligible failed run and asks for confirmation', async () => {
    mockClearedRunApi({
      ...buildRunResponse(),
      status: 'failed',
      error_code: 'AGENT_EXECUTION_FAILED',
      force_publish_available: true,
    });
    renderView();

    await openRunActions();
    const forcePublish = await screen.findByRole('menuitem', { name: /publish changes/i });
    // перед пунктом — иконка стрелки вверх
    expect(forcePublish.querySelector('.ant-dropdown-menu-item-icon svg')).not.toBeNull();
    fireEvent.click(forcePublish);

    // antd дублирует текст заголовка в .ant-modal-title и .ant-modal-header — берём все совпадения
    const modalTitles = await screen.findAllByText('Publish work of the failed run?');
    expect(modalTitles.length).toBeGreaterThan(0);
    expect(postedPathsContaining('/publish/force')).toHaveLength(0);
  });

  it('hides force publish for a failed cleared run and posts nothing', async () => {
    mockClearedRunApi({
      ...buildRunResponse(),
      status: 'failed',
      error_code: 'AGENT_EXECUTION_FAILED',
      cleared_at: '2026-09-01T00:00:00Z',
    });
    renderView();

    await openRunActions();
    expect(screen.queryByRole('menuitem', { name: /publish changes/i })).not.toBeInTheDocument();

    expect(postedPathsContaining('/publish/force')).toHaveLength(0);
  });

  it('hides force publish for a failed run without the server flag', async () => {
    mockClearedRunApi({
      ...buildRunResponse(),
      status: 'failed',
      error_code: 'CHECKOUT_FAILED',
    });
    renderView();

    await openRunActions();
    expect(screen.queryByRole('menuitem', { name: /publish changes/i })).not.toBeInTheDocument();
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
