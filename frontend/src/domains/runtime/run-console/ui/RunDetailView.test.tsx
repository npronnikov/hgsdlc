import {
  afterEach, beforeEach, describe, expect, it, vi,
} from 'vitest';
import { act, fireEvent, render, screen } from '@testing-library/react';
import type { JSX } from 'react';
import { MemoryRouter, useLocation } from 'react-router-dom';
import { RunDetailView } from './RunDetailView';
import { apiRequest } from '@shared/api/request';
import { NOTIFIED_GATES_STORAGE_KEY } from '@domains/runtime/lib/notifiedGates';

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

vi.mock('@domains/runtime/run-detail', () => ({
  RunCodeEditor: () => <div>Run code editor</div>,
  HumanGatePanel: ({
    onTakeoverStarted,
  }: {
    onTakeoverStarted?: (result: { mode: 'local' | 'ide' }) => void;
  }) => (
    <div>
      <div>Human gate panel</div>
      <button type="button" onClick={() => onTakeoverStarted?.({ mode: 'local' })}>
        Start local takeover
      </button>
      <button type="button" onClick={() => onTakeoverStarted?.({ mode: 'ide' })}>
        Start IDE takeover
      </button>
    </div>
  ),
  NodeDetailPanel: ({ nodeModel }: { nodeModel: { id?: string } | null }) => (
    <div>Node detail panel: {nodeModel?.id || 'none'}</div>
  ),
  NodeExecDuration: () => <span>0s</span>,
}));

vi.mock('@domains/runtime/flow-graph', () => ({
  LiveGraph: ({ initialDirection }: { initialDirection?: string }) => (
    <div data-testid="live-graph" data-initial-direction={initialDirection || ''}>Live graph</div>
  ),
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

describe('RunDetailView takeover navigation', () => {
  beforeEach(() => {
    vi.mocked(apiRequest).mockReset();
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
    expect(screen.queryByRole('button', { name: /stop/i })).not.toBeInTheDocument();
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
    expect(screen.queryByText('Retry node')).not.toBeInTheDocument();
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

    fireEvent.click(await screen.findByRole('button', { name: /repeat run/i }));

    expect(navigatedTo.current).toBe('/run-launch?retryRunId=run-1');
  });

  it('hides repeat run action for an active run', async () => {
    mockRunApi(buildGateRunResponse());
    renderView();

    expect(await screen.findByText('Team')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /repeat run/i })).not.toBeInTheDocument();
  });

  it('hides repeat run action for publish_failed run', async () => {
    mockRunApi({ ...buildRunResponse(), status: 'publish_failed' });
    renderView();

    expect(await screen.findByText('Team')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /repeat run/i })).not.toBeInTheDocument();
  });

  it('hides repeat run action for a debug run', async () => {
    mockRunApi({ ...buildRunResponse(), debug_mode: true });
    renderView();

    expect(await screen.findByText('Team')).toBeInTheDocument();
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
    const retryNode = await screen.findByRole('button', { name: /retry node/i });
    expect(retryNode).toBeDisabled();
    expect(screen.getByTestId('repeat-run')).toBeEnabled();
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

    const retryNode = await screen.findByRole('button', { name: /retry node/i });
    expect(retryNode).toBeEnabled();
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

  it('disables recover for a crashed cleared run and posts nothing on click', async () => {
    mockClearedRunApi({ ...buildRunResponse(), status: 'crashed', cleared_at: '2026-09-01T00:00:00Z' });
    renderView();

    const recover = await screen.findByRole('button', { name: /recover run/i });
    expect(recover).toBeDisabled();
    fireEvent.click(recover);

    expect(postedPathsContaining('/recover')).toHaveLength(0);
  });

  it('disables retry publish for a publish_failed cleared run and posts nothing on click', async () => {
    mockClearedRunApi({ ...buildRunResponse(), status: 'publish_failed', cleared_at: '2026-09-01T00:00:00Z' });
    renderView();

    const retryPublish = await screen.findByRole('button', { name: /retry publish/i });
    expect(retryPublish).toBeDisabled();
    fireEvent.click(retryPublish);

    expect(postedPathsContaining('/publish/retry')).toHaveLength(0);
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
