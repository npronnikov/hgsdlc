// Слитный сьют: 3 исходных файла (рецепт merge-suites v2 + канонический мок-харнесс).

import { beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import { apiRequest } from '@shared/api/request';
import { fetchRunCreators, fetchRunListCounts, fetchRuns } from './api/runConsoleApi';
import { canOpenDebugFromRun } from './ui/RunListView';
import { RunModelResolutionNotice } from './ui/RunModelResolutionNotice';

// apiRequest — vi.fn на весь файл (транспорт дёргает только runConsoleApi);
// @shared/index — importActual-spread с перегруженными lookup'ами: остальные экспорты
// (canDebugFlow для canOpenDebugFromRun-тестов, lookups для runConsoleApi) остаются
// настоящими — голая фабрика голодала бы импорты RunListView.
vi.mock('@shared/api/request', async () => ({ ...await vi.importActual('@shared/api/request'), apiRequest: vi.fn() }));

vi.mock('@shared/index', async () => ({
  ...await vi.importActual<typeof import('@shared/index')>('@shared/index'),
  fetchProjectsLookup: vi.fn(),
  fetchRuntimeSettingsLookup: vi.fn(),
}));

describe('runConsoleApi.test', () => {
  beforeEach(() => {
    vi.mocked(apiRequest).mockReset();
    vi.mocked(apiRequest).mockResolvedValue([]);
  });

  it('fetchRuns without filters hits bare /runs', async () => {
    await fetchRuns();
    expect(apiRequest).toHaveBeenCalledWith('/runs');
  });

  it('fetchRuns encodes pagination and snake_case filters, comma-joining statuses', async () => {
    await fetchRuns({
      page: 2,
      size: 50,
      createdBy: 'igor',
      statuses: ['failed', 'crashed'],
      projectId: 'p-1',
      search: 'fix login',
    });
    expect(apiRequest).toHaveBeenCalledWith(
      '/runs?page=2&size=50&created_by=igor&status=failed%2Ccrashed&project_id=p-1&search=fix+login',
    );
  });

  it('fetchRuns drops empty-string and empty-list filters', async () => {
    await fetchRuns({ page: 0, size: 10, search: '', statuses: [] });
    expect(apiRequest).toHaveBeenCalledWith('/runs?page=0&size=10');
  });

  it('fetchRunListCounts appends the same query to /runs/count', async () => {
    await fetchRunListCounts({ createdBy: 'admin' });
    expect(apiRequest).toHaveBeenCalledWith('/runs/count?created_by=admin');
  });

  it('encodes the debug mode filter for the list and its counts', async () => {
    await fetchRuns({ debugMode: false });
    await fetchRunListCounts({ debugMode: false });
    expect(apiRequest).toHaveBeenCalledWith('/runs?debug_mode=false');
    expect(apiRequest).toHaveBeenCalledWith('/runs/count?debug_mode=false');
  });

  it('fetchRunCreators hits /runs/creators', async () => {
    await fetchRunCreators();
    expect(apiRequest).toHaveBeenCalledWith('/runs/creators');
    await fetchRunCreators(false);
    expect(apiRequest).toHaveBeenCalledWith('/runs/creators?debug_mode=false');
  });
});

describe('canOpenDebugFromRun.test', () => {
  it('requires server capability and a debug run with a canonical flow', () => {
    const row = { debug_mode: true, flow_canonical_name: 'f@1.0' };
    expect(canOpenDebugFromRun(row, { roles: ['UNKNOWN'], permissions: { flow_debug: true } })).toBe(true);
    expect(canOpenDebugFromRun(row, { roles: ['ADMIN'], permissions: { flow_debug: false } })).toBe(false);
    expect(canOpenDebugFromRun(row, { roles: ['ADMIN'] })).toBe(false);
    expect(canOpenDebugFromRun({ ...row, debug_mode: false }, { permissions: { flow_debug: true } })).toBe(false);
    expect(canOpenDebugFromRun({ ...row, flow_canonical_name: null }, { permissions: { flow_debug: true } })).toBe(false);
  });
});

describe('RunModelResolutionNotice.test', () => {
  it('shows replacements and implicit consent', () => {
    render(
      <RunModelResolutionNotice
        launchSource="run_console"
        resolution={{
          version: 1,
          selected_model: 'model-a',
          available_models: ['model-a'],
          defaulted_node_ids: ['draft'],
          replacements: [{
            node_id: 'review',
            configured_model: 'old-model',
            effective_model: 'model-a',
          }],
          confirmation: 'implicit',
        }}
      />,
    );

    expect(screen.getByText(/models were replaced/i)).toBeInTheDocument();
    expect(screen.getByText(/review: old-model → model-a/i)).toBeInTheDocument();
    expect(screen.getByText('implicit')).toBeInTheDocument();
    expect(screen.queryByText('draft')).not.toBeInTheDocument();
  });

  it('renders nothing for a legacy run', () => {
    const { container } = render(<RunModelResolutionNotice resolution={null} />);
    expect(container).toBeEmptyDOMElement();
  });
});
