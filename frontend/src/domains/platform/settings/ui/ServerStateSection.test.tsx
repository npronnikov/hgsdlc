import { act, fireEvent, render as renderComponent, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import dayjs from 'dayjs';
import type { ReactElement } from 'react';
import { MemoryRouter } from 'react-router-dom';

import { apiRequest, message, TESTIDS, type ApiRequestOptions } from '@shared/index';
import { fetchRuntimeSettings } from '@shared/api/lookups';
import { ServerStateSection } from './ServerStateSection';

vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  return {
    ...actual,
    apiRequest: vi.fn(),
    message: {
      success: vi.fn(),
      warning: vi.fn(),
      error: vi.fn(),
      errorFrom: vi.fn(),
    },
  };
});

// getRuntimeSettings() делегирует к fetchRuntimeSettings из '@shared/api/lookups',
// чей внутренний apiRequest импортирован из './request' напрямую — мокаем сам lookup.
vi.mock('@shared/api/lookups', async () => {
  const actual = await vi.importActual<typeof import('@shared/api/lookups')>('@shared/api/lookups');
  return {
    ...actual,
    fetchRuntimeSettings: vi.fn(),
  };
});

function render(component: ReactElement, path = '/settings?section=cleanup-metrics') {
  return renderComponent(<MemoryRouter initialEntries={[path]}>{component}</MemoryRouter>);
}

const GB = 1024 ** 3;

const metricSamples = {
  samples: [
    { captured_at: '2026-08-20T10:59:00Z', cpu_percent: 10, mem_used_bytes: 1 * GB, mem_total_bytes: 8 * GB },
    { captured_at: '2026-08-20T10:59:20Z', cpu_percent: 25, mem_used_bytes: 2 * GB, mem_total_bytes: 8 * GB },
    { captured_at: '2026-08-20T10:59:40Z', cpu_percent: 40, mem_used_bytes: 4 * GB, mem_total_bytes: 8 * GB },
  ],
};

const cleanupStatus = {
  log: [
    {
      run_id: '0123abcd-0000-4000-8000-000000000001',
      run_status: 'completed',
      worker_id: 'worker-a',
      size_bytes: 2147483648,
      reason: 'age',
      cleaned_at: '2026-08-17T10:15:30Z',
      triggered_by: 'system',
    },
    {
      run_id: '4567efab-0000-4000-8000-000000000002',
      run_status: 'waiting_gate',
      worker_id: 'worker-b',
      size_bytes: 5368709120,
      reason: 'low_space',
      cleaned_at: '2026-08-18T09:00:00Z',
      triggered_by: 'admin',
    },
  ],
  disk: { free_bytes: 1610612736, total_bytes: 34359738368 },
};

// HeaderActionsPortal рендерит Save в фиксированный DOM-контейнер хедера
let headerActionsRoot: HTMLElement;

describe('ServerStateSection', () => {
  beforeEach(() => {
    headerActionsRoot = document.createElement('div');
    headerActionsRoot.id = 'hg-header-actions-root';
    document.body.appendChild(headerActionsRoot);
    vi.mocked(apiRequest).mockReset();
    vi.mocked(fetchRuntimeSettings).mockReset();
    vi.mocked(message.success).mockClear();
    vi.mocked(message.warning).mockClear();
    vi.mocked(message.errorFrom).mockClear();
    vi.mocked(apiRequest).mockImplementation(async (path: string, options?: ApiRequestOptions) => {
      if (path === '/runtime/workspace-cleanup') {
        return cleanupStatus;
      }
      if (path === '/runtime/workspace-cleanup/log') return cleanupStatus.log;
      if (path === '/runtime/workspace-cleanup/queue') return [];
      if (path === '/settings/jobs') return { local: [], scheduler: null, worker: null };
      if (path === '/runtime/server-state/workers') return { selection_required: false, workers: [] };
      if (path.startsWith('/runtime/server-state/metrics')) {
        return metricSamples;
      }
      if (path === '/settings/runtime' && options?.method === 'PUT') {
        return {};
      }
      if (path === '/runs/purge' && options?.method === 'POST') {
        return { candidate_run_count: 2, workspace_directory_count: 2, protected_run_count: 1 };
      }
      throw new Error(`Unexpected API path: ${path}`);
    });
    vi.mocked(fetchRuntimeSettings).mockResolvedValue({
      workspace_retention_days_terminal: 7,
      workspace_cleanup_cron: '0 0 13 * * *',
      server_metric_interval_seconds: 30,
      server_metric_retention_days: 14,
      scheduler_history_retention_days: 21,
      assistant_chat_retention_days: 45,
    });
  });

  afterEach(() => {
    headerActionsRoot.remove();
  });

  it('renders the server load chart in monitoring without settings controls', async () => {
    render(<ServerStateSection mode="memory" readOnly={false} />);

    expect(await screen.findByText('Server load')).toBeInTheDocument();
    expect(await screen.findByTestId(TESTIDS.serverState.chart)).toBeInTheDocument();
    expect(screen.getAllByTestId(TESTIDS.serverState.cpuLine)).toHaveLength(1);
    expect(screen.getAllByTestId(TESTIDS.serverState.ramLine)).toHaveLength(1);
    expect(screen.getByTestId(TESTIDS.serverState.cpuBadge)).toHaveTextContent('CPU40%');
    expect(screen.getByTestId(TESTIDS.serverState.ramBadge)).toHaveTextContent('RAM4.0 GB / 8.0 GB');
    expect(screen.getByTestId(TESTIDS.serverState.windowSize)).toHaveTextContent('60 min');
    expect(screen.getByTestId(TESTIDS.serverState.windowSize)).toHaveTextContent('15 min');
    expect(screen.getByRole('button', { name: 'Next period' })).toBeDisabled();
    expect(screen.queryByText('Data may be outdated')).not.toBeInTheDocument();
    expect(screen.queryByText('Historical workspace cleanup')).not.toBeInTheDocument();
    expect(vi.mocked(apiRequest).mock.calls.some(([path]) => path === '/runtime/workspace-cleanup')).toBe(false);
    expect(screen.queryByRole('button', { name: 'Save' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Delete runs by date' })).not.toBeInTheDocument();
  });

  it('renders global cleanup data for a user who cannot edit settings', async () => {
    render(<ServerStateSection mode="cleanup" readOnly={true} />);

    expect(await screen.findByText('Historical workspace cleanup')).toBeInTheDocument();
    expect(await screen.findByText('Free 1.5 GB of 32.0 GB')).toBeInTheDocument();
    expect(screen.getByRole('columnheader', { name: 'When' })).toBeInTheDocument();
    expect(screen.getByRole('columnheader', { name: 'Run' })).toBeInTheDocument();
    expect(screen.getByRole('columnheader', { name: 'Status' })).toBeInTheDocument();
    expect(screen.getByRole('columnheader', { name: 'Size' })).toBeInTheDocument();
    expect(screen.getByRole('columnheader', { name: 'Reason' })).toBeInTheDocument();
    expect(screen.getByText('0123abcd…')).toBeInTheDocument();
    expect(screen.getByText('4567efab…')).toBeInTheDocument();
    expect(screen.getByText('Completed')).toBeInTheDocument();
    expect(screen.getByText('Waiting Gate')).toBeInTheDocument();
    expect(screen.getByText('2.0 GB')).toBeInTheDocument();
    expect(screen.getByText('5.0 GB')).toBeInTheDocument();
    expect(screen.getByText('Retention period expired')).toBeInTheDocument();
    expect(screen.getByText('Low free disk space')).toBeInTheDocument();
    expect(screen.getByText('Historical file cleanup log')).toBeInTheDocument();
    expect(screen.queryByRole('textbox')).not.toBeInTheDocument();
    expect(screen.queryByTestId(TESTIDS.serverState.chart)).not.toBeInTheDocument();
    expect(vi.mocked(apiRequest).mock.calls.some(([path]) =>
      typeof path === 'string' && path.startsWith('/runtime/server-state/metrics'),
    )).toBe(false);
  });

  it('saves all six data-maintenance fields via PUT /settings/runtime', async () => {
    const user = userEvent.setup();
    render(<ServerStateSection mode="settings" readOnly={false} />);

    await screen.findByText('Run deletion');
    expect(screen.queryByTestId(TESTIDS.serverState.chart)).not.toBeInTheDocument();
    expect(await screen.findByText('Historical file cleanup log')).toBeInTheDocument();
    expect(screen.getAllByRole('columnheader', { name: 'Worker' })).toHaveLength(2);
    expect(await screen.findByText('worker-a')).toBeInTheDocument();
    expect(screen.getByText('worker-b')).toBeInTheDocument();
    expect(vi.mocked(apiRequest).mock.calls.filter(([path]) => path === '/runtime/workspace-cleanup/log')).toHaveLength(1);
    expect(vi.mocked(apiRequest).mock.calls.some(([path]) => path === '/runtime/workspace-cleanup')).toBe(false);
    const inputs = screen.getAllByRole('spinbutton');
    await waitFor(() => {
      expect(inputs).toHaveLength(5);
      expect(inputs[0]).toHaveValue('7');
      expect(inputs[1]).toHaveValue('30');
      expect(inputs[2]).toHaveValue('14');
      expect(inputs[3]).toHaveValue('21');
      expect(inputs[4]).toHaveValue('45');
    });
    const cron = screen.getByRole('textbox', { name: 'Automatic run deletion schedule (cron)' });
    expect(cron).toHaveValue('0 0 13 * * *');
    fireEvent.change(cron, { target: { value: '0 30 3 * * *' } });
    fireEvent.change(inputs[3]!, { target: { value: '12' } });
    fireEvent.change(inputs[4]!, { target: { value: '0' } });
    await user.click(screen.getByRole('button', { name: 'Save' }));

    const putCall = vi.mocked(apiRequest).mock.calls.find(
      ([path, options]) => path === '/settings/runtime' && options?.method === 'PUT',
    );
    expect(putCall).toBeTruthy();
    expect(JSON.parse(String(putCall?.[1]?.body))).toEqual({
      workspace_retention_days_terminal: 7,
      workspace_cleanup_cron: '0 30 3 * * *',
      server_metric_interval_seconds: 30,
      server_metric_retention_days: 14,
      scheduler_history_retention_days: 12,
      assistant_chat_retention_days: 0,
    });
    expect(vi.mocked(fetchRuntimeSettings)).toHaveBeenCalledTimes(1);
  });

  it.each([[6, '7, 30, 90'], [7, '30, 90'], [29, '30, 90'], [30, '90'], [89, '90']])(
    'confirms retention of %s days with affected periods %s', async (days, periods) => {
      vi.mocked(fetchRuntimeSettings).mockResolvedValue({ workspace_retention_days_terminal: 3 });
      const user = userEvent.setup();
      render(<ServerStateSection mode="settings" readOnly={false} />);
      expect(await screen.findByText(/Analytics uses runs over 7, 30 or 90 days/)).toBeInTheDocument();
      const input = screen.getAllByRole('spinbutton')[0]!;
      await waitFor(() => expect(input).toHaveValue('3'));
      fireEvent.change(input, { target: { value: String(days) } });
      await user.click(screen.getByRole('button', { name: 'Save' }));
      const dialog = await screen.findByRole('dialog', { name: 'Insufficient history for analytics' });
      expect(within(dialog).getByText(`Report periods longer than the selected retention (days): ${periods}.`)).toBeInTheDocument();
      await user.click(within(dialog).getByRole('button', { name: 'Cancel' }));
      expect(input).toHaveValue(String(days));
      expect(vi.mocked(apiRequest).mock.calls.some(([path]) => path === '/settings/runtime')).toBe(false);
      await user.click(screen.getByRole('button', { name: 'Save' }));
      await user.click(within(await screen.findByRole('dialog', { name: 'Insufficient history for analytics' })).getByRole('button', { name: 'Save' }));
      await waitFor(() => expect(vi.mocked(apiRequest).mock.calls.some(([path]) => path === '/settings/runtime')).toBe(true));
      const put = vi.mocked(apiRequest).mock.calls.find(([path]) => path === '/settings/runtime');
      expect(JSON.parse(String(put?.[1]?.body)).workspace_retention_days_terminal).toBe(days);
    },
  );

  it('saves 90-day retention without a confirmation', async () => {
    const user = userEvent.setup();
    render(<ServerStateSection mode="settings" readOnly={false} />);
    const input = screen.getAllByRole('spinbutton')[0]!;
    await waitFor(() => expect(input).toHaveValue('7'));
    fireEvent.change(input, { target: { value: '90' } });
    await user.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(vi.mocked(apiRequest).mock.calls.some(([path]) => path === '/settings/runtime')).toBe(true));
    expect(screen.queryByRole('dialog', { name: 'Insufficient history for analytics' })).not.toBeInTheDocument();
  });

  it('shows pending and failed physical deletions for an unavailable owner', async () => {
    vi.mocked(apiRequest).mockImplementation(async (path: string) => {
      if (path === '/runtime/workspace-cleanup/queue') return [{
        worker_id: 'offline-owner', kind: 'RUN', pending: 3, failed: 1, unknown_age: 1,
        oldest_enqueued_at: new Date().toISOString(), errors: ['writer still active'],
      }];
      if (path === '/runtime/workspace-cleanup/log') return cleanupStatus.log;
      if (path === '/settings/jobs') return { local: [], scheduler: null, worker: null };
      throw new Error(`Unexpected API path: ${path}`);
    });
    render(<ServerStateSection mode="settings" readOnly={true} />);
    const row = await screen.findByRole('row', { name: /offline-owner/ });
    expect(within(row).getByText('RUN')).toBeInTheDocument();
    expect(within(row).getByText('3')).toBeInTheDocument();
    expect(within(row).getByText('1')).toBeInTheDocument();
    expect(within(row).getByText('Unknown age: 1')).toBeInTheDocument();
    expect(within(row).getByText('writer still active')).toBeInTheDocument();
  });

  it('focuses the requested maintenance policy and links to the corresponding background job', async () => {
    render(<ServerStateSection mode="settings" readOnly={true} />, '/settings?section=cleanup-metrics&focus=history&source=project');

    const history = document.getElementById('maintenance-history')!;
    await waitFor(() => expect(history).toHaveFocus());
    const link = within(history).getByRole('link', { name: 'Schedule and job status' });
    const url = new URL(link.getAttribute('href')!, 'http://localhost');
    expect(url.searchParams.get('section')).toBe('background-jobs');
    expect(url.searchParams.get('job')).toBe('system-data-prune');
    expect(url.searchParams.get('source')).toBe('project');
    expect(url.searchParams.has('focus')).toBe(false);
    const metrics = document.getElementById('maintenance-metrics')!;
    const metricsLink = within(metrics).getByRole('link', { name: 'System data cleanup job' });
    expect(new URL(metricsLink.getAttribute('href')!, 'http://localhost').searchParams.get('job')).toBe('system-data-prune');
    expect(vi.mocked(apiRequest).mock.calls.some(([path]) => path === '/settings/runtime')).toBe(false);
  });

  it('keeps unsaved retention edits available when saving fails', async () => {
    const user = userEvent.setup();
    vi.mocked(apiRequest).mockImplementation(async (path: string, options?: ApiRequestOptions) => {
      if (path === '/runtime/workspace-cleanup/log') return cleanupStatus.log;
      if (path === '/runtime/workspace-cleanup/queue') return [];
      if (path === '/settings/jobs') return { local: [], scheduler: null, worker: null };
      if (path === '/settings/runtime' && options?.method === 'PUT') throw new Error('settings unavailable');
      throw new Error(`Unexpected API path: ${path}`);
    });
    render(<ServerStateSection mode="settings" readOnly={false} />);

    const historyDays = screen.getByRole('spinbutton', { name: 'History retention, days' });
    await waitFor(() => expect(historyDays).toHaveValue('21'));
    fireEvent.change(historyDays, { target: { value: '12' } });
    await user.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(message.errorFrom).toHaveBeenCalledWith(expect.any(Error), 'Failed to save data maintenance settings'));
    expect(historyDays).toHaveValue('12');
    expect(message.success).not.toHaveBeenCalled();
    expect(screen.getByRole('button', { name: 'Save' })).toBeEnabled();
  });

  it('shows observed retention and workspace schedules without probing a remote worker', async () => {
    vi.mocked(apiRequest).mockImplementation(async (path: string) => {
      if (path === '/runtime/workspace-cleanup/log') return cleanupStatus.log;
      if (path === '/runtime/workspace-cleanup/queue') return [];
      if (path === '/settings/jobs') return {
        local: [{ name: 'workspace-cleanup-queue', timing: { intervalMillis: 30000 } }],
        scheduler: { running: true, databaseAvailable: true, entries: [
          { jobName: 'run-retention-purge', targetKind: 'GLOBAL', timing: { cron: '0 0 3 * * *', zone: 'Europe/Moscow' } },
          { jobName: 'system-data-prune', targetKind: 'GLOBAL', timing: { cron: '0 0 4 * * *', zone: 'Europe/Moscow' } },
          { jobName: 'assistant-chat-expiry', targetKind: 'GLOBAL', timing: { cron: '0 11 * * * *', zone: 'UTC' } },
        ] },
      };
      throw new Error(`Unexpected API path: ${path}`);
    });
    render(<ServerStateSection mode="settings" readOnly={true} />);

    expect(await screen.findByText('Observed schedule: Daily at 03:00 (Europe/Moscow)')).toBeInTheDocument();
    const retentionHistory = within(document.getElementById('maintenance-workspace')!).getByRole('link', { name: 'Scheduler history' });
    const historyUrl = new URL(retentionHistory.getAttribute('href')!, 'http://localhost');
    expect(historyUrl.searchParams.get('job')).toBe('run-retention-purge');
    expect(historyUrl.searchParams.get('view')).toBe('history');
    expect(historyUrl.searchParams.has('worker')).toBe(false);
    expect(screen.getByText('Observed schedule: Daily at 04:00 (Europe/Moscow)')).toBeInTheDocument();
    expect(screen.getByText('Observed schedule: Hourly at HH:11 (UTC)')).toBeInTheDocument();
    expect(vi.mocked(apiRequest).mock.calls.map(([path]) => path).sort()).toEqual([
      '/runtime/workspace-cleanup/log', '/runtime/workspace-cleanup/queue', '/settings/jobs',
    ]);
  });

  it('shows a stale-data hint when live-window polls keep failing and clears it on recovery', async () => {
    vi.useFakeTimers();
    let metricsDown = false;
    vi.mocked(apiRequest).mockImplementation(async (path: string) => {
      if (path === '/runtime/workspace-cleanup') return cleanupStatus;
      if (path === '/runtime/server-state/workers') return { selection_required: false, workers: [] };
      if (path.startsWith('/runtime/server-state/metrics')) {
        if (metricsDown) throw new Error('network down');
        return metricSamples;
      }
      throw new Error(`Unexpected API path: ${path}`);
    });
    try {
      render(<ServerStateSection mode="memory" readOnly={false} />);

      await act(async () => {
        await vi.advanceTimersByTimeAsync(0);
      });
      await act(async () => { await vi.advanceTimersByTimeAsync(0); });
      expect(screen.getByTestId(TESTIDS.serverState.chart)).toBeInTheDocument();
      expect(screen.queryByText('Data may be outdated')).not.toBeInTheDocument();

      metricsDown = true;
      await act(async () => {
        await vi.advanceTimersByTimeAsync(200_000);
      });
      expect(screen.getByText('Data may be outdated')).toBeInTheDocument();
      expect(message.errorFrom).not.toHaveBeenCalled();

      metricsDown = false;
      await act(async () => {
        await vi.advanceTimersByTimeAsync(35_000);
      });
      expect(screen.queryByText('Data may be outdated')).not.toBeInTheDocument();
    } finally {
      vi.useRealTimers();
    }
  });

  it('purges runs through the selected date without refreshing the automatic cleanup log', async () => {
    const user = userEvent.setup();
    render(<ServerStateSection mode="settings" readOnly={false} />);

    await screen.findByText('Run deletion');
    const cleanupButton = screen.getByRole('button', { name: 'Delete runs by date' });
    expect(cleanupButton).toHaveClass('ant-btn-dangerous');
    expect(cleanupButton.closest('div')?.parentElement?.parentElement).toContainElement(screen.getByText('Manual deletion'));
    await user.click(cleanupButton);
    const dialog = screen.getByRole('dialog', { name: 'Delete runs' });
    expect(within(dialog).getByRole('button', { name: 'Delete runs' })).toBeDisabled();
    await user.click(within(dialog).getByRole('textbox', { name: 'Delete runs created through' }));
    await user.click(await screen.findByTitle(dayjs().subtract(1, 'day').format('YYYY-MM-DD')));
    await waitFor(() => expect(within(dialog).getByRole('button', { name: 'Delete runs' })).toBeEnabled());
    await user.click(within(dialog).getByRole('button', { name: 'Delete runs' }));

    await waitFor(() => expect(message.success).toHaveBeenCalledWith('Deleted 2 runs'));
    const previewCall = vi.mocked(apiRequest).mock.calls.find(([path, options]) => path === '/runs/purge' && JSON.parse(String(options?.body)).dry_run);
    expect(JSON.parse(String(previewCall?.[1]?.body))).toEqual({
      delete_before: dayjs().startOf('day').toISOString(), dry_run: true, include_benchmark_runs: false,
    });
    const postCall = vi.mocked(apiRequest).mock.calls.find(
      ([path, options]) => path === '/runs/purge' && options?.method === 'POST' && !JSON.parse(String(options.body)).dry_run,
    );
    expect(postCall).toBeTruthy();
    expect(JSON.parse(String(postCall?.[1]?.body))).toEqual({
      delete_before: dayjs().startOf('day').toISOString(),
      dry_run: false,
      include_benchmark_runs: false,
    });
    expect(vi.mocked(apiRequest).mock.calls.some(([path]) => path === '/runtime/workspace-cleanup/run')).toBe(false);
    const getCalls = vi.mocked(apiRequest).mock.calls.filter(
      ([path]) => path === '/runtime/workspace-cleanup/log',
    );
    expect(getCalls).toHaveLength(1);
  });

  it('opens a full purge warning before sending any deletion request', async () => {
    const user = userEvent.setup();
    render(<ServerStateSection mode="settings" readOnly={false} />);

    await screen.findByText('Run deletion');
    await user.click(screen.getByRole('button', { name: 'Delete runs by date' }));

    const dialog = screen.getByRole('dialog', { name: 'Delete runs' });
    expect(within(dialog).getByText(/\.hgsdlc/)).toBeInTheDocument();
    expect(within(dialog).getByText(/related database records/)).toBeInTheDocument();
    expect(within(dialog).getByText(/repository checkouts/)).toBeInTheDocument();
    expect(vi.mocked(apiRequest).mock.calls.some(([path]) => path === '/runtime/workspace-cleanup/run' || path === '/runs/purge')).toBe(false);
  });

  it('passes the protected benchmark option only when selected in the purge dialog', async () => {
    const user = userEvent.setup();
    render(<ServerStateSection mode="settings" readOnly={false} />);
    await user.click(screen.getByRole('button', { name: 'Delete runs by date' }));
    const dialog = screen.getByRole('dialog', { name: 'Delete runs' });
    const checkbox = within(dialog).getByRole('checkbox', { name: 'Also delete protected benchmark source and candidate runs' });
    expect(checkbox).not.toBeChecked();
    await user.click(within(dialog).getByRole('textbox', { name: 'Delete runs created through' }));
    await user.click(await screen.findByTitle(dayjs().subtract(1, 'day').format('YYYY-MM-DD')));
    await waitFor(() => expect(within(dialog).getByRole('button', { name: 'Delete runs' })).toBeEnabled());
    await user.click(checkbox);
    await waitFor(() => expect(vi.mocked(apiRequest).mock.calls.filter(([path, options]) => path === '/runs/purge' && JSON.parse(String(options?.body)).dry_run)).toHaveLength(2));
    await waitFor(() => expect(within(dialog).getByRole('button', { name: 'Delete runs' })).toBeEnabled());
    await user.click(within(dialog).getByRole('button', { name: 'Delete runs' }));

    const postCall = vi.mocked(apiRequest).mock.calls.find(([path, options]) => path === '/runs/purge' && options?.method === 'POST' && !JSON.parse(String(options.body)).dry_run);
    expect(JSON.parse(String(postCall?.[1]?.body))).toEqual({
      delete_before: dayjs().startOf('day').toISOString(),
      dry_run: false,
      include_benchmark_runs: true,
    });
  });

  it('keeps the purge date usable when runtime settings fail to load', async () => {
    const user = userEvent.setup();
    vi.mocked(fetchRuntimeSettings).mockRejectedValue(new Error('settings unavailable'));
    render(<ServerStateSection mode="settings" readOnly={false} />);

    await waitFor(() => expect(message.errorFrom).toHaveBeenCalled());
    await user.click(screen.getByRole('button', { name: 'Delete runs by date' }));

    const dialog = screen.getByRole('dialog', { name: 'Delete runs' });
    expect(within(dialog).getByRole('textbox', { name: 'Delete runs created through' })).toBeEnabled();
  });

  it('locks the selected date while a purge request is in flight', async () => {
    const user = userEvent.setup();
    let finishPurge: ((result: { candidate_run_count: number; workspace_directory_count: number }) => void) | undefined;
    const pendingPurge = new Promise<{ candidate_run_count: number; workspace_directory_count: number }>((resolve) => {
      finishPurge = resolve;
    });
    vi.mocked(apiRequest).mockImplementation(async (path: string, options?: ApiRequestOptions) => {
      if (path === '/runtime/workspace-cleanup') return cleanupStatus;
      if (path === '/runtime/workspace-cleanup/log') return cleanupStatus.log;
      if (path === '/runtime/workspace-cleanup/queue') return [];
      if (path === '/settings/jobs') return { local: [], scheduler: null, worker: null };
      if (path === '/runs/purge' && options?.method === 'POST') return JSON.parse(String(options.body)).dry_run
        ? { candidate_run_count: 1, workspace_directory_count: 1, protected_run_count: 0 } : pendingPurge;
      throw new Error(`Unexpected API path: ${path}`);
    });
    render(<ServerStateSection mode="settings" readOnly={false} />);

    await screen.findByText('Run deletion');
    await user.click(screen.getByRole('button', { name: 'Delete runs by date' }));
    const dialog = screen.getByRole('dialog', { name: 'Delete runs' });
    const dateInput = within(dialog).getByRole('textbox', { name: 'Delete runs created through' });
    await user.click(dateInput);
    await user.click(await screen.findByTitle(dayjs().subtract(1, 'day').format('YYYY-MM-DD')));
    await waitFor(() => expect(within(dialog).getByRole('button', { name: 'Delete runs' })).toBeEnabled());
    const submit = user.click(within(dialog).getByRole('button', { name: 'Delete runs' }));
    try {
      await waitFor(() => expect(dateInput).toBeDisabled());
    } finally {
      await act(async () => finishPurge?.({ candidate_run_count: 1, workspace_directory_count: 1 }));
      await submit;
    }
  });

  it('limits purge dates to yesterday or earlier and cancels without a request', async () => {
    const user = userEvent.setup();
    render(<ServerStateSection mode="settings" readOnly={false} />);

    await screen.findByText('Run deletion');
    await user.click(screen.getByRole('button', { name: 'Delete runs by date' }));
    const dialog = screen.getByRole('dialog', { name: 'Delete runs' });
    const dateInput = within(dialog).getByRole('textbox', { name: 'Delete runs created through' });
    await user.click(dateInput);

    const todayCell = await screen.findByTitle(dayjs().format('YYYY-MM-DD'));
    const yesterdayCell = await screen.findByTitle(dayjs().subtract(1, 'day').format('YYYY-MM-DD'));
    expect(todayCell.closest('.ant-picker-cell')).toHaveClass('ant-picker-cell-disabled');
    expect(yesterdayCell.closest('.ant-picker-cell')).not.toHaveClass('ant-picker-cell-disabled');

    await user.click(yesterdayCell);
    await user.click(within(dialog).getByRole('button', { name: 'Cancel' }));
    expect(screen.queryByRole('dialog', { name: 'Delete runs' })).not.toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Delete runs by date' }));
    expect(within(screen.getByRole('dialog', { name: 'Delete runs' })).getByRole('button', { name: 'Delete runs' })).toBeDisabled();
    expect(vi.mocked(apiRequest).mock.calls.some(([path, options]) => path === '/runs/purge' && !JSON.parse(String(options?.body)).dry_run)).toBe(false);
  });

  it('shows an error toast and keeps the purge dialog open when deletion fails', async () => {
    const user = userEvent.setup();
    vi.mocked(apiRequest).mockImplementation(async (path: string, options?: ApiRequestOptions) => {
      if (path === '/runtime/workspace-cleanup/log') return cleanupStatus.log;
      if (path === '/runtime/workspace-cleanup/queue') return [];
      if (path === '/settings/jobs') return { local: [], scheduler: null, worker: null };
      if (path === '/runs/purge' && options?.method === 'POST') {
        if (JSON.parse(String(options.body)).dry_run) return { candidate_run_count: 1, workspace_directory_count: 1, protected_run_count: 0 };
        throw new Error('network down');
      }
      if (path === '/runtime/workspace-cleanup') {
        return cleanupStatus;
      }
      throw new Error(`Unexpected API path: ${path}`);
    });
    render(<ServerStateSection mode="settings" readOnly={false} />);

    await screen.findByText('Run deletion');
    await user.click(screen.getByRole('button', { name: 'Delete runs by date' }));
    const dialog = screen.getByRole('dialog', { name: 'Delete runs' });
    await user.click(within(dialog).getByRole('textbox', { name: 'Delete runs created through' }));
    await user.click(await screen.findByTitle(dayjs().subtract(1, 'day').format('YYYY-MM-DD')));
    await waitFor(() => expect(within(dialog).getByRole('button', { name: 'Delete runs' })).toBeEnabled());
    await user.click(within(dialog).getByRole('button', { name: 'Delete runs' }));

    await waitFor(() => expect(message.errorFrom).toHaveBeenCalledWith(expect.any(Error), 'Failed to delete runs'));
    expect(screen.getByRole('dialog', { name: 'Delete runs' })).toBeInTheDocument();
    expect(message.success).not.toHaveBeenCalled();
  });

  it('shows an error toast and keeps rendering when status load fails', async () => {
    vi.mocked(apiRequest).mockImplementation(async (path: string) => {
      if (path === '/runtime/workspace-cleanup') {
        throw new Error('network down');
      }
      throw new Error(`Unexpected API path: ${path}`);
    });
    render(<ServerStateSection mode="cleanup" readOnly={false} />);

    expect(await screen.findByText('Historical workspace cleanup')).toBeInTheDocument();
    await waitFor(() =>
      expect(message.errorFrom).toHaveBeenCalledWith(
        expect.any(Error),
        'Failed to load workspace cleanup status',
      ),
    );
    expect(screen.queryByRole('button', { name: 'Delete runs by date' })).not.toBeInTheDocument();
  });

  it('disables settings controls in read-only mode without fetching status', async () => {
    render(<ServerStateSection mode="settings" readOnly={true} />);

    expect(await screen.findByText('Run deletion')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Save' })).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Delete runs by date' })).toBeDisabled();
    expect(await screen.findByText('worker-a')).toBeInTheDocument();
    expect(vi.mocked(apiRequest).mock.calls.filter(([path]) => path === '/runtime/workspace-cleanup/log')).toHaveLength(1);
    screen.getAllByRole('spinbutton').forEach((input) => expect(input).toBeDisabled());
    expect(
      vi.mocked(apiRequest).mock.calls.filter(([path]) => path === '/runtime/workspace-cleanup'),
    ).toHaveLength(0);
    // readOnly-юзеры график не грузят; сами настройки cleanup-хук тянет
    expect(
      vi.mocked(apiRequest).mock.calls.filter(([path]) =>
        typeof path === 'string' && path.startsWith('/runtime/server-state/metrics'),
      ),
    ).toHaveLength(0);
  });

  it('loads memory metrics for a user who cannot edit settings', async () => {
    render(<ServerStateSection mode="memory" readOnly={true} />);

    expect(await screen.findByTestId(TESTIDS.serverState.chart)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Save' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Delete runs by date' })).not.toBeInTheDocument();
    expect(vi.mocked(apiRequest).mock.calls.some(([path]) =>
      typeof path === 'string' && path.startsWith('/runtime/server-state/metrics'),
    )).toBe(true);
  });
});
