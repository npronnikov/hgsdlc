import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import dayjs from 'dayjs';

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
      size_bytes: 2147483648,
      reason: 'age',
      cleaned_at: '2026-08-17T10:15:30Z',
      triggered_by: 'system',
    },
    {
      run_id: '4567efab-0000-4000-8000-000000000002',
      run_status: 'waiting_gate',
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
      if (path === '/runtime/server-state/workers') return { selection_required: false, workers: [] };
      if (path.startsWith('/runtime/server-state/metrics')) {
        return metricSamples;
      }
      if (path === '/settings/runtime' && options?.method === 'PUT') {
        return {};
      }
      if (path === '/runs/purge' && options?.method === 'POST') {
        return { candidate_run_count: 2, workspace_directory_count: 2 };
      }
      throw new Error(`Unexpected API path: ${path}`);
    });
    vi.mocked(fetchRuntimeSettings).mockResolvedValue({
      disk_min_free_gb: 10,
      workspace_retention_days_terminal: 7,
      workspace_retention_days_active: 21,
      workspace_cleanup_cron: '0 0 13 * * *',
      server_metric_interval_seconds: 30,
      server_metric_retention_days: 14,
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
    expect(screen.queryByText('Workspace cleanup')).not.toBeInTheDocument();
    expect(vi.mocked(apiRequest).mock.calls.some(([path]) => path === '/runtime/workspace-cleanup')).toBe(false);
    expect(screen.queryByRole('button', { name: 'Save' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Clean up now' })).not.toBeInTheDocument();
  });

  it('renders global cleanup data for a user who cannot edit settings', async () => {
    render(<ServerStateSection mode="cleanup" readOnly={true} />);

    expect(await screen.findByText('Workspace cleanup')).toBeInTheDocument();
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
    expect(screen.getByText('Cleanup log')).toBeInTheDocument();
    expect(screen.queryByRole('textbox')).not.toBeInTheDocument();
    expect(screen.queryByTestId(TESTIDS.serverState.chart)).not.toBeInTheDocument();
    expect(vi.mocked(apiRequest).mock.calls.some(([path]) =>
      typeof path === 'string' && path.startsWith('/runtime/server-state/metrics'),
    )).toBe(false);
  });

  it('saves all six server-state fields via PUT /settings/runtime', async () => {
    const user = userEvent.setup();
    render(<ServerStateSection mode="settings" readOnly={false} />);

    await screen.findByText('Workspace cleanup');
    expect(screen.queryByTestId(TESTIDS.serverState.chart)).not.toBeInTheDocument();
    expect(screen.queryByText('Cleanup log')).not.toBeInTheDocument();
    const inputs = screen.getAllByRole('spinbutton');
    await waitFor(() => {
      expect(inputs[0]).toHaveValue('10');
      expect(inputs[1]).toHaveValue('7');
      expect(inputs[2]).toHaveValue('21');
      expect(inputs[3]).toHaveValue('30');
      expect(inputs[4]).toHaveValue('14');
    });
    fireEvent.change(inputs[0]!, { target: { value: '5' } });
    const cron = screen.getByRole('textbox', { name: 'Auto-cleanup schedule (cron)' });
    expect(cron).toHaveValue('0 0 13 * * *');
    fireEvent.change(cron, { target: { value: '0 30 3 * * *' } });
    await user.click(screen.getByRole('button', { name: 'Save' }));

    const putCall = vi.mocked(apiRequest).mock.calls.find(
      ([path, options]) => path === '/settings/runtime' && options?.method === 'PUT',
    );
    expect(putCall).toBeTruthy();
    expect(JSON.parse(String(putCall?.[1]?.body))).toEqual({
      disk_min_free_gb: 5,
      workspace_retention_days_terminal: 7,
      workspace_retention_days_active: 21,
      workspace_cleanup_cron: '0 30 3 * * *',
      server_metric_interval_seconds: 30,
      server_metric_retention_days: 14,
    });
    expect(vi.mocked(fetchRuntimeSettings)).toHaveBeenCalledTimes(1);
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

    await screen.findByText('Workspace cleanup');
    const cleanupButton = screen.getByRole('button', { name: 'Clean up now' });
    expect(cleanupButton).toHaveClass('ant-btn-dangerous');
    expect(cleanupButton.parentElement).toContainElement(screen.getByText('Workspace cleanup'));
    await user.click(cleanupButton);
    const dialog = screen.getByRole('dialog', { name: 'Delete runs' });
    expect(within(dialog).getByRole('button', { name: 'Delete runs' })).toBeDisabled();
    await user.click(within(dialog).getByRole('textbox', { name: 'Delete runs created through' }));
    await user.click(await screen.findByTitle(dayjs().subtract(1, 'day').format('YYYY-MM-DD')));
    await user.click(within(dialog).getByRole('button', { name: 'Delete runs' }));

    await waitFor(() => expect(message.success).toHaveBeenCalledWith('Deleted 2 runs'));
    const postCall = vi.mocked(apiRequest).mock.calls.find(
      ([path, options]) => path === '/runs/purge' && options?.method === 'POST',
    );
    expect(postCall).toBeTruthy();
    expect(JSON.parse(String(postCall?.[1]?.body))).toEqual({
      delete_before: dayjs().startOf('day').toISOString(),
      dry_run: false,
      include_benchmark_runs: false,
    });
    expect(vi.mocked(apiRequest).mock.calls.some(([path]) => path === '/runtime/workspace-cleanup/run')).toBe(false);
    const getCalls = vi.mocked(apiRequest).mock.calls.filter(
      ([path]) => path === '/runtime/workspace-cleanup',
    );
    expect(getCalls).toHaveLength(1);
  });

  it('opens a full purge warning before sending any deletion request', async () => {
    const user = userEvent.setup();
    render(<ServerStateSection mode="settings" readOnly={false} />);

    await screen.findByText('Workspace cleanup');
    await user.click(screen.getByRole('button', { name: 'Clean up now' }));

    const dialog = screen.getByRole('dialog', { name: 'Delete runs' });
    expect(within(dialog).getByText(/\.hgsdlc/)).toBeInTheDocument();
    expect(within(dialog).getByText(/related database records/)).toBeInTheDocument();
    expect(within(dialog).getByText(/repository checkouts/)).toBeInTheDocument();
    expect(vi.mocked(apiRequest).mock.calls.some(([path]) => path === '/runtime/workspace-cleanup/run' || path === '/runs/purge')).toBe(false);
  });

  it('keeps the purge date usable when runtime settings fail to load', async () => {
    const user = userEvent.setup();
    vi.mocked(fetchRuntimeSettings).mockRejectedValue(new Error('settings unavailable'));
    render(<ServerStateSection mode="settings" readOnly={false} />);

    await waitFor(() => expect(message.errorFrom).toHaveBeenCalled());
    await user.click(screen.getByRole('button', { name: 'Clean up now' }));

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
      if (path === '/runs/purge' && options?.method === 'POST') return pendingPurge;
      throw new Error(`Unexpected API path: ${path}`);
    });
    render(<ServerStateSection mode="settings" readOnly={false} />);

    await screen.findByText('Workspace cleanup');
    await user.click(screen.getByRole('button', { name: 'Clean up now' }));
    const dialog = screen.getByRole('dialog', { name: 'Delete runs' });
    const dateInput = within(dialog).getByRole('textbox', { name: 'Delete runs created through' });
    await user.click(dateInput);
    await user.click(await screen.findByTitle(dayjs().subtract(1, 'day').format('YYYY-MM-DD')));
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

    await screen.findByText('Workspace cleanup');
    await user.click(screen.getByRole('button', { name: 'Clean up now' }));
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
    await user.click(screen.getByRole('button', { name: 'Clean up now' }));
    expect(within(screen.getByRole('dialog', { name: 'Delete runs' })).getByRole('button', { name: 'Delete runs' })).toBeDisabled();
    expect(vi.mocked(apiRequest).mock.calls.some(([path]) => path === '/runs/purge')).toBe(false);
  });

  it('shows an error toast and keeps the purge dialog open when deletion fails', async () => {
    const user = userEvent.setup();
    vi.mocked(apiRequest).mockImplementation(async (path: string, options?: ApiRequestOptions) => {
      if (path === '/runs/purge' && options?.method === 'POST') {
        throw new Error('network down');
      }
      if (path === '/runtime/workspace-cleanup') {
        return cleanupStatus;
      }
      throw new Error(`Unexpected API path: ${path}`);
    });
    render(<ServerStateSection mode="settings" readOnly={false} />);

    await screen.findByText('Workspace cleanup');
    await user.click(screen.getByRole('button', { name: 'Clean up now' }));
    const dialog = screen.getByRole('dialog', { name: 'Delete runs' });
    await user.click(within(dialog).getByRole('textbox', { name: 'Delete runs created through' }));
    await user.click(await screen.findByTitle(dayjs().subtract(1, 'day').format('YYYY-MM-DD')));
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

    expect(await screen.findByText('Workspace cleanup')).toBeInTheDocument();
    await waitFor(() =>
      expect(message.errorFrom).toHaveBeenCalledWith(
        expect.any(Error),
        'Failed to load workspace cleanup status',
      ),
    );
    expect(screen.queryByRole('button', { name: 'Clean up now' })).not.toBeInTheDocument();
  });

  it('disables settings controls in read-only mode without fetching status', async () => {
    render(<ServerStateSection mode="settings" readOnly={true} />);

    expect(await screen.findByText('Workspace cleanup')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Save' })).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Clean up now' })).toBeDisabled();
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
    expect(screen.queryByRole('button', { name: 'Clean up now' })).not.toBeInTheDocument();
    expect(vi.mocked(apiRequest).mock.calls.some(([path]) =>
      typeof path === 'string' && path.startsWith('/runtime/server-state/metrics'),
    )).toBe(true);
  });
});
