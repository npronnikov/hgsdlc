import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import userEvent from '@testing-library/user-event';
import Schedule from './Schedule.jsx';
import { apiRequest } from '../api/request.js';
import {
  PR_PUBLISH_MODE_TOOLTIP,
} from '../hooks/usePublishModes.js';

vi.mock('../api/request.js', () => ({
  apiRequest: vi.fn(),
}));

vi.mock('../components/HeaderActionsPortal.jsx', () => ({
  default: ({ children }) => <>{children}</>,
}));

function renderPage() {
  return render(
    <MemoryRouter initialEntries={['/schedule']}>
      <Schedule />
    </MemoryRouter>,
  );
}

describe('Schedule page', () => {
  const originalGetComputedStyle = window.getComputedStyle;

  beforeEach(() => {
    apiRequest.mockReset();
    window.getComputedStyle = (element) => originalGetComputedStyle(element);
  });

  afterEach(() => {
    vi.clearAllMocks();
    window.getComputedStyle = originalGetComputedStyle;
    document.body.innerHTML = '';
  });

  it('loads schedules even when runtime settings are forbidden', async () => {
    apiRequest.mockImplementation(async (path) => {
      if (path === '/projects') {
        return [{ id: 'project-1', name: 'Roadmap', status: 'active', default_branch: 'main' }];
      }
      if (path === '/flows') {
        return [{
          flow_id: 'flow-1',
          canonical_name: 'nightly-sync',
          status: 'published',
          lifecycle_status: 'active',
          coding_agent: 'qwen',
        }];
      }
      if (path === '/run-schedules') {
        return [{
          id: 'schedule-1',
          project_id: 'project-1',
          flow_canonical_name: 'nightly-sync',
          cron_expr: '0 0 * * *',
          timezone: 'UTC',
          overlap_strategy: 'skip',
          gate_mode: 'require_all_gates',
          status: 'active',
          last_run_id: null,
          last_run_status: null,
          next_fire_at: '2026-07-05T00:00:00Z',
          queue_one_pending: false,
        }];
      }
      if (path === '/settings/runtime') {
        throw new Error('Only ADMIN and FLOW_CONFIGURATOR can edit settings');
      }
      if (path.startsWith('/settings/publish-modes?context=schedule')) {
        throw new Error('Only ADMIN and FLOW_CONFIGURATOR can view publish modes');
      }
      throw new Error(`Unexpected API path: ${path}`);
    });

    renderPage();

    expect(await screen.findByText('Roadmap')).toBeInTheDocument();
    expect(screen.getByText('nightly-sync')).toBeInTheDocument();
  });

  it('uses backend publish modes in the create dialog', async () => {
    const user = userEvent.setup();
    apiRequest.mockImplementation(async (path) => {
      if (path === '/projects') {
        return [{ id: 'project-1', name: 'Roadmap', status: 'active', default_branch: 'main' }];
      }
      if (path === '/flows') {
        return [{
          flow_id: 'flow-1',
          canonical_name: 'nightly-sync',
          status: 'published',
          lifecycle_status: 'active',
          coding_agent: 'qwen',
        }];
      }
      if (path === '/run-schedules') {
        return [];
      }
      if (path === '/settings/runtime') {
        return { coding_agent: 'qwen' };
      }
      if (path.startsWith('/settings/publish-modes?context=schedule')) {
        return {
          options: [
            { code: 'branch', label: 'Branch', enabled: true },
            { code: 'direct_push', label: 'Direct push', enabled: true },
            { code: 'pr', label: 'PR', enabled: false },
          ],
        };
      }
      throw new Error(`Unexpected API path: ${path}`);
    });

    renderPage();

    await screen.findByText('New schedule');
    await waitFor(() => expect(apiRequest).toHaveBeenCalledWith(
      '/settings/publish-modes?context=schedule&project_id=project-1'
    ));
    await user.click(screen.getByText('New schedule'));

    const publishModeField = within(screen.getByText('Publish mode').closest('.ant-form-item'));
    fireEvent.mouseDown(publishModeField.getByRole('combobox'));

    const branchOption = (await screen.findAllByText('Branch'))
      .find((node) => node.closest('.ant-select-item-option'))
      ?.closest('.ant-select-item-option');
    expect(branchOption).toBeInTheDocument();
    expect(await screen.findByText('Direct push')).toBeInTheDocument();
    const prOption = (await screen.findAllByText('PR'))
      .find((node) => node.closest('.ant-select-item-option'))
      ?.closest('.ant-select-item-option');
    expect(prOption).toBeInTheDocument();
    expect(prOption).toHaveClass('ant-select-item-option-disabled');
    expect(within(prOption).getByText('PR').closest('.publish-mode-option-label--disabled')).toBeInTheDocument();
    const prBadge = within(prOption).getByLabelText(PR_PUBLISH_MODE_TOOLTIP);
    await user.hover(prBadge);
    expect(await screen.findByText(PR_PUBLISH_MODE_TOOLTIP)).toBeInTheDocument();
    expect(screen.queryByText('Local')).not.toBeInTheDocument();
  });

  it('sends repository selection when creating a schedule', async () => {
    const user = userEvent.setup();
    let schedulePayload = null;
    apiRequest.mockImplementation(async (path, options) => {
      if (path === '/projects') {
        return [{
          id: 'project-1',
          name: 'Roadmap',
          status: 'active',
          default_branch: 'main',
          repositories: [
            { alias: 'main', repo_url: 'git@example.com:main.git', default_branch: 'main' },
            { alias: 'api', repo_url: 'git@example.com:api.git', default_branch: 'develop' },
          ],
        }];
      }
      if (path === '/flows') {
        return [{
          flow_id: 'flow-1',
          canonical_name: 'nightly-sync@1.0',
          status: 'published',
          lifecycle_status: 'active',
          coding_agent: 'qwen',
          multirepository: false,
        }];
      }
      if (path === '/flows/flow-1') {
        return {
          flow_id: 'flow-1',
          canonical_name: 'nightly-sync@1.0',
          flow_yaml: 'id: nightly-sync\nversion: "1.0"\ncanonical_name: nightly-sync@1.0\nstart_node_id: done\nnodes:\n  - id: done\n    type: terminal\n',
          multirepository: false,
        };
      }
      if (path === '/run-schedules' && options?.method === 'POST') {
        schedulePayload = JSON.parse(options.body);
        return { id: 'schedule-1' };
      }
      if (path === '/run-schedules') {
        return [];
      }
      if (path === '/settings/runtime') {
        return { coding_agent: 'qwen' };
      }
      if (path.startsWith('/settings/publish-modes?context=schedule')) {
        return { options: [{ code: 'local', label: 'Local', enabled: true }] };
      }
      throw new Error(`Unexpected API path: ${path}`);
    });

    renderPage();

    await screen.findByText('New schedule');
    await user.click(screen.getByText('New schedule'));

    const repositoriesItem = screen.getByText('Repositories to be used for this schedule').closest('.ant-form-item');
    expect(within(repositoriesItem).getByText('repo:main->branch(main)')).toBeInTheDocument();
    expect(within(repositoriesItem).getByText('repo:api->branch(develop)')).toBeInTheDocument();
    fireEvent.mouseDown(within(repositoriesItem).getByRole('combobox'));
    expect((await screen.findAllByText('alias')).length).toBeGreaterThan(0);
    expect((await screen.findAllByText('branch')).length).toBeGreaterThan(0);

    const flowLabel = screen.getAllByText('Flow')
      .find((node) => node.tagName.toLowerCase() === 'label');
    const flowField = within(flowLabel.closest('.ant-form-item'));
    expect(flowField.getByRole('combobox')).not.toHaveAttribute('readonly');
    fireEvent.mouseDown(flowField.getByRole('combobox'));
    await user.click(await screen.findByText('nightly-sync@1.0'));

    expect(screen.getByText('Repositories to be used for this schedule')).toBeInTheDocument();
    expect(screen.getByText('Repository to store project scoped artifacts')).toBeInTheDocument();
    expect(screen.queryByText('Flow repository')).not.toBeInTheDocument();
    expect(screen.queryByLabelText('Target branch')).not.toBeInTheDocument();

    await user.type(screen.getByLabelText('Feature request'), 'Run nightly sync');
    await user.type(screen.getByLabelText('Cron expression'), '0 */30 * * * *');
    await user.click(screen.getByRole('button', { name: 'Create' }));

    expect(schedulePayload.repository_aliases).toEqual(['main', 'api']);
    expect(schedulePayload.flow_repository_alias).toEqual('main');
    expect(schedulePayload.target_branch).toEqual('main');
  });

  it('lets normal schedules choose one selected repository for project scoped artifacts', async () => {
    const user = userEvent.setup();
    let schedulePayload = null;
    apiRequest.mockImplementation(async (path, options) => {
      if (path === '/projects') {
        return [{
          id: 'project-1',
          name: 'Roadmap',
          status: 'active',
          default_branch: 'main',
          repositories: [
            { alias: 'main', repo_url: 'git@example.com:main.git', default_branch: 'main' },
            { alias: 'api', repo_url: 'git@example.com:api.git', default_branch: 'develop' },
          ],
        }];
      }
      if (path === '/flows') {
        return [{
          flow_id: 'flow-1',
          canonical_name: 'nightly-sync@1.0',
          status: 'published',
          lifecycle_status: 'active',
          coding_agent: 'qwen',
          multirepository: false,
        }];
      }
      if (path === '/flows/flow-1') {
        return {
          flow_id: 'flow-1',
          canonical_name: 'nightly-sync@1.0',
          flow_yaml: 'id: nightly-sync\nversion: "1.0"\ncanonical_name: nightly-sync@1.0\nstart_node_id: done\nnodes:\n  - id: done\n    type: terminal\n',
          multirepository: false,
        };
      }
      if (path === '/run-schedules' && options?.method === 'POST') {
        schedulePayload = JSON.parse(options.body);
        return { id: 'schedule-1' };
      }
      if (path === '/run-schedules') {
        return [];
      }
      if (path === '/settings/runtime') {
        return { coding_agent: 'qwen' };
      }
      if (path.startsWith('/settings/publish-modes?context=schedule')) {
        return { options: [{ code: 'local', label: 'Local', enabled: true }] };
      }
      throw new Error(`Unexpected API path: ${path}`);
    });

    renderPage();

    await screen.findByText('New schedule');
    await user.click(screen.getByText('New schedule'));

    const flowLabel = screen.getAllByText('Flow')
      .find((node) => node.tagName.toLowerCase() === 'label');
    const flowRow = flowLabel.closest('.schedule-flow-select-row');
    const flowField = within(flowLabel.closest('.ant-form-item'));
    fireEvent.mouseDown(flowField.getByRole('combobox'));
    await user.click(await screen.findByText('nightly-sync@1.0'));

    const artifactsLabel = await screen.findByText('Repository to store project scoped artifacts');
    expect(artifactsLabel.closest('.schedule-flow-select-row')).toBe(flowRow);
    expect(within(flowRow).getByText('main')).toBeInTheDocument();

    const artifactsField = within(artifactsLabel.closest('.ant-form-item'));
    fireEvent.mouseDown(artifactsField.getByRole('combobox'));
    const apiOption = (await screen.findAllByText('api'))
      .find((node) => node.closest('.ant-select-item-option'));
    fireEvent.click(apiOption.closest('.ant-select-item-option'));

    await user.type(screen.getByLabelText('Feature request'), 'Run nightly sync');
    await user.type(screen.getByLabelText('Cron expression'), '0 */30 * * * *');
    await user.click(screen.getByRole('button', { name: 'Create' }));

    expect(schedulePayload.repository_aliases).toEqual(['main', 'api']);
    expect(schedulePayload.flow_repository_alias).toEqual('api');
  });

  it('hides target branch for single-repository projects in the create dialog', async () => {
    const user = userEvent.setup();
    let schedulePayload = null;
    apiRequest.mockImplementation(async (path, options) => {
      if (path === '/projects') {
        return [{
          id: 'project-1',
          name: 'Roadmap',
          status: 'active',
          default_branch: 'develop',
          repo_url: 'git@example.com:roadmap.git',
        }];
      }
      if (path === '/flows') {
        return [{
          flow_id: 'flow-1',
          canonical_name: 'nightly-sync@1.0',
          status: 'published',
          lifecycle_status: 'active',
          coding_agent: 'qwen',
          multirepository: false,
        }];
      }
      if (path === '/flows/flow-1') {
        return {
          flow_id: 'flow-1',
          canonical_name: 'nightly-sync@1.0',
          flow_yaml: 'id: nightly-sync\nversion: "1.0"\ncanonical_name: nightly-sync@1.0\nstart_node_id: done\nnodes:\n  - id: done\n    type: terminal\n',
          multirepository: false,
        };
      }
      if (path === '/run-schedules' && options?.method === 'POST') {
        schedulePayload = JSON.parse(options.body);
        return { id: 'schedule-1' };
      }
      if (path === '/run-schedules') {
        return [];
      }
      if (path === '/settings/runtime') {
        return { coding_agent: 'qwen' };
      }
      if (path.startsWith('/settings/publish-modes?context=schedule')) {
        return { options: [{ code: 'local', label: 'Local', enabled: true }] };
      }
      throw new Error(`Unexpected API path: ${path}`);
    });

    renderPage();

    await screen.findByText('New schedule');
    await user.click(screen.getByText('New schedule'));

    expect(screen.queryByLabelText('Target branch')).not.toBeInTheDocument();

    const flowLabel = screen.getAllByText('Flow')
      .find((node) => node.tagName.toLowerCase() === 'label');
    const flowField = within(flowLabel.closest('.ant-form-item'));
    fireEvent.mouseDown(flowField.getByRole('combobox'));
    await user.click(await screen.findByText('nightly-sync@1.0'));

    expect(screen.queryByLabelText('Target branch')).not.toBeInTheDocument();

    await user.type(screen.getByLabelText('Feature request'), 'Run nightly sync');
    await user.type(screen.getByLabelText('Cron expression'), '0 */30 * * * *');
    await user.click(screen.getByRole('button', { name: 'Create' }));

    expect(schedulePayload.repository_aliases).toEqual(['main']);
    expect(schedulePayload.flow_repository_alias).toEqual('main');
    expect(schedulePayload.target_branch).toEqual('develop');
  });
});
