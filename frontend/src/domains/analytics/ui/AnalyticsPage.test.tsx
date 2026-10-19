import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, useLocation } from 'react-router-dom';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { AnalyticsPage } from './AnalyticsPage';
import { getAnalyticsOptions, getTeamAnalytics, getMemberRuns, getAnalyticsAutonomy } from '../api/analyticsApi';

const auth = vi.hoisted(() => ({ user: { username: 'admin', roles: ['ADMIN'], permissions: { cross_team_view: true }, teamId: undefined as string | undefined } }));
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
  average_human_wait_minutes: 7.5, human_wait_timing_coverage: 5, rework_count: 2, completed_takeover_count: 1,
  application_errors: 1, human_errors: 0, ai_node_count: 6, human_gate_count: 5, p90_average_human_wait_minutes: 20,
  input_tokens: { value: 100, coverage: 5 }, output_tokens: { value: 50, coverage: 4 }, cache_hit_tokens: { value: 20, coverage: 5 } };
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
    auth.user.permissions = { cross_team_view: true };
    auth.user.teamId = undefined;
    vi.mocked(getAnalyticsOptions).mockResolvedValue({
      teams: [{ id: 't1', name: 'Platform' }], projects: [{ id: 'p1', name: 'API', team_id: 't1' }],
    });
    vi.mocked(getTeamAnalytics).mockResolvedValue(snapshot);
    vi.mocked(getMemberRuns).mockResolvedValue({ runs: [{ id: 'r1', project_id: 'p1', project_name: 'API',
      flow: 'development@1', status: 'COMPLETED', finished_at: '2026-09-07T12:00:00Z',
      duration_minutes: 12, ai_execution_minutes: 3, ai_execution_complete: false,
      human_wait_minutes: 2, human_wait_complete: true, known_tokens: null, error_code: null,
      average_ai_execution_minutes: 1.5, rework_count: 2, completed_takeover_count: 1 }] });
    vi.mocked(getAnalyticsAutonomy).mockResolvedValue({ flows: [] });
  });

  it('shows automation separately from clickable participants', async () => {
    vi.mocked(getTeamAnalytics).mockResolvedValue({ ...snapshot,
      teams: [{ ...snapshot.teams[0]!, automation: { ...metrics, successful: 9, active_members: 0, current_members: 0 } }],
    });
    mount();
    const row = (await screen.findByText('Automation')).closest('tr')!;
    expect(within(row).getByText('9 / 80%')).toBeInTheDocument();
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

  it.each([
    ['CLIENT_UNKNOWN_ROLE', true], ['ADMIN', false],
  ])('uses explicit cross-team capability for %s with permission %s', async (role, allowed) => {
    auth.user.roles = [String(role)];
    auth.user.permissions = { cross_team_view: Boolean(allowed) };
    auth.user.teamId = 'another-team';
    mount('/analytics?team_id=t1&project_id=p1');
    await userEvent.click(await screen.findByRole('button', { name: 'Anna' }));
    await screen.findByText('development@1');
    if (allowed) expect(screen.getByRole('link', { name: 'r1' })).toBeInTheDocument();
    else expect(screen.queryByRole('link', { name: 'r1' })).not.toBeInTheDocument();
  });

  it('shows totals, combined success, interventions and timing without units in table cells', async () => {
    mount();
    const table = await screen.findByRole('table');
    const headers = within(table).getAllByRole('columnheader').map(header => header.textContent);
    expect(headers).toEqual(['Team / member', 'Total runs', 'Successful runs',
      'rework/takeover', 'Average user wait time', 'User wait: p90', 'User errors', 'Cancelled',
      'Average AI node execution time', 'Platform failures', 'Output tokens', 'Input tokens', 'Cache hits']);
    expect(headers).not.toContain('Time, min.sec');
    expect(within(table).getAllByText('4 / 80%').length).toBeGreaterThan(0);
    expect(within(table).getAllByText('2 / 1').length).toBeGreaterThan(0);
    expect(within(table).getAllByText('00:07:30').length).toBeGreaterThan(0);
    expect(within(table).queryByText(/min.sec/)).not.toBeInTheDocument();
    expect(within(table).getAllByText('50*').length).toBeGreaterThan(0);
    expect(within(table).getAllByText('00:20:00').length).toBeGreaterThan(0);
  });

  it('shows separate error categories and shares of all runs', async () => {
    const categorized = { ...metrics, successful: 4, failed: 3, cancelled: 1, success_rate: 50,
      application_errors: 2, human_errors: 1 };
    vi.mocked(getTeamAnalytics).mockResolvedValue({ ...snapshot, summary: categorized,
      teams: [{ ...snapshot.teams[0]!, metrics: categorized, members: [] }] });
    mount();
    const table = await screen.findByRole('table');
    expect(within(table).getByRole('columnheader', { name: 'Platform failures' })).toBeInTheDocument();
    expect(within(table).getByRole('columnheader', { name: 'User errors' })).toBeInTheDocument();
    expect(within(table).queryByRole('columnheader', { name: 'Errors' })).not.toBeInTheDocument();
    const row = (await within(table).findByText('Platform')).closest('tr')!;
    expect(within(row).getByText('2 / 25%')).toBeInTheDocument();
    expect(within(row).getAllByText('1 / 12.5%')).toHaveLength(2);
  });

  it('shows a single dash for shares without runs and omits the total card explanation', async () => {
    const empty = { ...metrics, successful: 0, failed: 0, cancelled: 0, success_rate: null,
      application_errors: 0, human_errors: 0 };
    vi.mocked(getTeamAnalytics).mockResolvedValue({ ...snapshot, summary: empty,
      teams: [{ ...snapshot.teams[0]!, metrics: empty, members: [] }] });
    mount();
    const table = await screen.findByRole('table');
    expect(within(table).queryByText('0 / —')).not.toBeInTheDocument();
    const row = (await within(table).findByText('Platform')).closest('tr')!;
    const cells = within(row).getAllByRole('cell');
    expect([2, 6, 7, 9].map(index => cells[index]!.textContent)).toEqual(['—', '—', '—', '—']);
    expect(screen.queryByText('All finished runs in the period, including failures and cancellations')).not.toBeInTheDocument();
  });

  it.each([undefined, 0])('does not turn missing or inconsistent coverage totals into five of zero (%s)', async total => {
    const partial = { ...metrics, ai_timing_coverage: 5, human_wait_timing_coverage: 5,
      ai_node_count: total as unknown as number, human_gate_count: total as unknown as number };
    vi.mocked(getTeamAnalytics).mockResolvedValue({ ...snapshot, teams: [{ ...snapshot.teams[0]!,
      members: [{ ...snapshot.teams[0]!.members[0]!, metrics: partial }] }] });
    const user = userEvent.setup();
    mount();
    await user.click(await screen.findByRole('button', { name: 'Anna' }));
    const drawer = screen.getByRole('dialog');
    expect(within(drawer).getAllByText('Timing coverage is unavailable')).toHaveLength(2);
    expect(within(drawer).queryByText(/5 of 0/)).not.toBeInTheDocument();
  });

  it('shows timing averages and marks a participant run with incomplete AI timing', async () => {
    const user = userEvent.setup();
    mount();
    await user.click(await screen.findByRole('button', { name: 'Anna' }));
    const drawer = screen.getByRole('dialog');
    expect(within(drawer).getByText('Average AI node execution time')).toBeInTheDocument();
    expect(within(drawer).getByText('Average user wait time')).toBeInTheDocument();
    expect(within(drawer).getByText('Calculated for 4 of 6 AI node executions')).toBeInTheDocument();
    expect(within(drawer).getByRole('columnheader', { name: 'Total AI node execution time' })).toBeInTheDocument();
    expect(within(drawer).getByRole('columnheader', { name: 'User wait' })).toBeInTheDocument();
    expect(within(drawer).getByText('≥ 00:03:00')).toBeInTheDocument();
    expect(within(drawer).getByText('00:02:00')).toBeInTheDocument();
    expect(within(drawer).getByRole('columnheader', { name: 'AI node: average time' })).toBeInTheDocument();
    expect(within(drawer).getByText('00:01:30')).toBeInTheDocument();
    expect(within(drawer).getByRole('columnheader', { name: 'rework/takeover' })).toBeInTheDocument();
    expect(within(drawer).getByText('2 / 1')).toBeInTheDocument();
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
