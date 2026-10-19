import {
  afterEach, beforeEach, describe, expect, it, vi,
} from 'vitest';
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import type { JSX } from 'react';
import type { NavigateFunction } from 'react-router-dom';
import { RunListView } from './RunListView';

const testState = vi.hoisted(() => ({
  fetchRuns: vi.fn(),
  fetchRunListCounts: vi.fn(),
  fetchRunCreators: vi.fn(),
  fetchProjects: vi.fn(),
}));

vi.mock('../api', () => ({
  fetchRuns: testState.fetchRuns,
  fetchRunListCounts: testState.fetchRunListCounts,
  fetchRunCreators: testState.fetchRunCreators,
  fetchProjects: testState.fetchProjects,
}));

vi.mock('@app/shell', () => ({
  HeaderActionsPortal: ({ children }: { children: JSX.Element | JSX.Element[] }) => <>{children}</>,
}));

vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  return {
    ...actual,
    useAuth: () => ({ user: { username: 'test', roles: ['TEAM_MEMBER'] } }),
  };
});

function mockListApi(runs: unknown[] = [], total = runs.length): void {
  testState.fetchRuns.mockResolvedValue(runs);
  testState.fetchRunListCounts.mockResolvedValue({ count: total, by_status: {} });
  testState.fetchRunCreators.mockResolvedValue([]);
  testState.fetchProjects.mockResolvedValue([]);
}

function renderView(): NavigateFunction {
  const navigate = vi.fn() as unknown as NavigateFunction;
  render(<RunListView navigate={navigate} />);
  return navigate;
}

describe('RunListView search debounce', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    mockListApi();
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.clearAllMocks();
    document.body.innerHTML = '';
  });

  it('sends the typed search once after 300ms with page reset to 0', async () => {
    vi.useFakeTimers();
    renderView();
    expect(testState.fetchRuns).toHaveBeenCalledTimes(1);

    const search = screen.getByPlaceholderText('Search run id, flow, branch, node');
    fireEvent.change(search, { target: { value: 'f' } });
    fireEvent.change(search, { target: { value: 'fe' } });
    fireEvent.change(search, { target: { value: 'fea' } });

    await act(async () => { await vi.advanceTimersByTimeAsync(299); });
    expect(testState.fetchRuns).toHaveBeenCalledTimes(1);

    await act(async () => { await vi.advanceTimersByTimeAsync(1); });
    expect(testState.fetchRuns).toHaveBeenCalledTimes(2);
    expect(testState.fetchRuns).toHaveBeenLastCalledWith({
      page: 0,
      size: 10,
      createdBy: null,
      projectId: null,
      statuses: null,
      search: 'fea',
    });
  });

  it('fetches exactly once on mount without search input, even past the debounce window', async () => {
    vi.useFakeTimers();
    renderView();

    await act(async () => { await vi.advanceTimersByTimeAsync(400); });

    expect(testState.fetchRuns).toHaveBeenCalledTimes(1);
    expect(testState.fetchRuns).toHaveBeenCalledWith({
      page: 0,
      size: 10,
      createdBy: null,
      projectId: null,
      statuses: null,
      search: null,
    });
  });
});

describe('RunListView pagination', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    mockListApi([{ run_id: 'run-1', project_id: 'p-1', flow_canonical_name: 'idea-to-dev@1.0' }], 25);
  });

  afterEach(() => {
    vi.clearAllMocks();
    document.body.innerHTML = '';
  });

  it('requests the second server page when antd page 2 is clicked', async () => {
    renderView();

    expect(await screen.findByText('idea-to-dev@1.0')).toBeInTheDocument();
    fireEvent.click(screen.getByTitle('2'));

    await waitFor(() => expect(testState.fetchRuns).toHaveBeenLastCalledWith(
      expect.objectContaining({ page: 1 }),
    ));
  });
});

describe('RunListView cleared runs', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    mockListApi([
      { run_id: 'run-1', project_id: 'p-1', flow_canonical_name: 'flow-a@1.0' },
      {
        run_id: 'run-2',
        project_id: 'p-1',
        flow_canonical_name: 'flow-b@1.0',
        status: 'failed',
        cleared_at: '2026-09-01T00:00:00Z',
      },
    ]);
  });

  afterEach(() => {
    vi.clearAllMocks();
    document.body.innerHTML = '';
  });

  it('marks only the cleared run with the cleared icon', async () => {
    renderView();

    expect(await screen.findAllByTestId('run-cleared-icon')).toHaveLength(1);
  });
});

describe('RunListView approval phases', () => {
  afterEach(() => { document.body.innerHTML = ''; });
  it('shows all current approval phases with an actionable status tone', async () => {
    mockListApi([
      { run_id: 'r1', status: 'waiting_gate', current_gate: { status: 'awaiting_assignee_decision' } },
      { run_id: 'r2', status: 'waiting_gate', current_gate: { status: 'review_in_progress' } },
      { run_id: 'r3', status: 'waiting_gate', current_gate: { status: 'awaiting_final_assignee_decision' } },
    ]);
    renderView();
    for (const label of ['Awaiting Assignee Decision', 'Review In Progress', 'Awaiting Final Assignee Decision']) {
      const tag = await screen.findByText(label);
      expect(tag).toHaveClass('status-chip-warn');
    }
  });
});
