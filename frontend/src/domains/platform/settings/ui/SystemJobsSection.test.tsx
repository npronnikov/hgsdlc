import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { beforeEach, expect, it, vi } from 'vitest';
import { getRuntimeSettings, getSchedulerHistory, getServerStateWorkers, getSystemJobSchedules } from '../api';
import { SystemJobsSection } from './SystemJobsSection';

vi.mock('../api', () => ({
  getSystemJobSchedules: vi.fn(),
  getServerStateWorkers: vi.fn(),
  getSchedulerHistory: vi.fn(),
  getSchedulerDeliveries: vi.fn(),
  getRuntimeSettings: vi.fn(),
}));

beforeEach(() => {
  vi.clearAllMocks();
  vi.mocked(getServerStateWorkers).mockResolvedValue({ selection_required: true, workers: [] });
  vi.mocked(getSystemJobSchedules).mockResolvedValue({ local: [], worker: null });
  vi.mocked(getSchedulerHistory).mockResolvedValue({ offset: 0, limit: 25, enabled: true, hasMore: false, entries: [] });
});

it('renders all five groups and a shared deployment setting in task details', async () => {
  render(<MemoryRouter><SystemJobsSection /></MemoryRouter>);
  for (const group of ['Run execution', 'Benchmarks', 'Platform services', 'Worker operation', 'Data maintenance']) {
    expect(screen.getByRole('region', { name: group })).toBeInTheDocument();
  }
  expect(screen.queryByText('HGSDLC_SCHEDULER_JOBS')).not.toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: 'Benchmark case evaluation' }));
  const detail = await screen.findByRole('dialog', { name: 'Benchmark case evaluation' });
  expect(within(detail).getByText('BENCHMARK_JUDGE_INTERVAL_MS')).toBeInTheDocument();
  expect(within(detail).getByText('benchmark.judge-interval-ms')).toBeInTheDocument();
  expect(within(detail).getByText('Shared with Benchmark reports')).toBeInTheDocument();
  expect(within(detail).queryByRole('button', { name: 'Save' })).not.toBeInTheDocument();
  expect(getSchedulerHistory).not.toHaveBeenCalled();
  expect(getRuntimeSettings).not.toHaveBeenCalled();
});

it('shows UI controls as navigation only, and does not present local execution history', async () => {
  render(<MemoryRouter initialEntries={['/settings?section=background-jobs&job=workspace-cleanup-queue&source=project']}><SystemJobsSection /></MemoryRouter>);
  const detail = await screen.findByRole('dialog', { name: 'Workspace deletion queue' });
  expect(within(detail).queryByText('runtime.workspace_cleanup_cron')).not.toBeInTheDocument();
  expect(within(detail).queryByRole('link', { name: 'Open data maintenance' })).not.toBeInTheDocument();
  expect(within(detail).getByText(/The local timer exposes its schedule only/)).toBeInTheDocument();
  expect(within(detail).queryByRole('button', { name: 'Scheduler history' })).not.toBeInTheDocument();
  expect(getSchedulerHistory).not.toHaveBeenCalled();
});

it('links the global retention job to maintenance and exposes history', async () => {
  render(<MemoryRouter initialEntries={['/settings?section=background-jobs&job=run-retention-purge&source=project']}><SystemJobsSection /></MemoryRouter>);
  const detail = await screen.findByRole('dialog', { name: 'Run retention purge' });
  expect(within(detail).getByText('runtime.workspace_cleanup_cron')).toBeInTheDocument();
  expect(within(detail).getAllByRole('link', { name: 'Open data maintenance' })[0]).toHaveAttribute('href', '/settings?section=cleanup-metrics&source=project&focus=workspace');
  expect(within(detail).getByRole('button', { name: 'Scheduler history' })).toBeInTheDocument();
});

it('shows the common cleanup schedule and links to both retention policies', async () => {
  vi.mocked(getRuntimeSettings).mockResolvedValue({
    server_metric_retention_days: 19, scheduler_history_retention_days: 11,
  });
  render(<MemoryRouter initialEntries={['/settings?section=background-jobs&job=system-data-prune&source=project']}><SystemJobsSection /></MemoryRouter>);
  const detail = await screen.findByRole('dialog', { name: 'System data cleanup' });
  expect(within(detail).getByText(/0 0 4 \* \* \*/)).toBeInTheDocument();
  expect(within(detail).getByText('auth.session-ttl-seconds')).toBeInTheDocument();
  expect(within(detail).getByText('runtime.server_metric_retention_days')).toBeInTheDocument();
  expect(within(detail).getByText('runtime.scheduler_history_retention_days')).toBeInTheDocument();
  expect(await within(detail).findByText('19 · days')).toBeInTheDocument();
  expect(within(detail).getByText('11 · days')).toBeInTheDocument();
  expect(within(detail).getAllByText('Current value')).toHaveLength(2);
  expect(within(detail).getAllByText('7 · days')).toHaveLength(2);
  expect(getRuntimeSettings).toHaveBeenCalledTimes(1);
  expect(within(detail).getByText('Command receipt retention')).toBeInTheDocument();
  expect(within(detail).getByText(/24–48 hours/)).toBeInTheDocument();
  expect(within(detail).queryByText('HGSDLC_SCHEDULER_HISTORY_PRUNE_INTERVAL')).not.toBeInTheDocument();
  expect(within(detail).getAllByRole('link', { name: 'Open data maintenance' }).map((link) => link.getAttribute('href'))).toEqual([
    '/settings?section=cleanup-metrics&source=project&focus=metrics',
    '/settings?section=cleanup-metrics&source=project&focus=history',
  ]);
  expect(within(detail).getByRole('button', { name: 'Scheduler history' })).toBeInTheDocument();
});

it('shows exact internal DB key and filters by settings source and text', async () => {
  render(<MemoryRouter><SystemJobsSection /></MemoryRouter>);
  fireEvent.mouseDown(screen.getByRole('combobox', { name: 'Configuration' }));
  fireEvent.click(await screen.findByText('Internal database setting', { selector: '.ant-select-item-option-content' }));
  expect(screen.getByRole('button', { name: 'Worker heartbeat' })).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Workspace deletion queue' })).not.toBeInTheDocument();
  fireEvent.change(screen.getByRole('textbox', { name: 'Search jobs' }), { target: { value: 'heartbeat' } });
  expect(screen.queryByRole('button', { name: 'Worker queue' })).not.toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: 'Worker heartbeat' }));
  const detail = await screen.findByRole('dialog', { name: 'Worker heartbeat' });
  expect(within(detail).getByText('runtime.worker.heartbeat-interval')).toBeInTheDocument();
  expect(within(detail).queryByRole('link', { name: 'Open data maintenance' })).not.toBeInTheDocument();
});

it.each(['', '&view=history'])('opens retired jobs in history without an active registration (%s)', async (view) => {
  vi.mocked(getSchedulerHistory).mockResolvedValueOnce({
    offset: 0, limit: 25, enabled: true, hasMore: false, entries: [{
      task: { jobName: 'worker-metric-prune', instanceId: 'global', invocationId: 'retired-invocation',
        scheduledFor: '2026-12-19T04:00:00Z' },
      target: { kind: 'GLOBAL', workerId: null, incarnationId: null },
      state: 'DEFERRED', attemptGeneration: 1, startedAt: null, lastHeartbeatAt: null, leaseExpiresAt: null,
      finishedAt: '2026-12-20T04:00:00Z', advancedAt: '2026-12-20T04:00:00Z',
      result: { state: 'DEFERRED', code: 'JOB_RETIRED', summary: { processed: 0, created: 0, skipped: 0, failed: 0 } },
    }],
  });
  render(<MemoryRouter initialEntries={['/settings?section=background-jobs&job=worker-metric-prune' + view]}><SystemJobsSection /></MemoryRouter>);
  await waitFor(() => expect(getSchedulerHistory).toHaveBeenLastCalledWith({
    offset: 0, limit: 25, jobName: 'worker-metric-prune',
  }, expect.any(AbortSignal)));
  expect(getSystemJobSchedules).not.toHaveBeenCalled();
  const history = screen.getByRole('region', { name: 'Scheduler history' });
  const retiredRow = await within(history).findByRole('row', { name: /Expired metric cleanup/ });
  expect(retiredRow).toHaveTextContent('JOB_RETIRED');
  expect(retiredRow).toHaveTextContent('Deferred');
  fireEvent.mouseDown(within(history).getByRole('combobox', { name: 'Job' }));
  fireEvent.click(await screen.findByText('Expired command receipt cleanup', { selector: '.ant-select-item-option-content' }));
  await waitFor(() => expect(getSchedulerHistory).toHaveBeenLastCalledWith({
    offset: 0, limit: 25, jobName: 'idempotency-prune',
  }, expect.any(AbortSignal)));
});

it('preserves unknown job IDs from the server and handles an unobserved deep link', async () => {
  vi.mocked(getSystemJobSchedules).mockResolvedValue({ worker: null, local: [{ name: 'new-local-timer', timing: null }] });
  render(<MemoryRouter initialEntries={['/settings?section=background-jobs&job=unknown']}><SystemJobsSection /></MemoryRouter>);
  expect(await screen.findByText('Job unknown could not be found in the catalog or observed schedules.')).toBeInTheDocument();
  const row = await screen.findByRole('row', { name: /new-local-timer/ });
  expect(row).toHaveTextContent('Schedule unavailable');
  expect(row).toHaveTextContent('Current process');
});
