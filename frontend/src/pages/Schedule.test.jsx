import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import userEvent from '@testing-library/user-event';
import Schedule from './Schedule.jsx';
import { apiRequest } from '../api/request.js';
import {
  DISABLED_PUBLISH_MODE_TOOLTIP,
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
      if (path === '/settings/publish-modes?context=schedule') {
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
      if (path === '/settings/publish-modes?context=schedule') {
        return {
          options: [
            { code: 'branch', label: 'Branch', enabled: true },
            { code: 'direct_push', label: 'Direct push', enabled: true },
            { code: 'pr', label: 'PR', enabled: false },
            { code: 'local', label: 'Local', enabled: false },
          ],
        };
      }
      throw new Error(`Unexpected API path: ${path}`);
    });

    renderPage();

    await screen.findByText('New schedule');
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
    const localOption = (await screen.findAllByText('Local'))
      .find((node) => node.closest('.ant-select-item-option'))
      ?.closest('.ant-select-item-option');
    expect(localOption).toBeInTheDocument();
    expect(localOption).toHaveClass('ant-select-item-option-disabled');
    expect(within(localOption).getByText('Local').closest('.publish-mode-option-label--disabled')).toBeInTheDocument();
    const localBadge = within(localOption).getByLabelText(DISABLED_PUBLISH_MODE_TOOLTIP);
    await user.hover(localBadge);
    expect(await screen.findByText(DISABLED_PUBLISH_MODE_TOOLTIP)).toBeInTheDocument();
  });
});
