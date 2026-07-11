import {
  afterEach, beforeEach, describe, expect, it, vi,
} from 'vitest';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import RunLaunch from './RunLaunch.jsx';
import { apiRequest } from '../api/request.js';

vi.mock('../api/request.js', () => ({
  apiRequest: vi.fn(),
}));

vi.mock('../components/HeaderActionsPortal.jsx', () => ({
  default: ({ children }) => <>{children}</>,
}));

vi.mock('../components/run/LiveGraph.jsx', () => ({
  default: () => <div>Live graph</div>,
}));

function renderPage() {
  return render(
    <MemoryRouter initialEntries={['/run-launch']}>
      <RunLaunch />
    </MemoryRouter>,
  );
}

const multirepoProject = {
  id: 'project-1',
  name: 'Platform',
  status: 'active',
  repo_url: 'https://example.com/main.git',
  default_branch: 'main',
  repositories: [
    {
      id: 'repo-main',
      alias: 'main',
      repo_url: 'https://example.com/main.git',
      default_branch: 'main',
      primary: true,
    },
    {
      id: 'repo-api',
      alias: 'api',
      repo_url: 'https://example.com/api.git',
      default_branch: 'develop',
      primary: false,
    },
  ],
};

const remappedProject = {
  id: 'project-remapped',
  name: 'Remapped Platform',
  status: 'active',
  repo_url: 'https://example.com/main.git',
  default_branch: 'main',
  repositories: [
    {
      id: 'repo-main',
      alias: 'main',
      repo_url: 'https://example.com/main.git',
      default_branch: 'main',
      primary: true,
    },
    {
      id: 'repo-api',
      alias: 'api',
      repo_url: 'https://example.com/api.git',
      default_branch: 'develop',
      primary: false,
    },
    {
      id: 'repo-ui',
      alias: 'ui',
      repo_url: 'https://example.com/ui.git',
      default_branch: 'main',
      primary: false,
    },
  ],
};

const monorepoProject = {
  id: 'project-single',
  name: 'Core',
  status: 'active',
  repo_url: 'https://example.com/core.git',
  default_branch: 'trunk',
  repositories: [
    {
      id: 'repo-main',
      alias: 'main',
      repo_url: 'https://example.com/core.git',
      default_branch: 'trunk',
      primary: true,
    },
  ],
};

const multirepoFlowYaml = `
id: flow-1
version: "1.0"
canonical_name: multi@1.0
title: Multi
start_node_id: ai
multirepository: true
nodes:
  - id: ai
    title: AI
    type: ai
    expected_mutations:
      - scope: project
        path: api:src/App.java
`;

const remappedFlowYaml = `
id: flow-1
version: "1.0"
canonical_name: multi@1.0
title: Multi
start_node_id: ai
multirepository: true
nodes:
  - id: ai
    title: AI
    type: ai
    expected_mutations:
      - scope: project
        path: backend:src/App.java
      - scope: project
        path: frontend:src/App.jsx
`;

describe('RunLaunch multirepository selection', () => {
  function mockLaunchData({ project = multirepoProject, flowYaml = multirepoFlowYaml } = {}) {
    apiRequest.mockImplementation(async (path) => {
      if (path === '/projects') {
        return [project];
      }
      if (path === '/flows') {
        return [{
          flow_id: 'flow-1',
          canonical_name: 'multi@1.0',
          status: 'published',
          lifecycle_status: 'active',
          coding_agent: 'qwen',
          multirepository: true,
        }];
      }
      if (path === '/settings/runtime') {
        return { coding_agent: 'qwen' };
      }
      if (path === '/webhooks/outbound') {
        return [];
      }
      if (path === '/settings/publish-modes?context=run_launch') {
        return {
          options: [
            { code: 'local', label: 'Local', enabled: true },
          ],
        };
      }
      if (path === '/flows/flow-1') {
        return {
          flow_id: 'flow-1',
          canonical_name: 'multi@1.0',
          multirepository: true,
          flow_yaml: flowYaml,
        };
      }
      if (path === '/runs') {
        return { run_id: 'run-1' };
      }
      throw new Error(`Unexpected API path: ${path}`);
    });
  }

  beforeEach(() => {
    apiRequest.mockReset();
    mockLaunchData();
  });

  afterEach(() => {
    vi.clearAllMocks();
    document.body.innerHTML = '';
  });

  it('shows repository selection and branch ownership for multirepo projects', async () => {
    renderPage();

    await waitFor(() => expect(screen.getByText('Repositories to be used for this launch')).toBeInTheDocument());
    expect(screen.queryByText('Primary target branch')).not.toBeInTheDocument();
    expect((await screen.findAllByText('repo alias', {}, { timeout: 1000 })).length).toBeGreaterThan(0);
    expect((await screen.findAllByText('branch', {}, { timeout: 1000 })).length).toBeGreaterThan(0);
    expect(screen.getAllByText('main').length).toBeGreaterThan(0);
    expect(screen.getAllByText('develop').length).toBeGreaterThan(0);
    expect(screen.getByText('main -> main')).toBeInTheDocument();
    expect(screen.getByText('api -> develop')).toBeInTheDocument();
  });

  it('uses compact project-card styling for repository details', async () => {
    renderPage();

    const repositorySummary = await screen.findByLabelText('Selected repository branches', {}, { timeout: 1000 });

    expect(repositorySummary.querySelector('.run-launch-repository-alias-value')).toBeTruthy();
    expect(repositorySummary.querySelector('.run-launch-repository-branch-value')).toBeTruthy();
  });

  it('keeps branch overrides hidden until opened', async () => {
    const user = userEvent.setup();
    renderPage();

    expect(await screen.findByText('Branch overrides', {}, { timeout: 1000 })).toBeInTheDocument();
    expect(screen.queryByLabelText("Checkout branch override for repo 'api'")).not.toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: /Branch overrides/i }));

    expect(screen.getByLabelText("Checkout branch override for repo 'api'")).toBeInTheDocument();
  });

  it('offers branch overrides for monorepo projects from the hidden section', async () => {
    const user = userEvent.setup();
    mockLaunchData({ project: monorepoProject });
    renderPage();

    expect(await screen.findByText('Core', {}, { timeout: 1000 })).toBeInTheDocument();
    const repositoriesItem = screen.getByText('Repositories to be used for this launch').closest('.ant-form-item');
    expect(repositoriesItem).toBeTruthy();
    expect(repositoriesItem.querySelector('.ant-select-multiple')).toBeNull();
    expect(within(repositoriesItem).getByText('main -> trunk')).toBeInTheDocument();
    expect(screen.queryByLabelText("Checkout branch override for repo 'main'")).not.toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: /Branch overrides/i }));

    expect(screen.getByLabelText("Checkout branch override for repo 'main'")).toBeInTheDocument();
    expect(screen.getByPlaceholderText('trunk')).toBeInTheDocument();
  });

  it('orders project branch controls before repository summary and flow selection', async () => {
    renderPage();

    const projectLabel = await screen.findByText('Project', {}, { timeout: 1000 });
    const branchOverridesButton = screen.getByRole('button', { name: /Branch overrides/i });
    const repositorySummary = screen.getByLabelText('Selected repository branches');
    const flowLabel = screen.getByText('Flow');

    expect(projectLabel.compareDocumentPosition(branchOverridesButton) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    expect(branchOverridesButton.compareDocumentPosition(repositorySummary) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    expect(repositorySummary.compareDocumentPosition(flowLabel) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
  });

  it('keeps work branch and outbound hooks in the same form row', async () => {
    renderPage();

    await screen.findByText('Work branch', {}, { timeout: 1000 });
    const combinedRow = document.querySelector('.run-launch-secondary-fields-row');

    expect(combinedRow).toBeTruthy();
    expect(within(combinedRow).getByText('Work branch')).toBeInTheDocument();
    expect(within(combinedRow).getByText('Outbound hooks')).toBeInTheDocument();
  });

  it('sends selected repository aliases when launching a multirepo flow', async () => {
    const user = userEvent.setup();
    renderPage();

    await screen.findByText('Repositories to be used for this launch');
    const flowField = within(screen.getByText('Flow').closest('.ant-form-item'));
    fireEvent.mouseDown(flowField.getByRole('combobox'));
    await user.click(await screen.findByText('multi@1.0'));

    await user.type(screen.getByLabelText('Feature request'), 'Update API service');
    await waitFor(() => expect(screen.getByRole('button', { name: /Launch/i })).toBeEnabled());
    await user.click(screen.getByRole('button', { name: /Launch/i }));

    await waitFor(() => {
      expect(apiRequest).toHaveBeenCalledWith('/runs', expect.objectContaining({
        method: 'POST',
        body: expect.any(String),
      }));
    });
    const createCall = apiRequest.mock.calls.find(([path]) => path === '/runs');
    const payload = JSON.parse(createCall[1].body);
    expect(payload.repository_aliases).toEqual(['main', 'api']);
    expect(payload.repository_alias_mapping).toEqual({ api: 'api' });
    expect(payload.target_branch).toBeUndefined();
  });

  it('sends repository branch overrides when provided', async () => {
    const user = userEvent.setup();
    renderPage();

    await screen.findByText('Repositories to be used for this launch');
    const flowField = within(screen.getByText('Flow').closest('.ant-form-item'));
    fireEvent.mouseDown(flowField.getByRole('combobox'));
    await user.click(await screen.findByText('multi@1.0'));

    await user.click(screen.getByRole('button', { name: /Branch overrides/i }));
    await user.type(await screen.findByLabelText("Checkout branch override for repo 'api'"), 'release/api');
    await user.type(screen.getByLabelText('Feature request'), 'Update API service');
    await waitFor(() => expect(screen.getByRole('button', { name: /Launch/i })).toBeEnabled());
    await user.click(screen.getByRole('button', { name: /Launch/i }));

    await waitFor(() => {
      expect(apiRequest).toHaveBeenCalledWith('/runs', expect.objectContaining({
        method: 'POST',
        body: expect.any(String),
      }));
    });
    const createCall = apiRequest.mock.calls.find(([path]) => path === '/runs');
    const payload = JSON.parse(createCall[1].body);
    expect(payload.repository_branch_overrides).toEqual({ api: 'release/api' });
  });

  it('requires explicit repository mapping when flow aliases differ from selected aliases', async () => {
    const user = userEvent.setup();
    mockLaunchData({ project: remappedProject, flowYaml: remappedFlowYaml });
    renderPage();

    await screen.findByText('Repositories to be used for this launch');
    const flowField = within(screen.getByText('Flow').closest('.ant-form-item'));
    fireEvent.mouseDown(flowField.getByRole('combobox'));
    await user.click(await screen.findByText('multi@1.0'));

    await user.type(screen.getByLabelText('Feature request'), 'Update split services');
    await waitFor(() => expect(screen.getByRole('button', { name: /Launch/i })).toBeEnabled());
    await user.click(screen.getByRole('button', { name: /Launch/i }));

    expect(await screen.findByText('Map flow repositories')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: /^OK$/i }));

    expect(apiRequest.mock.calls.some(([path]) => path === '/runs')).toBe(false);
  });
});
