import {
  afterEach, beforeEach, describe, expect, it, vi,
} from 'vitest';
import { render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import ProductPipeline from './ProductPipelineMvp.jsx';
import { apiRequest } from '../api/request.js';

// Роль пользователя, под которой рендерим страницу (мокаем useAuth).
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

function renderPage(route = '/product-pipeline?runId=run-1') {
  return render(
    <MemoryRouter initialEntries={[route]}>
      <ProductPipeline />
    </MemoryRouter>,
  );
}

function humanInputRun(assigneeRole) {
  return {
    run_id: 'run-1',
    project_id: 'project-1',
    created_at: '2026-07-02T10:00:00Z',
    status: 'waiting_gate',
    current_node_id: 'clarify',
    current_gate: {
      gate_id: 'gate-1',
      run_id: 'run-1',
      node_execution_id: 'node-exec-1',
      node_id: 'clarify',
      gate_kind: 'human_input',
      status: 'awaiting_input',
      assignee_role: assigneeRole,
      resource_version: 0,
      payload: {
        user_instructions: 'Answer the clarifying questions.',
        human_input_artifacts: [
          { artifact_key: 'artifact-1', path: 'brief.md', content: 'Initial brief' },
        ],
      },
    },
    flow_snapshot: {
      nodes: [
        { id: 'clarify', title: 'Clarify', type: 'human_input' },
        { id: 'complete', title: 'Complete', type: 'terminal' },
      ],
    },
  };
}

function mockApi(assigneeRole) {
  apiRequest.mockImplementation(async (path) => {
    if (path === '/projects') {
      return [{ id: 'project-1', name: 'Roadmap', default_branch: 'main' }];
    }
    if (path === '/settings/runtime') {
      return { coding_agent: 'qwen' };
    }
    if (path === '/flows') {
      return [{
        flow_id: 'flow-1', canonical_name: 'idea-to-dev', title: 'Idea to Dev', status: 'published',
      }];
    }
    if (path === '/runs/run-1') {
      return humanInputRun(assigneeRole);
    }
    if (path === '/runs/run-1/nodes') {
      return [{ node_id: 'clarify', node_title: 'Clarify', status: 'waiting_gate' }];
    }
    throw new Error(`Unexpected API path: ${path}`);
  });
}

describe('ProductPipeline human_input gate — authorization-based rendering', () => {
  beforeEach(() => {
    authState.user = { roles: ['PRODUCT_OWNER'] };
    apiRequest.mockReset();
  });

  afterEach(() => {
    vi.restoreAllMocks();
    vi.clearAllMocks();
    document.body.innerHTML = '';
  });

  it('renders the input form when the current user holds the gate assignee role (even if not PRODUCT_OWNER)', async () => {
    // Мульти-ролевой пользователь: PRODUCT_OWNER (→ редирект сюда) + TEAM_MEMBER (роль гейта).
    authState.user = { roles: ['PRODUCT_OWNER', 'TEAM_MEMBER'] };
    mockApi('TEAM_MEMBER');

    renderPage();

    expect(await screen.findByRole('button', { name: 'Submit input' })).toBeInTheDocument();
  });

  it('renders the input form for a platform operator regardless of assignee role', async () => {
    authState.user = { roles: ['ADMIN'] };
    mockApi('TEAM_MEMBER');

    renderPage();

    expect(await screen.findByRole('button', { name: 'Submit input' })).toBeInTheDocument();
  });

  it('shows waiting copy (no form) when the user does not hold the gate role and is not an operator', async () => {
    authState.user = { roles: ['PRODUCT_OWNER'] };
    mockApi('TEAM_MEMBER');

    renderPage();

    expect(await screen.findByText(/Waiting for team member input to continue/i)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Submit input' })).not.toBeInTheDocument();
  });

  it('keeps the run panel compact when the user cannot act on a team-member human-input gate', async () => {
    authState.user = { roles: ['PRODUCT_OWNER'] };
    mockApi('TEAM_MEMBER');

    const { container } = renderPage();

    expect(await screen.findByText(/Waiting for team member input to continue/i)).toBeInTheDocument();
    expect(container.querySelector('.vp-live-run-panel.is-human-input')).toBeNull();
    expect(container.querySelector('.vp-stage-center.is-human-input-gate')).toBeNull();
  });
});
