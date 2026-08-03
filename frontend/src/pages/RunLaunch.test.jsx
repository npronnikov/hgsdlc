import {
  afterEach, beforeEach, describe, expect, it, vi,
} from 'vitest';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { Modal } from 'antd';
import { MemoryRouter } from 'react-router-dom';
import RunLaunch from './RunLaunch.jsx';
import { apiRequest } from '../api/request.js';

vi.mock('antd', async () => {
  const actual = await vi.importActual('antd');
  return {
    ...actual,
    Modal: {
      ...actual.Modal,
      warning: vi.fn(),
    },
  };
});

vi.mock('../api/request.js', () => ({
  apiRequest: vi.fn(),
}));

vi.mock('../ui/notifications.js', () => ({
  message: {
    success: vi.fn(),
    warning: vi.fn(),
    error: vi.fn(),
    errorFrom: vi.fn(),
  },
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
  scm_provider_id: 'provider-1',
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

const monorepoProject = {
  id: 'project-single',
  name: 'Core',
  status: 'active',
  scm_provider_id: 'provider-1',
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

const remappedProject = {
  id: 'project-remapped',
  name: 'Remapped Platform',
  status: 'active',
  scm_provider_id: 'provider-1',
  repo_url: 'https://example.com/back.git',
  default_branch: 'main',
  repositories: [
    {
      id: 'repo-back',
      alias: 'back',
      repo_url: 'https://example.com/back.git',
      default_branch: 'main',
    },
    {
      id: 'repo-front',
      alias: 'front',
      repo_url: 'https://example.com/front.git',
      default_branch: 'develop',
    },
    {
      id: 'repo-docs',
      alias: 'docs',
      repo_url: 'https://example.com/docs.git',
      default_branch: 'main',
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

const singleRepoFlowYaml = `
id: flow-single
version: "1.0"
canonical_name: single@1.0
title: Single
start_node_id: ai
multirepository: false
nodes:
  - id: ai
    title: AI
    type: ai
    expected_mutations:
      - scope: project
        path: src/App.java
`;

const flowWithMcpRefYaml = `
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
    mcp_refs:
      - github
    expected_mutations:
      - scope: project
        path: api:src/App.java
`;

describe('RunLaunch multirepository selection', () => {
  function mockLaunchData({
    project = multirepoProject,
    flowYaml = multirepoFlowYaml,
    flows,
    runResponse,
    mcpServers = [],
    publishModes = [{ code: 'local', label: 'Local', enabled: true }],
  } = {}) {
    const flowList = flows || [{
      flow_id: 'flow-1',
      canonical_name: 'multi@1.0',
      status: 'published',
      lifecycle_status: 'active',
      coding_agent: 'qwen',
      multirepository: true,
      flow_yaml: flowYaml,
    }];
    apiRequest.mockImplementation(async (path) => {
      if (path === '/projects') {
        return [project];
      }
      if (path === '/flows') {
        return flowList.map(({ flow_yaml: _, ...summary }) => summary);
      }
      if (path === '/settings/runtime') {
        return { coding_agent: 'qwen' };
      }
      if (path === '/webhooks/outbound') {
        return [];
      }
      if (path === '/settings/mcp-servers') {
        return mcpServers;
      }
      if (path === '/settings/publish-modes?context=run_launch') {
        return {
          options: [
            { code: 'branch', label: 'Branch', enabled: true },
          ],
        };
      }
      if (path === `/settings/publish-modes?context=run_launch&project_id=${project.id}`) {
        return { options: publishModes };
      }
      if (path === '/flows/flow-1') {
        return flowList.find((flow) => flow.flow_id === 'flow-1') || {
          flow_id: 'flow-1',
          canonical_name: 'multi@1.0',
          multirepository: true,
          flow_yaml: flowYaml,
        };
      }
      if (path === '/flows/flow-single') {
        return flowList.find((flow) => flow.flow_id === 'flow-single') || {
          flow_id: 'flow-single',
          canonical_name: 'single@1.0',
          multirepository: false,
          flow_yaml: singleRepoFlowYaml,
        };
      }
      if (path === '/runs') {
        return runResponse || { run_id: 'run-1' };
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
    Modal.warning.mockClear();
    document.body.innerHTML = '';
  });

  it('shows repository branch ownership for multirepo flows', async () => {
    const user = userEvent.setup();
    renderPage();

    await waitFor(() => expect(screen.getByText('Repositories to be used for this launch')).toBeInTheDocument());
    const flowField = within(screen.getByText('Flow').closest('.ant-form-item'));
    fireEvent.mouseDown(flowField.getByRole('combobox'));
    await user.click(await screen.findByText('multi@1.0'));

    expect(screen.queryByText('Primary target branch')).not.toBeInTheDocument();
    expect((await screen.findAllByText('repo alias', {}, { timeout: 1000 })).length).toBeGreaterThan(0);
    expect((await screen.findAllByText('branch', {}, { timeout: 1000 })).length).toBeGreaterThan(0);
    expect(screen.getAllByText('main').length).toBeGreaterThan(0);
    const repositorySummary = screen.getByLabelText('Selected repository branches');
    expect(within(repositorySummary).getAllByText('main').length).toBeGreaterThan(0);
    expect(within(repositorySummary).getAllByText('api').length).toBeGreaterThan(0);
  });

  it('selects all project repositories by default for multirepo projects', async () => {
    renderPage();

    await screen.findByText('Repositories to be used for this launch');

    const repositoriesItem = screen.getByText('Repositories to be used for this launch').closest('.ant-form-item');
    expect(within(repositoriesItem).getByText('repo:main->branch(main)')).toBeInTheDocument();
    expect(within(repositoriesItem).getByText('repo:api->branch(develop)')).toBeInTheDocument();
  });

  it('uses compact project-card styling for multirepo repository details', async () => {
    const user = userEvent.setup();
    renderPage();

    await screen.findByText('Repositories to be used for this launch');
    const flowField = within(screen.getByText('Flow').closest('.ant-form-item'));
    fireEvent.mouseDown(flowField.getByRole('combobox'));
    await user.click(await screen.findByText('multi@1.0'));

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

    expect(screen.getByLabelText("Checkout branch override for repo 'main'")).toBeInTheDocument();
  });

  it('offers branch overrides for monorepo projects from the hidden section', async () => {
    const user = userEvent.setup();
    mockLaunchData({ project: monorepoProject });
    renderPage();

    expect(await screen.findByText('Core', {}, { timeout: 1000 })).toBeInTheDocument();
    const repositoriesItem = screen.getByText('Repositories to be used for this launch').closest('.ant-form-item');
    expect(repositoriesItem).toBeTruthy();
    expect(repositoriesItem.querySelector('.ant-select-multiple')).toBeNull();
    expect(within(repositoriesItem).getByText('repo:main->branch(trunk)')).toBeInTheDocument();
    expect(screen.queryByLabelText("Checkout branch override for repo 'main'")).not.toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: /Branch overrides/i }));

    expect(screen.getByLabelText("Checkout branch override for repo 'main'")).toBeInTheDocument();
    expect(screen.getByPlaceholderText('trunk')).toBeInTheDocument();
  });

  it('orders project branch controls before repository selection and flow selection', async () => {
    renderPage();

    const projectLabel = await screen.findByText('Project', {}, { timeout: 1000 });
    const branchOverridesButton = screen.getByRole('button', { name: /Branch overrides/i });
    const repositoriesLabel = screen.getByText('Repositories to be used for this launch');
    const flowLabel = screen.getByText('Flow');

    expect(projectLabel.compareDocumentPosition(branchOverridesButton) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    expect(branchOverridesButton.compareDocumentPosition(repositoriesLabel) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    expect(repositoriesLabel.compareDocumentPosition(flowLabel) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
  });

  it('keeps work branch for all selected repos and outbound hooks in the same form row', async () => {
    renderPage();

    await screen.findByText('Work branch for all selected repos', {}, { timeout: 1000 });
    const combinedRow = document.querySelector('.run-launch-secondary-fields-row');

    expect(combinedRow).toBeTruthy();
    expect(within(combinedRow).getByText('Work branch for all selected repos')).toBeInTheDocument();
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

  it('enables PR from publish modes for the selected project', async () => {
    const user = userEvent.setup();
    mockLaunchData({
      publishModes: [
        { code: 'branch', label: 'Branch', enabled: true },
        { code: 'pr', label: 'PR', enabled: true },
      ],
    });
    renderPage();

    await waitFor(() => expect(apiRequest).toHaveBeenCalledWith(
      '/settings/publish-modes?context=run_launch&project_id=project-1'
    ));
    const flowField = within(screen.getByText('Flow').closest('.ant-form-item'));
    fireEvent.mouseDown(flowField.getByRole('combobox'));
    await user.click(await screen.findByText('multi@1.0'));
    await user.type(screen.getByLabelText('Feature request'), 'Open a pull request');

    const publishModeField = within(screen.getByText('Publish mode').closest('.ant-form-item'));
    fireEvent.mouseDown(publishModeField.getByRole('combobox'));
    const prOption = (await screen.findAllByText('PR'))
      .find((node) => node.closest('.ant-select-item-option'));
    await user.click(prOption.closest('.ant-select-item-option'));

    await waitFor(() => expect(screen.getByRole('button', { name: /Launch/i })).toBeEnabled());
  });

  it('shows MCP warnings returned by run creation', async () => {
    mockLaunchData({
      runResponse: {
        run_id: 'run-1',
        warnings: [{
          node_id: 'ai',
          mcp_ref: 'github',
          code: 'MCP_REF_NOT_FOUND',
          message: "MCP ref 'github' skipped: MCP_REF_NOT_FOUND",
        }],
      },
    });
    const user = userEvent.setup();
    renderPage();

    await screen.findByText('Repositories to be used for this launch');
    const flowField = within(screen.getByText('Flow').closest('.ant-form-item'));
    fireEvent.mouseDown(flowField.getByRole('combobox'));
    await user.click(await screen.findByText('multi@1.0'));
    await user.type(screen.getByLabelText('Feature request'), 'Update API service');
    await waitFor(() => expect(screen.getByRole('button', { name: /Launch/i })).toBeEnabled());
    fireEvent.click(screen.getByRole('button', { name: /Launch/i }));

    await waitFor(() => expect(Modal.warning).toHaveBeenCalled());
    const warningArgs = Modal.warning.mock.calls[0][0];
    expect(warningArgs.title).toBe('Run started with MCP warnings');
    expect(JSON.stringify(warningArgs.content)).toContain('MCP_REF_NOT_FOUND');
    expect(JSON.stringify(warningArgs.content)).toContain('github');
  });

  it('warns before launch when selected flow references a missing MCP server', async () => {
    mockLaunchData({ flowYaml: flowWithMcpRefYaml, mcpServers: [] });
    renderPage();

    await screen.findByText('Repositories to be used for this launch');
    const flowField = within(screen.getByText('Flow').closest('.ant-form-item'));
    fireEvent.mouseDown(flowField.getByRole('combobox'));
    fireEvent.click(await screen.findByText('multi@1.0'));

    expect(await screen.findByText('MCP warnings')).toBeInTheDocument();
    expect(screen.getByText(/MCP_REF_NOT_FOUND/)).toBeInTheDocument();
    expect(screen.getByText(/github/)).toBeInTheDocument();
  });

  it('blocks launching a project without selected SCM provider', async () => {
    const user = userEvent.setup();
    const legacyProject = { ...monorepoProject, scm_provider_id: null };
    mockLaunchData({
      project: legacyProject,
      flows: [{
        flow_id: 'flow-single',
        canonical_name: 'single@1.0',
        status: 'published',
        lifecycle_status: 'active',
        coding_agent: 'qwen',
        multirepository: false,
        flow_yaml: singleRepoFlowYaml,
      }],
    });
    renderPage();

    await screen.findByText('Select SCM provider for this project before launching a run.');
    await user.type(screen.getByLabelText('Feature request'), 'Update API service');

    expect(screen.getByRole('button', { name: /Launch/i })).toBeDisabled();
  });

  it('sends repository branch overrides when provided', async () => {
    const user = userEvent.setup();
    renderPage();

    await screen.findByText('Repositories to be used for this launch');
    const flowField = within(screen.getByText('Flow').closest('.ant-form-item'));
    fireEvent.mouseDown(flowField.getByRole('combobox'));
    await user.click(await screen.findByText('multi@1.0'));

    await user.click(screen.getByRole('button', { name: /Branch overrides/i }));
    await user.type(await screen.findByLabelText("Checkout branch override for repo 'main'"), 'release/main');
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
    expect(payload.repository_branch_overrides).toEqual({ main: 'release/main' });
  });

  it('maps multirepo flow aliases to selected project aliases by position', async () => {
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

    await waitFor(() => {
      expect(apiRequest).toHaveBeenCalledWith('/runs', expect.objectContaining({
        method: 'POST',
        body: expect.any(String),
      }));
    });
    const createCall = apiRequest.mock.calls.find(([path]) => path === '/runs');
    const payload = JSON.parse(createCall[1].body);
    expect(payload.repository_aliases).toEqual(['back', 'front', 'docs']);
    expect(payload.repository_alias_mapping).toEqual({
      backend: 'back',
      frontend: 'front',
    });
  });

  it('launches a single-repository flow on a multirepo project with selected checkout repositories and one artifacts repository', async () => {
    const user = userEvent.setup();
    mockLaunchData({
      flows: [
        {
          flow_id: 'flow-1',
          canonical_name: 'multi@1.0',
          status: 'published',
          lifecycle_status: 'active',
          coding_agent: 'qwen',
          multirepository: true,
          flow_yaml: multirepoFlowYaml,
        },
        {
          flow_id: 'flow-single',
          canonical_name: 'single@1.0',
          status: 'published',
          lifecycle_status: 'active',
          coding_agent: 'qwen',
          multirepository: false,
          flow_yaml: singleRepoFlowYaml,
        },
      ],
    });
    renderPage();

    await screen.findByText('Repositories to be used for this launch');
    const flowField = within(screen.getByText('Flow').closest('.ant-form-item'));
    fireEvent.mouseDown(flowField.getByRole('combobox'));
    await user.click(await screen.findByText('single@1.0'));

    const repositoriesItem = screen.getByText('Repositories to be used for this launch').closest('.ant-form-item');
    expect(repositoriesItem.querySelector('.ant-select-multiple')).toBeTruthy();
    expect(within(repositoriesItem).getByText('repo:api->branch(develop)')).toBeInTheDocument();
    expect(screen.queryByLabelText('Selected repository branches')).not.toBeInTheDocument();

    const artifactsItem = screen.getByText('Repository to store project scoped artifacts').closest('.ant-form-item');
    fireEvent.mouseDown(within(artifactsItem).getByRole('combobox'));
    const apiOption = (await screen.findAllByText('api'))
      .find((element) => element.closest('.ant-select-item-option'));
    fireEvent.click(apiOption.closest('.ant-select-item-option'));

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
    expect(payload.flow_repository_alias).toEqual('api');
    expect(payload.repository_alias_mapping).toBeUndefined();
  });

  it('uses a Flow-side project artifacts repository select for normal flows with multiple selected repositories', async () => {
    const user = userEvent.setup();
    mockLaunchData({
      flows: [
        {
          flow_id: 'flow-single',
          canonical_name: 'single@1.0',
          status: 'published',
          lifecycle_status: 'active',
          coding_agent: 'qwen',
          multirepository: false,
          flow_yaml: singleRepoFlowYaml,
        },
      ],
    });
    renderPage();

    await screen.findByText('Repositories to be used for this launch');
    const flowField = within(screen.getByText('Flow').closest('.ant-form-item'));
    fireEvent.mouseDown(flowField.getByRole('combobox'));
    await user.click(await screen.findByText('single@1.0'));

    expect(screen.queryByLabelText('Selected repository branches')).not.toBeInTheDocument();
    const artifactsItem = await screen.findByText('Repository to store project scoped artifacts');
    const flowRow = artifactsItem.closest('.run-launch-flow-select-row');
    expect(flowRow).toBeTruthy();
    expect(within(flowRow).getByText('main')).toBeInTheDocument();
    expect(within(flowRow).queryByText('repo:main->branch(main)')).not.toBeInTheDocument();

    fireEvent.mouseDown(within(flowRow).getAllByRole('combobox')[1]);
    const apiOption = (await screen.findAllByText('api'))
      .find((element) => element.closest('.ant-select-item-option'));
    fireEvent.click(apiOption.closest('.ant-select-item-option'));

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
    expect(payload.flow_repository_alias).toEqual('api');
    expect(payload.repository_alias_mapping).toBeUndefined();
  });

  it('blocks multirepo flows for single-repository projects with an inline alert', async () => {
    const user = userEvent.setup();
    mockLaunchData({ project: monorepoProject });
    renderPage();

    await screen.findByText('Repositories to be used for this launch');
    const flowField = within(screen.getByText('Flow').closest('.ant-form-item'));
    fireEvent.mouseDown(flowField.getByRole('combobox'));
    await user.click(await screen.findByText('multi@1.0'));

    expect(await screen.findByText('Multirepository flows require a multirepository project.')).toBeInTheDocument();
    await user.type(screen.getByLabelText('Feature request'), 'Update API service');
    expect(screen.getByRole('button', { name: /Launch/i })).toBeDisabled();
  });

});
