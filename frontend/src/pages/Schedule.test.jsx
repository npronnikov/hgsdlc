import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import Schedule from './Schedule.jsx';
import { apiRequest } from '../api/request.js';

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
      throw new Error(`Unexpected API path: ${path}`);
    });

    renderPage();

    expect(await screen.findByText('Roadmap')).toBeInTheDocument();
    expect(screen.getByText('nightly-sync')).toBeInTheDocument();
  });
});
