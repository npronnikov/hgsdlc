import {
  afterEach, beforeEach, describe, expect, it, vi,
} from 'vitest';
import {
  render, screen, waitFor,
} from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, useLocation } from 'react-router-dom';
import RunConsole from './RunConsole.jsx';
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

function LocationProbe() {
  const location = useLocation();
  return <div data-testid="location-probe">{`${location.pathname}${location.search}`}</div>;
}

function renderPage(route = '/run-console') {
  return render(
    <MemoryRouter initialEntries={[route]}>
      <RunConsole />
      <LocationProbe />
    </MemoryRouter>,
  );
}

describe('RunConsole product owner navigation', () => {
  beforeEach(() => {
    authState.user = { roles: ['PRODUCT_OWNER'] };
    apiRequest.mockReset();
    apiRequest.mockImplementation(async (path) => {
      if (path === '/runs?limit=200') {
        return [{
          run_id: 'e8d25bcc-befd-48d3-986f-9ca7645f04b7',
          project_id: 'project-1',
          status: 'running',
          flow_canonical_name: 'idea-to-dev',
          created_at: '2026-07-02T10:00:00Z',
          current_node_id: 'draft-solution',
        }];
      }
      if (path === '/projects') {
        return [{ id: 'project-1', name: 'Roadmap' }];
      }
      throw new Error(`Unexpected API path: ${path}`);
    });
  });

  afterEach(() => {
    vi.clearAllMocks();
    document.body.innerHTML = '';
  });

  it('opens product pipeline when product owner clicks a run in the list', async () => {
    const user = userEvent.setup();
    renderPage('/run-console');

    const roadmapLabels = await screen.findAllByText('Roadmap');
    await user.click(roadmapLabels[roadmapLabels.length - 1]);

    await waitFor(() => {
      expect(screen.getByTestId('location-probe')).toHaveTextContent('/product-pipeline?runId=e8d25bcc-befd-48d3-986f-9ca7645f04b7');
    });
  });

  it('redirects product owner from run-console detail to product pipeline detail', async () => {
    renderPage('/run-console?runId=e8d25bcc-befd-48d3-986f-9ca7645f04b7');

    await waitFor(() => {
      expect(screen.getByTestId('location-probe')).toHaveTextContent('/product-pipeline?runId=e8d25bcc-befd-48d3-986f-9ca7645f04b7');
    });
  });
});
