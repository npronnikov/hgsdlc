import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter, useLocation, useNavigate } from 'react-router-dom';
import { describe, expect, it, vi } from 'vitest';
import { SettingsPage } from './SettingsPage';

const auth = vi.hoisted(() => ({
  user: { roles: ['TEAM_MEMBER'], permissions: { settings_edit: false } },
}));

const workerApi = vi.hoisted(() => ({
  getServerStateWorkers: vi.fn().mockResolvedValue({
    selection_required: true,
    workers: [
      { worker_id: 'worker-a', incarnation_id: 'generation-a', online: true, state: 'READY', workspace_root: '/worker/a',
        schedule_leader: true },
      { worker_id: 'worker-b', incarnation_id: 'generation-b', online: true, state: 'READY', workspace_root: '/worker/b' },
    ],
  }),
  getSystemJobSchedules: vi.fn(),
  getSchedulerHistory: vi.fn(),
  getSchedulerDeliveries: vi.fn(),
  shutdownWorker: vi.fn().mockResolvedValue(undefined),
  confirmWorkerRecovery: vi.fn().mockResolvedValue(undefined),
}));

vi.mock('../api', async () => ({
  ...await vi.importActual<typeof import('../api')>('../api'),
  ...workerApi,
}));

vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  return {
    ...actual,
    useAuth: () => ({ user: auth.user }),
    useThemeMode: () => ({ isDark: false }),
  };
});

vi.mock('../hooks', () => ({
  useSettings: () => ({
    loading: false,
    saving: false,
    initialValues: null,
    scmProviderOptions: [],
    scmProviderConfigs: [],
    setFormInstance: vi.fn(),
    editingProvider: null,
    providerModalOpen: false,
    repairModalOpen: false,
    deleteProviderUsage: { projects: [], catalog: false },
  }),
}));

vi.mock('./ServerStateSection', () => ({
  ServerStateSection: ({ mode }: { mode: string }) => <div data-testid="monitoring-panel">{mode}</div>,
}));

vi.mock('./AppLogsSection', () => ({
  AppLogsSection: () => <div data-testid="app-log-panel">server log</div>,
}));

function RouteProbe(): JSX.Element {
  const { search } = useLocation();
  const navigate = useNavigate();
  return (
    <>
      <output data-testid="settings-search">{search}</output>
      <button type="button" onClick={() => navigate(-1)}>Back</button>
      <button type="button" onClick={() => navigate(1)}>Forward</button>
    </>
  );
}

describe('SettingsPage workers', () => {
  it('shows the active background intervals for each worker tab', async () => {
    workerApi.getSystemJobSchedules.mockImplementation(async (workerId?: string) => ({
      local: [],
      worker: workerId ? {
        workerId,
        incarnationId: workerId === 'worker-a' ? 'generation-a' : 'generation-b',
        value: [{
          name: 'run-schedule-dispatch',
          timing: { intervalMillis: workerId === 'worker-a' ? 30_000 : 75_000, fixedRate: false },
        }],
      } : null,
    }));
    render(<MemoryRouter initialEntries={['/settings?section=background-jobs']}><SettingsPage /></MemoryRouter>);

    expect(await screen.findByText('30 s after completion')).toBeInTheDocument();
    expect(screen.getByRole('row', { name: /Scheduled Run dispatch/ })).toHaveTextContent('Leader');
    expect(screen.getByRole('tab', { name: 'worker-a' })).toHaveAttribute('aria-selected', 'true');
    expect(screen.queryByText('workspace-cleanup-queue')).not.toBeInTheDocument();
    expect(screen.queryByText('server-metric-sample')).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Save' })).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole('tab', { name: 'worker-b' }));
    expect(await screen.findByText('75 s after completion')).toBeInTheDocument();
    expect(screen.queryByText('30 s after completion')).not.toBeInTheDocument();
  });

  it('uses the URL for the settings section and keeps the selected worker and detail tab local', async () => {
    auth.user = { roles: ['TEAM_MEMBER'], permissions: { settings_edit: false } };
    render(
      <MemoryRouter initialEntries={['/settings?section=git&source=project']}>
        <SettingsPage />
        <RouteProbe />
      </MemoryRouter>,
    );

    const search = screen.getByTestId('settings-search');
    expect(screen.getByRole('heading', { name: 'Git Settings' })).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Catalog Settings' }));
    expect(search.textContent).toBe('?section=catalog&source=project');
    fireEvent.click(screen.getByRole('button', { name: 'Execution' }));
    expect(search.textContent).toBe('?section=execution&source=project');
    fireEvent.click(screen.getByRole('button', { name: 'Workers' }));
    expect(search.textContent).toBe('?section=workers&source=project');

    fireEvent.click(await screen.findByRole('tab', { name: 'Metrics' }));
    fireEvent.click(screen.getByRole('button', { name: 'worker-b' }));
    expect(screen.getByRole('tab', { name: 'Metrics' })).toHaveAttribute('aria-selected', 'true');
    expect(search.textContent).toBe('?section=workers&source=project');

    fireEvent.click(screen.getByRole('button', { name: 'Back' }));
    expect(screen.getByRole('heading', { name: 'Execution' })).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Forward' }));
    expect(await screen.findByRole('tab', { name: 'Overview' })).toHaveAttribute('aria-selected', 'true');
  });

  it('shows read-only worker details to team members and loads the selected panel', async () => {
    auth.user = { roles: ['TEAM_MEMBER'], permissions: { settings_edit: false } };
    render(<MemoryRouter><SettingsPage /></MemoryRouter>);

    fireEvent.click(screen.getByRole('button', { name: 'Workers' }));
    const workerA = await screen.findByRole('button', { name: 'worker-a' });
    expect(screen.getByRole('columnheader', { name: 'Schedule leader' })).toBeInTheDocument();
    expect(screen.getByRole('row', { name: /worker-a/ })).toHaveTextContent('Yes');
    expect(screen.getByRole('row', { name: /worker-b/ })).toHaveTextContent('No');
    expect(workerA).toHaveAttribute('aria-pressed', 'true');
    expect(screen.getByRole('region', { name: 'worker-a' })).toHaveTextContent('/worker/a');
    expect(screen.queryByRole('button', { name: 'Stop worker' })).not.toBeInTheDocument();
    expect(screen.getByRole('tab', { name: 'Overview' })).toHaveAttribute('aria-selected', 'true');
    expect(screen.getByRole('tab', { name: 'Metrics' })).toBeInTheDocument();
    expect(screen.getByRole('tab', { name: 'Cleanup' })).toBeInTheDocument();
    expect(screen.queryByRole('tab', { name: 'Log' })).not.toBeInTheDocument();
    expect(screen.queryByTestId('monitoring-panel')).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole('tab', { name: 'Metrics' }));
    expect(screen.getByTestId('monitoring-panel')).toHaveTextContent('memory');
    expect(screen.getByRole('region', { name: 'worker-a' })).not.toHaveTextContent('/worker/a');

    fireEvent.click(screen.getByRole('tab', { name: 'Cleanup' }));
    expect(screen.getByTestId('monitoring-panel')).toHaveTextContent('cleanup');
  });

  it('shows the server log only to platform operators', async () => {
    auth.user = { roles: ['FLOW_CONFIGURATOR'], permissions: { settings_edit: true } };
    render(<MemoryRouter><SettingsPage /></MemoryRouter>);

    fireEvent.click(screen.getByRole('button', { name: 'Workers' }));
    fireEvent.click(await screen.findByRole('tab', { name: 'Log' }));
    expect(screen.getByTestId('app-log-panel')).toBeInTheDocument();
  });

  it('opens past recovery confirmations in the selected worker’s history', async () => {
    auth.user = { roles: ['FLOW_CONFIGURATOR'], permissions: { settings_edit: true } };
    workerApi.getServerStateWorkers.mockResolvedValueOnce({ selection_required: true, workers: [{
      worker_id: 'worker-a', incarnation_id: 'generation-a', online: true, state: 'READY',
      recovery_confirmations: [{
        predecessor_incarnation_id: 'previous-instance', volume_id: 'volume-a', comment: 'Verified exit',
        actor_name: 'operator', confirmed_at: '2026-12-13T00:07:21Z',
      }],
    }, { worker_id: 'worker-b', incarnation_id: 'generation-b', online: true, state: 'READY' }] });
    render(<MemoryRouter><SettingsPage /></MemoryRouter>);

    fireEvent.click(screen.getByRole('button', { name: 'Workers' }));
    const historyTab = await screen.findByRole('tab', { name: 'Recovery history' });
    expect(screen.queryByText('Verified exit')).not.toBeInTheDocument();
    fireEvent.click(historyTab);
    const history = screen.getByRole('tabpanel', { name: 'Recovery history' });
    expect(within(history).getByText('Shutdown confirmed by')).toBeInTheDocument();
    expect(within(history).getByText('operator')).toBeInTheDocument();
    expect(within(history).getByText('previous-instance')).toBeInTheDocument();
    expect(within(history).getByText('Verified exit')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('row', { name: /worker-b/ }));
    expect(historyTab).toHaveAttribute('aria-selected', 'true');
    expect(screen.getByRole('tabpanel', { name: 'Recovery history' })).toHaveTextContent('No recovery confirmations yet.');
    expect(screen.getByRole('button', { name: 'worker-b' })).toHaveAttribute('aria-pressed', 'true');
  });

  it('confirms the selected worker incarnation before requesting shutdown', async () => {
    auth.user = { roles: ['FLOW_CONFIGURATOR'], permissions: { settings_edit: true } };
    render(<MemoryRouter><SettingsPage /></MemoryRouter>);

    fireEvent.click(screen.getByRole('button', { name: 'Workers' }));
    fireEvent.click(await screen.findByRole('button', { name: 'worker-b' }));
    expect(screen.getByRole('region', { name: 'worker-b' })).toHaveTextContent('/worker/b');
    fireEvent.click(screen.getByRole('button', { name: 'Stop worker' }));
    expect(await screen.findByRole('dialog')).toHaveTextContent('worker-b');
    expect(workerApi.shutdownWorker).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole('button', { name: 'Confirm stop' }));
    expect(workerApi.shutdownWorker).toHaveBeenCalledWith('worker-b', 'generation-b');
  });

  it('requires a comment for the selected predecessor while the worker is starting', async () => {
    auth.user = { roles: ['FLOW_CONFIGURATOR'], permissions: { settings_edit: true } };
    workerApi.getServerStateWorkers.mockResolvedValueOnce({ selection_required: true, workers: [{
      worker_id: 'worker-a', incarnation_id: 'generation-a', online: false, state: 'STARTING',
      recovery_problem: {
        code: 'WAITING_FOR_PREVIOUS_WRITERS', volume_id: 'volume-a', predecessors: ['old-a'],
        confirmable_predecessors: ['old-a'],
      },
    }] });
    render(<MemoryRouter><SettingsPage /></MemoryRouter>);
    fireEvent.click(screen.getByRole('button', { name: 'Workers' }));
    const row = await screen.findByRole('row', { name: /worker-a/ });
    expect(row).toHaveTextContent('Starting');
    expect(row).toHaveTextContent('Waiting for shutdown confirmation');
    const alert = within(screen.getByRole('region', { name: 'worker-a' })).getByRole('alert');
    fireEvent.click(within(alert).getByRole('button', { name: 'Confirm previous worker stopped' }));
    const dialog = within(await screen.findByRole('dialog'));
    expect(dialog.getByText('worker-a · volume-a')).toBeInTheDocument();
    expect(dialog.getByRole('button', { name: 'Confirm shutdown' })).toBeDisabled();
    fireEvent.change(dialog.getByRole('textbox', { name: 'Comment' }), { target: { value: ' Verified exit ' } });
    fireEvent.click(dialog.getByRole('button', { name: 'Confirm shutdown' }));
    expect(workerApi.confirmWorkerRecovery).toHaveBeenCalledWith('worker-a', 'generation-a', 'old-a', 'Verified exit');
  });

  it('shows embedded Scheduler state, execution history and HTTP delivery outcome independently', async () => {
    const execution = {
      task: { jobName: 'pr-queue', instanceId: 'worker:worker-a', invocationId: 'invocation-a', scheduledFor: '2026-12-18T00:01:00Z' },
      target: { kind: 'WORKER', workerId: 'worker-a', incarnationId: 'generation-a' },
      state: 'SUCCEEDED', startedAt: '2026-12-18T00:01:00Z', finishedAt: '2026-12-18T00:01:02Z',
      result: { state: 'SUCCEEDED', code: 'OK', summary: { processed: 7, created: 0, skipped: 0, failed: 0 } },
    };
    const delivery = {
      id: 'delivery-a', invocationId: 'invocation-a', action: 'EXECUTE', target: execution.target,
      sentAt: '2026-12-18T00:01:00Z', responseAt: '2026-12-18T00:01:01Z', outcome: 'ACCEPTED', httpStatus: 202,
    };
    workerApi.getSystemJobSchedules.mockImplementation(async (workerId?: string) => ({
      local: [],
      worker: workerId ? { workerId, incarnationId: 'generation-a', value: [] } : null,
      scheduler: { running: true, databaseAvailable: true, lastSuccessfulReadAt: '2026-12-18T00:01:02Z', entries: [{
        jobName: 'pr-queue', instanceId: 'worker:worker-a', targetKind: 'WORKER', workerId: 'worker-a', incarnationId: 'generation-a',
        timing: { intervalMillis: 30_000, fixedRate: false }, status: 'SCHEDULED', nextExecution: '2026-12-18T00:01:32Z', overdueMillis: 0,
        lastExecution: execution, latestDelivery: delivery,
      }, {
        jobName: 'pr-queue', instanceId: 'worker:worker-b', targetKind: 'WORKER', workerId: 'worker-b', incarnationId: 'generation-b',
        timing: { intervalMillis: 30_000, fixedRate: false }, status: 'OFFLINE', nextExecution: null, overdueMillis: 0,
      }] },
    }));
    workerApi.getSchedulerHistory.mockImplementation(async (filter) => ({ enabled: true, offset: filter.offset, limit: 25, hasMore: filter.offset === 0, entries: [execution] }));
    workerApi.getSchedulerDeliveries.mockResolvedValue({ enabled: true, offset: 0, limit: 25, hasMore: false, entries: [delivery] });
    render(<MemoryRouter initialEntries={['/settings?section=background-jobs']}><SettingsPage /></MemoryRouter>);
    expect(await screen.findByText('Scheduler · Control Plane')).toBeInTheDocument();
    const history = await screen.findByRole('region', { name: 'Execution history' });
    expect(within(history).getByText('Succeeded')).toBeInTheDocument();
    expect(within(history).getByText('7')).toBeInTheDocument();
    expect(screen.getByText('Accepted')).toBeInTheDocument();
    expect(screen.getByText('HTTP 202')).toBeInTheDocument();
    fireEvent.click(within(history).getByRole('button', { name: 'Next' }));
    await waitFor(() => expect(workerApi.getSchedulerHistory).toHaveBeenLastCalledWith({ offset: 25, limit: 25 }, expect.any(AbortSignal)));
    fireEvent.click(await within(history).findByRole('button', { name: 'View attempts' }));
    const drawer = await screen.findByRole('dialog');
    expect(await within(drawer).findByText('HTTP 202')).toBeInTheDocument();
    expect(within(drawer).getByText('Accepted')).toBeInTheDocument();
    expect(workerApi.getSchedulerDeliveries).toHaveBeenCalledWith('invocation-a', 0, 25, expect.any(AbortSignal));
  });

  it('shows the global command receipt cleanup in cleanup schedules', async () => {
    workerApi.getSystemJobSchedules.mockImplementation(async (workerId?: string) => ({
      local: [],
      worker: workerId ? { workerId, incarnationId: 'generation-a', value: [] } : null,
      scheduler: { running: true, databaseAvailable: true, entries: [{
        jobName: 'idempotency-prune', instanceId: 'global', targetKind: 'GLOBAL', workerId: null,
        incarnationId: null, timing: { cron: '0 0 * * * *', zone: 'UTC' }, status: 'SCHEDULED',
        nextExecution: '2026-12-19T13:00:00Z', overdueMillis: 0,
      }] },
    }));
    workerApi.getSchedulerHistory.mockResolvedValue({ enabled: true, offset: 0, limit: 25, hasMore: false, entries: [] });
    render(<MemoryRouter initialEntries={['/settings?section=cleanup-metrics']}><SettingsPage /></MemoryRouter>);
    expect(await screen.findByRole('row', { name: /Expired command receipt cleanup/ })).toHaveTextContent('idempotency-prune');
  });

  it('hides the legacy worker leader when the directory reports embedded scheduling', async () => {
    workerApi.getServerStateWorkers.mockResolvedValueOnce({ selection_required: true, scheduler_embedded: true, workers: [{
      worker_id: 'worker-a', incarnation_id: 'generation-a', online: true, state: 'READY', schedule_leader: true,
    }] });
    render(<MemoryRouter initialEntries={['/settings?section=workers']}><SettingsPage /></MemoryRouter>);
    await screen.findByRole('button', { name: 'worker-a' });
    expect(screen.queryByRole('columnheader', { name: 'Schedule leader' })).not.toBeInTheDocument();
    expect(within(screen.getByRole('region', { name: 'worker-a' })).queryByText('Schedule leader')).not.toBeInTheDocument();
  });

});
