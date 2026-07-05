import {
  afterEach, beforeEach, describe, expect, it, vi,
} from 'vitest';
import { act, render, screen } from '@testing-library/react';
import RunDetailView from './RunDetailView.jsx';
import { apiRequest } from '../../api/request.js';

vi.mock('../../api/request.js', () => ({
  apiRequest: vi.fn(),
}));

vi.mock('../HeaderActionsPortal.jsx', () => ({
  default: ({ children }) => <>{children}</>,
}));

vi.mock('../HeaderBreadcrumbChipsPortal.jsx', () => ({
  default: ({ children }) => <>{children}</>,
}));

vi.mock('../StatusTag.jsx', () => ({
  default: ({ value }) => <span>{value}</span>,
  formatStatusLabel: (value) => value,
}));

vi.mock('./HumanGatePanel.jsx', () => ({
  default: () => <div>Human gate panel</div>,
}));

vi.mock('./RunCodeEditor.jsx', () => ({
  default: () => <div>Run code editor</div>,
}));

vi.mock('./LiveGraph.jsx', () => ({
  default: () => <div>Live graph</div>,
}));

vi.mock('./NodeDetailPanel.jsx', () => ({
  default: ({ nodeModel }) => (
    <div>Node detail panel: {nodeModel?.id || 'none'}</div>
  ),
}));

vi.mock('./NodeExecDuration.jsx', () => ({
  default: () => <span>0s</span>,
}));

vi.mock('../../hooks/useFullscreen.js', () => ({
  useFullscreen: () => [false, vi.fn()],
}));

function buildRunResponse() {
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

describe('RunDetailView run summary', () => {
  beforeEach(() => {
    apiRequest.mockReset();
  });

  afterEach(() => {
    vi.clearAllMocks();
    document.body.innerHTML = '';
  });

  it('shows team from runtime api instead of publish status', async () => {
    apiRequest.mockImplementation(async (path) => {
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
      throw new Error(`Unexpected API path: ${path}`);
    });

    render(<RunDetailView runId="run-1" />);

    expect(await screen.findByText('Team')).toBeInTheDocument();
    expect(await screen.findByText('Platform Team')).toBeInTheDocument();
    expect(screen.queryByText('Publish Status')).not.toBeInTheDocument();
  });
});

describe('RunDetailView active node auto-select', () => {
  beforeEach(() => {
    apiRequest.mockReset();
  });

  afterEach(() => {
    vi.clearAllMocks();
    document.body.innerHTML = '';
  });

  function buildFlowSnapshot() {
    return {
      nodes: [
        { id: 'nodeA', title: 'Node A' },
        { id: 'nodeB', title: 'Node B' },
      ],
    };
  }

  it('auto-selects the active node and follows current_node_id changes', async () => {
    let currentNodeId = 'nodeA';
    apiRequest.mockImplementation(async (path) => {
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
      throw new Error(`Unexpected API path: ${path}`);
    });

    render(<RunDetailView runId="run-1" />);

    expect(await screen.findByText('Node detail panel: nodeA')).toBeInTheDocument();

    currentNodeId = 'nodeB';
    apiRequest.mockClear();
    await load2sPoll();

    expect(await screen.findByText('Node detail panel: nodeB')).toBeInTheDocument();
  });
});

// Триггерит один цикл фонового поллинга RunDetailView (интервал 2с).
async function load2sPoll() {
  await act(async () => {
    await new Promise((resolve) => setTimeout(resolve, 2100));
  });
}
