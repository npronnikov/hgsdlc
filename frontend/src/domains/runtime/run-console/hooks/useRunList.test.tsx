import { act, renderHook, waitFor } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';

const testState = vi.hoisted(() => ({
  fetchRuns: vi.fn(),
  fetchRunListCounts: vi.fn(),
  fetchRunCreators: vi.fn(),
  fetchProjects: vi.fn(),
  messageErrorFrom: vi.fn(),
  t: (key: string) => key,
}));

vi.mock('../api', () => ({
  fetchRuns: testState.fetchRuns,
  fetchRunListCounts: testState.fetchRunListCounts,
  fetchRunCreators: testState.fetchRunCreators,
  fetchProjects: testState.fetchProjects,
}));

vi.mock('@shared/index', () => ({
  message: { errorFrom: testState.messageErrorFrom },
}));

vi.mock('react-i18next', () => ({
  useTranslation: () => ({ t: testState.t }),
}));

import { ACTIVE_RUN_STATUSES } from '@shared/lib/ACTIVE_RUN_STATUSES';
import { FAILED_GROUP_STATUSES, RUN_LIST_PAGE_SIZE, useRunList } from './useRunList';

function mockHappyPath(): void {
  testState.fetchRuns.mockResolvedValue([{ run_id: 'r-1', status: 'running' }]);
  testState.fetchRunListCounts.mockResolvedValue({
    count: 12,
    by_status: { created: 2, running: 1, waiting_gate: 3, publish_failed: 1, completed: 5 },
  });
  testState.fetchRunCreators.mockResolvedValue(['admin', 'igor']);
  testState.fetchProjects.mockResolvedValue([]);
}

async function renderSettled(args?: Parameters<typeof useRunList>[0]) {
  const rendered = renderHook(() => useRunList(args));
  await waitFor(() => expect(rendered.result.current.loading).toBe(false));
  return rendered;
}

describe('useRunList (server-side list)', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    mockHappyPath();
  });

  it('loads page 0 with default size and no filters, and takes total/stats/creators from the server', async () => {
    const { result } = await renderSettled();

    expect(testState.fetchRuns).toHaveBeenCalledWith({
      page: 0,
      size: RUN_LIST_PAGE_SIZE,
      createdBy: null,
      projectId: null,
      statuses: null,
      search: null,
    });
    expect(testState.fetchRunListCounts).toHaveBeenCalledTimes(1);
    expect(testState.fetchRunCreators).toHaveBeenCalledTimes(1);
    expect(result.current.total).toBe(12);
    expect(result.current.creators).toEqual(['admin', 'igor']);
    expect(result.current.stats).toEqual({
      total: 12,
      active: 7,
      waitingGate: 3,
      publishFailed: 1,
      completed: 5,
    });
  });

  it('expands virtual status filters into status sets and passes single filters as one-element lists', async () => {
    const { result } = await renderSettled();

    await act(async () => { result.current.applyFilters({ status: 'active' }); });
    await waitFor(() => expect(testState.fetchRuns).toHaveBeenLastCalledWith(
      expect.objectContaining({ statuses: ACTIVE_RUN_STATUSES }),
    ));

    await act(async () => { result.current.applyFilters({ status: 'failed_group' }); });
    await waitFor(() => expect(testState.fetchRuns).toHaveBeenLastCalledWith(
      expect.objectContaining({ statuses: FAILED_GROUP_STATUSES }),
    ));

    await act(async () => { result.current.applyFilters({ status: 'waiting_gate' }); });
    await waitFor(() => expect(testState.fetchRuns).toHaveBeenLastCalledWith(
      expect.objectContaining({ statuses: ['waiting_gate'] }),
    ));
  });

  it('resets to page 0 when filters change', async () => {
    const { result } = await renderSettled();

    await act(async () => { result.current.onPageChange(3, RUN_LIST_PAGE_SIZE); });
    await waitFor(() => expect(testState.fetchRuns).toHaveBeenLastCalledWith(
      expect.objectContaining({ page: 2 }),
    ));

    await act(async () => { result.current.applyFilters({ createdBy: 'igor' }); });
    await waitFor(() => expect(testState.fetchRuns).toHaveBeenLastCalledWith(
      expect.objectContaining({ page: 0, createdBy: 'igor' }),
    ));
  });

  it('maps 1-based antd page to 0-based and keeps the chosen page size', async () => {
    const { result } = await renderSettled();

    await act(async () => { result.current.onPageChange(2, 50); });
    await waitFor(() => expect(testState.fetchRuns).toHaveBeenLastCalledWith(
      expect.objectContaining({ page: 1, size: 50 }),
    ));
    expect(result.current.pageSize).toBe(50);
  });

  it('sums active stats across all active statuses from by_status', async () => {
    testState.fetchRunListCounts.mockResolvedValue({
      count: 3,
      by_status: Object.fromEntries(ACTIVE_RUN_STATUSES.map((status) => [status, 1])),
    });
    const { result } = await renderSettled();

    expect(result.current.stats.active).toBe(ACTIVE_RUN_STATUSES.length);
  });
});
