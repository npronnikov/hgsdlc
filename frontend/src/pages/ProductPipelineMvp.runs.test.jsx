import {
  afterEach, beforeEach, describe, expect, it, vi,
} from 'vitest';
import {
  render, screen, waitFor, within,
} from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import ProductPipeline from './ProductPipelineMvp.jsx';
import { apiRequest } from '../api/request.js';

const authState = {
  user: { roles: ['PRODUCT_OWNER'] },
};

vi.mock('../api/request.js', () => ({
  apiRequest: vi.fn(),
}));

vi.mock('../auth/AuthContext.jsx', () => ({
  useAuth: () => authState,
}));

vi.mock('../components/HumanFormViewer.jsx', () => ({
  default: () => <div>Human form viewer</div>,
  isHumanForm: () => null,
  validateHumanForm: () => null,
}));

function renderPage(route = '/product-pipeline') {
  return render(
    <MemoryRouter initialEntries={[route]}>
      <ProductPipeline />
    </MemoryRouter>,
  );
}

const productProject = {
  id: 'project-1',
  name: 'Roadmap',
  repositories: [
    {
      id: 'repo-main',
      alias: 'main',
      repo_url: 'https://example.com/roadmap.git',
      default_branch: 'main',
    },
    {
      id: 'repo-api',
      alias: 'api',
      repo_url: 'https://example.com/api.git',
      default_branch: 'develop',
    },
  ],
};

function buildRunResponse({
  runId = 'run-1',
  projectId = 'project-1',
  status = 'waiting_gate',
  currentNodeId = 'review-change',
  gateKind = 'human_approval',
  assigneeRole = 'PRODUCT_OWNER',
  gateInstructions = 'Review snapshot changes.',
  flowSnapshotNodes = [
    { id: 'draft-solution', title: 'Draft Solution', type: 'ai' },
    { id: 'review-change', title: 'Review', type: 'human_approval' },
    { id: 'complete', title: 'Complete', type: 'terminal' },
  ],
} = {}) {
  return {
    run_id: runId,
    project_id: projectId,
    created_at: '2026-07-02T10:00:00Z',
    status,
    current_node_id: currentNodeId,
    current_gate: {
      gate_id: 'gate-1',
      run_id: runId,
      node_execution_id: 'node-exec-1',
      node_id: currentNodeId,
      gate_kind: gateKind,
      status: gateKind === 'human_input' ? 'awaiting_input' : 'awaiting_decision',
      assignee_role: assigneeRole,
      resource_version: 0,
      payload: {
        user_instructions: gateInstructions,
        human_input_artifacts: gateKind === 'human_input'
          ? [{ artifact_key: 'artifact-1', path: 'brief.md', content: 'Initial brief' }]
          : [],
      },
    },
    flow_snapshot: {
      nodes: flowSnapshotNodes,
    },
  };
}

describe('ProductPipeline layout', () => {
  const originalGetComputedStyle = window.getComputedStyle;

  beforeEach(() => {
    vi.useRealTimers();
    authState.user = { roles: ['PRODUCT_OWNER'] };
    apiRequest.mockReset();
    window.getComputedStyle = (element) => originalGetComputedStyle(element);
    apiRequest.mockImplementation(async (path) => {
      if (path === '/projects') {
        return [productProject];
      }
      if (path === '/product-pipeline/flows') {
        return [{
          flow_id: 'flow-1',
          canonical_name: 'idea-to-dev',
          title: 'Idea to Dev',
          status: 'published',
        }];
      }
      throw new Error(`Unexpected API path: ${path}`);
    });
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.restoreAllMocks();
    vi.clearAllMocks();
    window.getComputedStyle = originalGetComputedStyle;
    document.body.innerHTML = '';
  });

  it('does not show the team runs block on product pipeline landing page', async () => {
    renderPage();

    expect(await screen.findByText('What are we inventing today?')).toBeInTheDocument();
    expect(screen.queryByText('Team Runs')).not.toBeInTheDocument();
  });

  it('loads launchable product pipeline flows from the dedicated endpoint', async () => {
    apiRequest.mockImplementation(async (path) => {
      if (path === '/projects') {
        return [productProject];
      }
      if (path === '/product-pipeline/flows') {
        return [{
          flow_id: 'flow-qwen',
          canonical_name: 'qwen-flow',
          title: 'Qwen Flow',
          status: 'published',
          lifecycle_status: 'active',
          coding_agent: 'qwen',
        }];
      }
      throw new Error(`Unexpected API path: ${path}`);
    });

    renderPage();

    expect(await screen.findByText('Qwen Flow')).toBeInTheDocument();
    await waitFor(() => expect(apiRequest).toHaveBeenCalledWith('/product-pipeline/flows'), { timeout: 1000 });
    expect(apiRequest).not.toHaveBeenCalledWith('/flows');
  });

  it('shows a read-only launch confirmation and starts with product pipeline defaults', async () => {
    const user = userEvent.setup();
    apiRequest.mockImplementation(async (path, options) => {
      if (path === '/projects') {
        return [productProject];
      }
      if (path === '/product-pipeline/flows') {
        return [{
          flow_id: 'flow-1',
          canonical_name: 'idea-to-dev@1.0',
          title: 'Idea to Dev',
          status: 'published',
        }];
      }
      if (path === '/flows/flow-1') {
        return {
          flow_id: 'flow-1',
          canonical_name: 'idea-to-dev@1.0',
          title: 'Idea to Dev',
          flow_yaml: `
nodes:
  - id: ai
    title: AI
`,
        };
      }
      if (path === '/projects/project-1/runs' && options?.method === 'POST') {
        return { run_id: 'run-1' };
      }
      if (path === '/runs/run-1') {
        return buildRunResponse({ status: 'running', currentNodeId: 'ai' });
      }
      if (path === '/runs/run-1/nodes') {
        return [{ node_id: 'ai', node_title: 'AI', status: 'running' }];
      }
      throw new Error(`Unexpected API path: ${path}`);
    });
    renderPage();

    await user.type(await screen.findByPlaceholderText('Ask anything'), 'Add onboarding report');
    await user.click(screen.getByRole('button', { name: 'Run' }));

    await waitFor(
      () => expect(screen.getByRole('dialog', { name: 'Start product pipeline run?' })).toBeInTheDocument(),
      { timeout: 1000 }
    );
    const dialog = screen.getByRole('dialog', { name: 'Start product pipeline run?' });
    expect(within(dialog).getByText('Roadmap')).toBeInTheDocument();
    expect(within(dialog).getByText('Idea to Dev')).toBeInTheDocument();
    expect(within(dialog).getAllByText('main')).toHaveLength(2);
    expect(within(dialog).getByText('Branch')).toBeInTheDocument();
    expect(within(dialog).getByText('Product owner gates only')).toBeInTheDocument();

    await user.click(within(dialog).getByRole('button', { name: 'Start run' }));

    await waitFor(() => {
      expect(apiRequest).toHaveBeenCalledWith('/projects/project-1/runs', expect.objectContaining({
        method: 'POST',
        body: expect.any(String),
      }));
    });
    const createCall = apiRequest.mock.calls.find(([path]) => path === '/projects/project-1/runs');
    const payload = JSON.parse(createCall[1].body);
    expect(payload).toMatchObject({
      flow_canonical_name: 'idea-to-dev@1.0',
      feature_request: 'Add onboarding report',
      ai_session_mode: 'isolated_attempt_sessions',
      publish_mode: 'branch',
      gate_mode: 'require_po_gates_only',
      repository_aliases: ['main'],
    });
    expect(payload.repository_alias_mapping).toBeUndefined();
    expect(payload.repository_branch_overrides).toBeUndefined();
  });

  it('shows waiting copy instead of a gate form when approval is assigned to another role', async () => {
    apiRequest.mockImplementation(async (path) => {
      if (path === '/projects') {
        return [productProject];
      }
      if (path === '/product-pipeline/flows') {
        return [{
          flow_id: 'flow-1',
          canonical_name: 'idea-to-dev',
          title: 'Idea to Dev',
          status: 'published',
        }];
      }
      if (path === '/runs/run-1') {
        return buildRunResponse({ assigneeRole: 'TEAM_MEMBER' });
      }
      if (path === '/runs/run-1/nodes') {
        return [
          { node_id: 'draft-solution', node_title: 'Draft Solution', status: 'completed' },
          { node_id: 'review-change', node_title: 'Review', status: 'waiting_gate' },
        ];
      }
      throw new Error(`Unexpected API path: ${path}`);
    });

    renderPage('/product-pipeline?runId=run-1');

    expect(await screen.findByText('Review')).toBeInTheDocument();
    expect(await screen.findByText('Waiting for team member approval to continue')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Approve' })).not.toBeInTheDocument();
    expect(screen.queryByText('Review snapshot changes.')).not.toBeInTheDocument();
  });

  it('keeps product owner gate controls for product owner approval gates', async () => {
    apiRequest.mockImplementation(async (path) => {
      if (path === '/projects') {
        return [productProject];
      }
      if (path === '/product-pipeline/flows') {
        return [{
          flow_id: 'flow-1',
          canonical_name: 'idea-to-dev',
          title: 'Idea to Dev',
          status: 'published',
        }];
      }
      if (path === '/runs/run-1') {
        return buildRunResponse({ assigneeRole: 'PRODUCT_OWNER' });
      }
      if (path === '/runs/run-1/nodes') {
        return [
          { node_id: 'draft-solution', node_title: 'Draft Solution', status: 'completed' },
          { node_id: 'review-change', node_title: 'Review', status: 'waiting_gate' },
        ];
      }
      throw new Error(`Unexpected API path: ${path}`);
    });

    renderPage('/product-pipeline?runId=run-1');

    expect(await screen.findByText('Review snapshot changes.')).toBeInTheDocument();
    expect(await screen.findByRole('button', { name: 'Approve' })).toBeInTheDocument();
  });

  it('computes running step from flow snapshot when opening an existing run', async () => {
    apiRequest.mockImplementation(async (path) => {
      if (path === '/projects') {
        return [productProject];
      }
      if (path === '/product-pipeline/flows') {
        return [{
          flow_id: 'flow-1',
          canonical_name: 'idea-to-dev',
          title: 'Idea to Dev',
          status: 'published',
        }];
      }
      if (path === '/runs/run-1') {
        return buildRunResponse({
          status: 'running',
          currentNodeId: 'implement-change',
          assigneeRole: 'PRODUCT_OWNER',
          flowSnapshotNodes: [
            { id: 'draft-requirements', title: 'Draft Requirements', type: 'ai' },
            { id: 'draft-plan', title: 'Draft Plan', type: 'ai' },
            { id: 'implement-change', title: 'Implement Change', type: 'command' },
            { id: 'review-change', title: 'Review', type: 'human_approval' },
            { id: 'complete', title: 'Complete', type: 'terminal' },
          ],
        });
      }
      if (path === '/runs/run-1/nodes') {
        return [
          { node_id: 'draft-requirements', node_title: 'Draft Requirements', status: 'completed' },
          { node_id: 'draft-plan', node_title: 'Draft Plan', status: 'completed' },
          { node_id: 'implement-change', node_title: 'Implement Change', status: 'running' },
        ];
      }
      throw new Error(`Unexpected API path: ${path}`);
    });

    renderPage('/product-pipeline?runId=run-1');

    expect(await screen.findByText('Running step 3 of 5')).toBeInTheDocument();
  });

  it('shows project name and elapsed run time in pipeline status meta', async () => {
    vi.spyOn(Date, 'now').mockReturnValue(new Date('2026-07-02T10:02:05Z').getTime());

    apiRequest.mockImplementation(async (path) => {
      if (path === '/projects') {
        return [productProject];
      }
      if (path === '/product-pipeline/flows') {
        return [{
          flow_id: 'flow-1',
          canonical_name: 'idea-to-dev',
          title: 'Idea to Dev',
          status: 'published',
          lifecycle_status: 'active',
          coding_agent: 'qwen',
        }];
      }
      if (path === '/runs/run-1') {
        return buildRunResponse({
          status: 'running',
          currentNodeId: 'implement-change',
          gateInstructions: null,
          flowSnapshotNodes: [
            { id: 'draft-requirements', title: 'Draft Requirements', type: 'ai' },
            { id: 'implement-change', title: 'Implement Change', type: 'command' },
            { id: 'complete', title: 'Complete', type: 'terminal' },
          ],
        });
      }
      if (path === '/runs/run-1/nodes') {
        return [
          { node_id: 'draft-requirements', node_title: 'Draft Requirements', status: 'completed' },
          { node_id: 'implement-change', node_title: 'Implement Change', status: 'running' },
        ];
      }
      throw new Error(`Unexpected API path: ${path}`);
    });

    renderPage('/product-pipeline?runId=run-1');

    expect(await screen.findByText(/Roadmap · Run run-1 · 2m 05s/)).toBeInTheDocument();
  });
});
