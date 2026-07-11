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

describe('RunLaunch multirepository selection', () => {
  beforeEach(() => {
    apiRequest.mockReset();
    apiRequest.mockImplementation(async (path) => {
      if (path === '/projects') {
        return [multirepoProject];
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
          flow_yaml: multirepoFlowYaml,
        };
      }
      if (path === '/runs') {
        return { run_id: 'run-1' };
      }
      throw new Error(`Unexpected API path: ${path}`);
    });
  });

  afterEach(() => {
    vi.clearAllMocks();
    document.body.innerHTML = '';
  });

  it('shows repository selection and branch ownership for multirepo projects', async () => {
    renderPage();

    expect(await screen.findByText('Primary target branch', {}, { timeout: 1000 })).toBeInTheDocument();
    expect(await screen.findByText('Repositories', {}, { timeout: 1000 })).toBeInTheDocument();
    expect((await screen.findAllByText('main -> main', {}, { timeout: 1000 })).length).toBeGreaterThan(0);
    expect((await screen.findAllByText('api -> develop', {}, { timeout: 1000 })).length).toBeGreaterThan(0);
  });

  it('sends selected repository aliases when launching a multirepo flow', async () => {
    const user = userEvent.setup();
    renderPage();

    await screen.findByText('Repositories');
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
    expect(payload.target_branch).toBe('main');
  });
});
