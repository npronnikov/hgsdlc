import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { beforeEach, expect, it, vi } from 'vitest';
import { getSchedulerHistory, getServerStateWorkers, getSystemJobSchedules } from '../api';
import { SystemJobsSection } from './SystemJobsSection';

vi.mock('../api', () => ({
  getSystemJobSchedules: vi.fn(),
  getServerStateWorkers: vi.fn(),
  getSchedulerHistory: vi.fn(),
  getSchedulerDeliveries: vi.fn(),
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

it('can open history for a known Scheduler job without any registration in the current snapshot', async () => {
  render(<MemoryRouter initialEntries={['/settings?section=background-jobs&job=worker-metric-prune&view=history']}><SystemJobsSection /></MemoryRouter>);
  await waitFor(() => expect(getSchedulerHistory).toHaveBeenLastCalledWith({
    offset: 0, limit: 25, jobName: 'worker-metric-prune',
  }, expect.any(AbortSignal)));
  expect(getSystemJobSchedules).not.toHaveBeenCalled();
});

it('preserves unknown job IDs from the server and handles an unobserved deep link', async () => {
  vi.mocked(getSystemJobSchedules).mockResolvedValue({ worker: null, local: [{ name: 'new-local-timer', timing: null }] });
  render(<MemoryRouter initialEntries={['/settings?section=background-jobs&job=unknown']}><SystemJobsSection /></MemoryRouter>);
  expect(await screen.findByText('Job unknown could not be found in the catalog or observed schedules.')).toBeInTheDocument();
  const row = await screen.findByRole('row', { name: /new-local-timer/ });
  expect(row).toHaveTextContent('Schedule unavailable');
  expect(row).toHaveTextContent('Current process');
});
