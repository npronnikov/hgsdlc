import { beforeEach, describe, expect, it, vi } from 'vitest';
import { apiRequest } from '@shared/api/request';

vi.mock('@shared/api/request', () => ({
  apiRequest: vi.fn(),
}));

vi.mock('@shared/index', () => ({
  fetchProjectsLookup: vi.fn(),
  fetchRuntimeSettingsLookup: vi.fn(),
}));

import { fetchRunCreators, fetchRunListCounts, fetchRuns } from './runConsoleApi';

describe('runConsoleApi run-list wire format', () => {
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

  it('fetchRunCreators hits /runs/creators', async () => {
    await fetchRunCreators();
    expect(apiRequest).toHaveBeenCalledWith('/runs/creators');
  });
});
