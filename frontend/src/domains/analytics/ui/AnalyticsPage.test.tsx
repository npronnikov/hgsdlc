import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, useLocation } from 'react-router-dom';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { AnalyticsPage } from './AnalyticsPage';
import { getAnalyticsOptions, getTeamAnalytics, getMemberRuns, getAnalyticsAutonomy } from '../api/analyticsApi';

const auth = vi.hoisted(() => ({ user: { username: 'admin', roles: ['ADMIN'], teamId: undefined as string | undefined } }));
vi.mock('@shared/index', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@shared/index')>()), useAuth: () => auth,
}));
vi.mock('../api/analyticsApi', () => ({
  getAnalyticsOptions: vi.fn(), getTeamAnalytics: vi.fn(), getMemberRuns: vi.fn(), getAnalyticsAutonomy: vi.fn(),
}));
vi.mock('@app/shell', () => ({ HeaderActionsPortal: ({ children }: { children: React.ReactNode }) => <>{children}</> }));

const metrics = { successful: 4, failed: 1, cancelled: 0, previous_successful: 2, success_rate: 80,
  previous_success_rate: 50, median_duration_minutes: 12, known_tokens: null, token_coverage: 0,
  active_members: 1, current_members: 1, average_ai_execution_minutes: 18, ai_timing_coverage: 4,
  average_human_wait_minutes: 7.5, human_wait_timing_coverage: 5 };
const snapshot = {
  period: { current_from: '2026-08-09T00:00:00Z', current_to: '2026-09-08T00:00:00Z',
    previous_from: '2026-07-10T00:00:00Z', previous_to: '2026-08-09T00:00:00Z' },
  summary: metrics, teams: [{ id: 't1', name: 'Platform', metrics,
    members: [{ username: 'anna', display_name: 'Anna', current_member: true, metrics }] }],
};

function Location() { return <output aria-label="Location">{useLocation().search}</output>; }
function mount(path = '/analytics') {
  return render(<MemoryRouter initialEntries={[path]} future={{ v7_startTransition: true, v7_relativeSplatPath: true }}><AnalyticsPage /><Location /></MemoryRouter>);
}

describe('AnalyticsPage', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    auth.user.roles = ['ADMIN'];
    auth.user.teamId = undefined;
    vi.mocked(getAnalyticsOptions).mockResolvedValue({
      teams: [{ id: 't1', name: 'Platform' }], projects: [{ id: 'p1', name: 'API', team_id: 't1' }],
    });
    vi.mocked(getTeamAnalytics).mockResolvedValue(snapshot);
    vi.mocked(getMemberRuns).mockResolvedValue({ runs: [{ id: 'r1', project_id: 'p1', project_name: 'API',
      flow: 'development@1', status: 'COMPLETED', finished_at: '2026-09-07T12:00:00Z',
      duration_minutes: 12, ai_execution_minutes: 3, ai_execution_complete: false,
      human_wait_minutes: 2, human_wait_complete: true, known_tokens: null, error_code: null }] });
    vi.mocked(getAnalyticsAutonomy).mockResolvedValue({ flows: [] });
  });

  it('shows automation separately from clickable participants', async () => {
    vi.mocked(getTeamAnalytics).mockResolvedValue({ ...snapshot,
      teams: [{ ...snapshot.teams[0]!, automation: { ...metrics, successful: 9, active_members: 0, current_members: 0 } }],
    });
    mount();
    const row = (await screen.findByText('Automation')).closest('tr')!;
    expect(within(row).getByText('9')).toBeInTheDocument();
    expect(within(row).queryByRole('button')).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Anna' })).toBeInTheDocument();
  });

  it.each(['PRODUCT_OWNER', 'TEAM_MEMBER'])('defaults to the current team for %s before loading results', async role => {
    auth.user.roles = [role];
    auth.user.teamId = 't1';
    mount('/analytics?tab=teams&period=7d');
    await screen.findByRole('button', { name: 'Anna' });
    expect(screen.getByLabelText('Location')).toHaveTextContent('team_id=t1');
    expect(getTeamAnalytics).toHaveBeenCalled();
    for (const [filters] of vi.mocked(getTeamAnalytics).mock.calls) expect(filters.teamId).toBe('t1');
  });

  it.each(['team_id=t1', 'project_id=p1'])('preserves explicit scope %s instead of adding the current team', async query => {
    auth.user.teamId = 't2';
    mount(`/analytics?${query}&period=7d`);
    await screen.findByRole('button', { name: 'Anna' });
    expect(screen.getByLabelText('Location')).toHaveTextContent(query);
    expect(screen.getByLabelText('Location')).not.toHaveTextContent('team_id=t2');
    expect(getTeamAnalytics).toHaveBeenLastCalledWith(expect.objectContaining({
      teamId: query.startsWith('team_id') ? 't1' : undefined, period: '7d',
    }));
  });

  it('allows clearing the initial team and keeps all teams after refresh and tab changes', async () => {
    auth.user.teamId = 't1';
    const user = userEvent.setup();
    mount();
    await screen.findByRole('button', { name: 'Anna' });
    expect(screen.getByLabelText('Location')).toHaveTextContent('team_id=t1');
    const select = screen.getByRole('combobox', { name: 'Team' }).closest('.ant-select')!;
    const clear = select.querySelector('.ant-select-clear');
    expect(clear).not.toBeNull();
    await user.click(clear!);
    await waitFor(() => expect(getTeamAnalytics).toHaveBeenLastCalledWith(expect.objectContaining({ teamId: undefined })));
    await user.click(screen.getByRole('button', { name: 'Refresh' }));
    await user.click(screen.getByRole('tab', { name: 'Autonomy' }));
    await user.click(screen.getByRole('tab', { name: 'Team results' }));
    await screen.findByRole('button', { name: 'Anna' });
    expect(screen.getByLabelText('Location')).not.toHaveTextContent('team_id');
    expect(getTeamAnalytics).toHaveBeenLastCalledWith(expect.objectContaining({ teamId: undefined }));
  });

  it('starts with all teams when the user has no team', async () => {
    mount();
    await screen.findByRole('button', { name: 'Anna' });
    expect(getTeamAnalytics).toHaveBeenLastCalledWith(expect.objectContaining({ teamId: undefined }));
    expect(screen.getByLabelText('Location')).not.toHaveTextContent('team_id');
  });

  it('opens actual participant runs without losing the team filters', async () => {
    const user = userEvent.setup();
    mount('/analytics?team_id=t1&project_id=p1&period=7d');
    await user.click(await screen.findByRole('button', { name: 'Anna' }));
    expect(await screen.findByText('development@1')).toBeInTheDocument();
    expect(getMemberRuns).toHaveBeenCalledWith(expect.objectContaining({ teamId: 't1', projectId: 'p1', period: '7d' }), 'anna');
    expect(screen.getByLabelText('Location')).toHaveTextContent('team_id=t1&project_id=p1&period=7d');
  });

  it('shows timing averages and marks a participant run with incomplete AI timing', async () => {
    const user = userEvent.setup();
    mount();
    await user.click(await screen.findByRole('button', { name: 'Anna' }));
    const drawer = screen.getByRole('dialog');
    expect(within(drawer).getByText('AI execution per run')).toBeInTheDocument();
    expect(within(drawer).getByText('User wait per run')).toBeInTheDocument();
    expect(within(drawer).getByText('Calculated for 4 of 5 runs')).toBeInTheDocument();
    expect(within(drawer).getByRole('columnheader', { name: 'AI execution' })).toBeInTheDocument();
    expect(within(drawer).getByRole('columnheader', { name: 'User wait' })).toBeInTheDocument();
    expect(within(drawer).getByText('≥ 3.00 min.sec')).toBeInTheDocument();
    expect(within(drawer).getByText('2.00 min.sec')).toBeInTheDocument();
  });

  it('preserves project and period when switching to autonomy', async () => {
    const user = userEvent.setup();
    mount('/analytics?team_id=t1&project_id=p1&period=7d');
    await screen.findByRole('button', { name: 'Anna' });
    await user.click(screen.getByRole('tab', { name: 'Autonomy' }));
    await waitFor(() => expect(getAnalyticsAutonomy).toHaveBeenCalledWith('p1', '7d'));
    expect(screen.getByLabelText('Location')).toHaveTextContent('project_id=p1');
    expect(screen.getByLabelText('Location')).toHaveTextContent('period=7d');
    expect(screen.getByLabelText('Location')).toHaveTextContent('tab=autonomy');
  });

  it.each(['ADMIN', 'FLOW_CONFIGURATOR', 'PRODUCT_OWNER', 'TEAM_MEMBER'])('shows both tabs and participant statistics for %s', async role => {
    auth.user.roles = [role];
    mount('/analytics?tab=teams&project_id=p1');
    expect(await screen.findByRole('button', { name: 'Anna' })).toBeInTheDocument();
    expect(screen.getByRole('tab', { name: 'Team results' })).toBeInTheDocument();
    expect(screen.getByRole('tab', { name: 'Autonomy' })).toBeInTheDocument();
  });

  it('keeps the comparison dates and UTC context visible for autonomy-only users', async () => {
    auth.user.roles = ['TEAM_MEMBER'];
    vi.mocked(getAnalyticsAutonomy).mockResolvedValue({ flows: [], period: snapshot.period });
    mount('/analytics?tab=autonomy&project_id=p1');
    expect(await screen.findByText(/UTC/)).toBeInTheDocument();
    expect(screen.getByText(/2026-08-09/)).toHaveTextContent('2026-07-10');
  });

  it('shows a request error instead of an invented zero summary', async () => {
    vi.mocked(getTeamAnalytics).mockRejectedValue(new Error('Access revoked'));
    mount();
    expect(await screen.findByText('Access revoked')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Anna' })).not.toBeInTheDocument();
  });

  it('does not issue a data query when a URL project is outside available scope', async () => {
    mount('/analytics?project_id=unavailable');
    expect(await screen.findByRole('alert')).toHaveTextContent('selected team or project');
    expect(getTeamAnalytics).not.toHaveBeenCalled();
  });
});
