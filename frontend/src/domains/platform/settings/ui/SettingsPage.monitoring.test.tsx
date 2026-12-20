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
  getWorkspaceCleanupStatus: vi.fn().mockResolvedValue(null),
  getAcpStatus: vi.fn().mockResolvedValue(null),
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
  it('shows the common catalog without probing all workers, then selects the requested worker', async () => {
    workerApi.getSystemJobSchedules.mockImplementation(async (workerId?: string) => ({
      local: [],
      worker: workerId ? {
        workerId,
        incarnationId: workerId === 'worker-a' ? 'generation-a' : 'generation-b',
        value: [{
          name: 'worker-run-queue',
          timing: { intervalMillis: workerId === 'worker-a' ? 30_000 : 75_000, fixedRate: false },
        }],
      } : null,
    }));
    render(<MemoryRouter initialEntries={['/settings?section=background-jobs']}><SettingsPage /><RouteProbe /></MemoryRouter>);

    await waitFor(() => expect(workerApi.getSystemJobSchedules).toHaveBeenLastCalledWith(undefined, expect.any(AbortSignal)));
    expect(await screen.findByText('workspace-cleanup-queue')).toBeInTheDocument();
    expect(screen.getByText('server-metric-sample')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Save' })).not.toBeInTheDocument();

    fireEvent.mouseDown(screen.getByRole('combobox', { name: 'Target' }));
    fireEvent.click(await screen.findByText('worker-a', { selector: '.ant-select-item-option-content' }));
    expect(await screen.findByText('30 s after completion')).toBeInTheDocument();
    expect(screen.getByTestId('settings-search')).toHaveTextContent('worker=worker-a');
    expect(screen.queryByText('benchmark-report')).not.toBeInTheDocument();

    fireEvent.mouseDown(screen.getByRole('combobox', { name: 'Target' }));
    fireEvent.click(await screen.findByText('worker-b', { selector: '.ant-select-item-option-content' }));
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
    expect(screen.getByRole('tab', { name: 'Background jobs' })).toBeInTheDocument();
    expect(screen.getByRole('tab', { name: 'Historical file cleanup log' })).toBeInTheDocument();
    expect(screen.queryByRole('tab', { name: 'Application logs' })).not.toBeInTheDocument();
    expect(screen.queryByTestId('monitoring-panel')).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole('tab', { name: 'Metrics' }));
    expect(screen.getByTestId('monitoring-panel')).toHaveTextContent('memory');
    expect(screen.getByRole('region', { name: 'worker-a' })).not.toHaveTextContent('/worker/a');

    fireEvent.click(screen.getByRole('tab', { name: 'Historical file cleanup log' }));
    expect(screen.getByTestId('monitoring-panel')).toHaveTextContent('cleanup');
  });

  it('keeps worker jobs and history scoped to the selected worker, including offline', async () => {
    workerApi.getServerStateWorkers.mockResolvedValueOnce({ selection_required: true, workers: [
      { worker_id: 'worker-a', incarnation_id: 'generation-a', online: true },
      { worker_id: 'worker-b', incarnation_id: 'generation-b', online: false },
    ] });
    workerApi.getSystemJobSchedules.mockImplementation(async (workerId?: string) => ({
      local: [], worker: workerId ? { workerId, incarnationId: 'generation-a',
        value: [{ name: 'worker-heartbeat', timing: { intervalMillis: 60_000, fixedRate: false } }] } : null,
    }));
    workerApi.getSchedulerHistory.mockResolvedValue({ enabled: true, offset: 0, limit: 25, hasMore: false, entries: [] });
    auth.user = { roles: ['TEAM_MEMBER'], permissions: { settings_edit: false } };
    render(<MemoryRouter initialEntries={['/settings?section=workers']}><SettingsPage /></MemoryRouter>);
    fireEvent.click(await screen.findByRole('tab', { name: 'Background jobs' }));
    expect(await screen.findByText('60 s after completion')).toBeInTheDocument();
    expect(screen.queryByRole('combobox', { name: 'Target' })).not.toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Open full background jobs catalog' })).toHaveAttribute('href', '/settings?section=background-jobs&worker=worker-a');
    fireEvent.click(screen.getByRole('tab', { name: 'Scheduler history' }));
    await waitFor(() => expect(workerApi.getSchedulerHistory).toHaveBeenLastCalledWith({ offset: 0, limit: 25, workerId: 'worker-a' }, expect.any(AbortSignal)));
    fireEvent.click(screen.getByRole('button', { name: 'worker-b' }));
    await waitFor(() => expect(workerApi.getSchedulerHistory).toHaveBeenLastCalledWith({ offset: 0, limit: 25, workerId: 'worker-b' }, expect.any(AbortSignal)));
    fireEvent.click(screen.getByRole('tab', { name: 'Tasks' }));
    expect(await screen.findByText('The worker schedule is unavailable.')).toBeInTheDocument();
    expect(screen.queryByText('60 s after completion')).not.toBeInTheDocument();
    expect(workerApi.getSystemJobSchedules).toHaveBeenLastCalledWith(undefined, expect.any(AbortSignal));
  });

  it('stops overview probes while the worker cleanup log is open', async () => {
    auth.user = { roles: ['FLOW_CONFIGURATOR'], permissions: { settings_edit: true } };
    workerApi.getWorkspaceCleanupStatus.mockClear();
    workerApi.getAcpStatus.mockClear();
    render(<MemoryRouter initialEntries={['/settings?section=workers']}><SettingsPage /></MemoryRouter>);
    await waitFor(() => expect(workerApi.getWorkspaceCleanupStatus).toHaveBeenCalledWith('worker-a', expect.any(AbortSignal)));
    await waitFor(() => expect(workerApi.getAcpStatus).toHaveBeenCalledWith('worker-a', expect.any(AbortSignal)));
    const diskSignal = workerApi.getWorkspaceCleanupStatus.mock.calls.at(-1)?.[1] as AbortSignal;
    const acpSignal = workerApi.getAcpStatus.mock.calls.at(-1)?.[1] as AbortSignal;

    fireEvent.click(screen.getByRole('tab', { name: 'Historical file cleanup log' }));
    await waitFor(() => expect(diskSignal.aborted && acpSignal.aborted).toBe(true));
    workerApi.getWorkspaceCleanupStatus.mockClear();
    workerApi.getAcpStatus.mockClear();
    fireEvent.click(screen.getByRole('button', { name: 'worker-b' }));
    expect(workerApi.getWorkspaceCleanupStatus).not.toHaveBeenCalled();
    expect(workerApi.getAcpStatus).not.toHaveBeenCalled();

    fireEvent.click(screen.getByRole('tab', { name: 'Overview' }));
    await waitFor(() => expect(workerApi.getWorkspaceCleanupStatus).toHaveBeenCalledWith('worker-b', expect.any(AbortSignal)));
  });

  it('shows the server log only to platform operators', async () => {
    auth.user = { roles: ['FLOW_CONFIGURATOR'], permissions: { settings_edit: true } };
    render(<MemoryRouter><SettingsPage /></MemoryRouter>);

    fireEvent.click(screen.getByRole('button', { name: 'Workers' }));
    fireEvent.click(await screen.findByRole('tab', { name: 'Application logs' }));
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
    const failedExecution = {
      ...execution,
      task: { ...execution.task, instanceId: 'worker:worker-b', invocationId: 'invocation-b' },
      target: { kind: 'WORKER', workerId: 'worker-b', incarnationId: 'generation-b' },
      state: 'FAILED',
      result: { state: 'FAILED', code: 'PR_POLL_FAILED', summary: { processed: 1, created: 0, skipped: 0, failed: 1 } },
    };
    const acceptedFailedDelivery = { ...delivery, id: 'delivery-b', invocationId: 'invocation-b', target: failedExecution.target };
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
        lastExecution: failedExecution, latestDelivery: acceptedFailedDelivery,
      }] },
    }));
    workerApi.getSchedulerHistory.mockImplementation(async (filter) => ({
      enabled: true, offset: filter.offset, limit: 25, hasMore: filter.offset === 0,
      entries: [filter.workerId === 'worker-b' ? failedExecution : execution],
    }));
    workerApi.getSchedulerDeliveries.mockResolvedValue({ enabled: true, offset: 0, limit: 25, hasMore: false, entries: [delivery] });
    render(<MemoryRouter initialEntries={['/settings?section=background-jobs']}><SettingsPage /></MemoryRouter>);
    expect(await screen.findByText('Scheduler · Control Plane')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Run pull requests' }));
    const details = await screen.findByRole('dialog');
    expect(await within(details).findByText('Succeeded')).toBeInTheDocument();
    expect(within(details).getByText('Failed')).toBeInTheDocument();
    expect(within(details).getByText('PR_POLL_FAILED')).toBeInTheDocument();
    expect(within(details).getAllByText('Accepted')).toHaveLength(2);
    expect(within(details).getAllByText('HTTP 202')).toHaveLength(2);
    fireEvent.click(within(details).getAllByRole('button', { name: 'Scheduler history' })[1]!);
    const history = await screen.findByRole('region', { name: 'Scheduler history' });
    await waitFor(() => expect(workerApi.getSchedulerHistory).toHaveBeenLastCalledWith({ offset: 0, limit: 25, jobName: 'pr-queue', workerId: 'worker-b' }, expect.any(AbortSignal)));
    expect(await within(history).findByText('Failed')).toBeInTheDocument();
    expect(within(history).getByText('PR_POLL_FAILED')).toBeInTheDocument();
    fireEvent.click(within(history).getByRole('button', { name: 'Next' }));
    await waitFor(() => expect(workerApi.getSchedulerHistory).toHaveBeenLastCalledWith({ offset: 25, limit: 25, jobName: 'pr-queue', workerId: 'worker-b' }, expect.any(AbortSignal)));
    fireEvent.mouseDown(within(history).getByRole('combobox', { name: 'Target' }));
    fireEvent.click(await screen.findByText('worker-a', { selector: '.ant-select-item-option-content' }));
    await waitFor(() => expect(workerApi.getSchedulerHistory).toHaveBeenLastCalledWith({ offset: 0, limit: 25, jobName: 'pr-queue', workerId: 'worker-a' }, expect.any(AbortSignal)));
    expect(await within(history).findByText('Succeeded')).toBeInTheDocument();
    expect(within(history).getByText('7')).toBeInTheDocument();
    fireEvent.click(await within(history).findByRole('button', { name: 'View attempts' }));
    const drawer = await screen.findByRole('dialog');
    expect(await within(drawer).findByText('HTTP 202')).toBeInTheDocument();
    expect(within(drawer).getByText('Accepted')).toBeInTheDocument();
    expect(workerApi.getSchedulerDeliveries).toHaveBeenCalledWith('invocation-a', 0, 25, expect.any(AbortSignal));
  });

  it('shows global system data cleanup in the common catalog and serves the maintenance route', async () => {
    workerApi.getSystemJobSchedules.mockImplementation(async (workerId?: string) => ({
      local: [],
      worker: workerId ? { workerId, incarnationId: 'generation-a', value: [] } : null,
      scheduler: { running: true, databaseAvailable: true, entries: [{
        jobName: 'system-data-prune', instanceId: 'global', targetKind: 'GLOBAL', workerId: null,
        incarnationId: null, timing: { cron: '0 0 4 * * *', zone: 'UTC' }, status: 'SCHEDULED',
        nextExecution: '2026-12-20T04:00:00Z', overdueMillis: 0,
      }] },
    }));
    workerApi.getSchedulerHistory.mockResolvedValue({ enabled: true, offset: 0, limit: 25, hasMore: false, entries: [] });
    render(<MemoryRouter initialEntries={['/settings?section=background-jobs']}><SettingsPage /></MemoryRouter>);
    const row = await screen.findByRole('row', { name: /System data cleanup/ });
    expect(row).toHaveTextContent('system-data-prune');
    expect(row).toHaveTextContent('Daily at 04:00 (UTC)');
    for (const id of ['idempotency-prune', 'worker-metric-prune', 'scheduler-history-prune']) {
      expect(screen.queryByText(id)).not.toBeInTheDocument();
    }
    fireEvent.click(screen.getByRole('button', { name: 'Data Maintenance' }));
    expect(screen.getByTestId('monitoring-panel')).toHaveTextContent('settings');
    expect(screen.queryByText('system-data-prune')).not.toBeInTheDocument();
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
