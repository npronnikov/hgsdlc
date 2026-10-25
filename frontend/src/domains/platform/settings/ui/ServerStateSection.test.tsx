import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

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
      if (path.startsWith('/runtime/server-state/metrics')) {
        return metricSamples;
      }
      if (path === '/settings/runtime' && options?.method === 'PUT') {
        return {};
      }
      if (path === '/runtime/workspace-cleanup/run' && options?.method === 'POST') {
        return { deleted_run_count: 1, bytes_freed: 5368709120, skipped: false, disk: cleanupStatus.disk };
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
    render(<ServerStateSection mode="monitoring" readOnly={false} />);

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
    expect(screen.getByText('Workspace cleanup')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Save' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Clean up now' })).not.toBeInTheDocument();
  });

  it('renders free space line, log columns and cleanup entries', async () => {
    render(<ServerStateSection mode="monitoring" readOnly={false} />);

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
    await user.click(screen.getByRole('button', { name: 'Save' }));

    const putCall = vi.mocked(apiRequest).mock.calls.find(
      ([path, options]) => path === '/settings/runtime' && options?.method === 'PUT',
    );
    expect(putCall).toBeTruthy();
    expect(JSON.parse(String(putCall?.[1]?.body))).toEqual({
      disk_min_free_gb: 5,
      workspace_retention_days_terminal: 7,
      workspace_retention_days_active: 21,
      workspace_cleanup_cron: '0 0 13 * * *',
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
      if (path.startsWith('/runtime/server-state/metrics')) {
        if (metricsDown) throw new Error('network down');
        return metricSamples;
      }
      throw new Error(`Unexpected API path: ${path}`);
    });
    try {
      render(<ServerStateSection mode="monitoring" readOnly={false} />);

      await act(async () => {
        await vi.advanceTimersByTimeAsync(0);
      });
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

  it('runs cleanup on demand and refreshes the status', async () => {
    const user = userEvent.setup();
    render(<ServerStateSection mode="settings" readOnly={false} />);

    await screen.findByText('Workspace cleanup');
    const cleanupButton = screen.getByRole('button', { name: 'Clean up now' });
    expect(cleanupButton).toHaveClass('ant-btn-dangerous');
    expect(cleanupButton.parentElement).toContainElement(screen.getByText('Workspace cleanup'));
    await user.click(cleanupButton);

    await waitFor(() =>
      expect(message.success).toHaveBeenCalledWith('Cleaned up 1 run, freed 5.0 GB'),
    );
    const postCall = vi.mocked(apiRequest).mock.calls.find(
      ([path, options]) => path === '/runtime/workspace-cleanup/run' && options?.method === 'POST',
    );
    expect(postCall).toBeTruthy();
    await waitFor(() => {
      const getCalls = vi.mocked(apiRequest).mock.calls.filter(
        ([path]) => path === '/runtime/workspace-cleanup',
      );
      expect(getCalls).toHaveLength(2);
    });
  });

  it('warns instead of reporting zero when a cleanup pass is already running', async () => {
    const user = userEvent.setup();
    vi.mocked(apiRequest).mockImplementation(async (path: string, options?: ApiRequestOptions) => {
      if (path === '/runtime/workspace-cleanup/run' && options?.method === 'POST') {
        return { deleted_run_count: 0, bytes_freed: 0, skipped: true, disk: cleanupStatus.disk };
      }
      if (path === '/runtime/workspace-cleanup') {
        return cleanupStatus;
      }
      throw new Error(`Unexpected API path: ${path}`);
    });
    render(<ServerStateSection mode="settings" readOnly={false} />);

    await screen.findByText('Workspace cleanup');
    await user.click(screen.getByRole('button', { name: 'Clean up now' }));

    await waitFor(() => expect(message.warning).toHaveBeenCalledWith('Workspace cleanup is already running'));
    expect(message.success).not.toHaveBeenCalled();
  });

  it('shows an error toast and keeps rendering when status load fails', async () => {
    vi.mocked(apiRequest).mockImplementation(async (path: string) => {
      if (path === '/runtime/workspace-cleanup') {
        throw new Error('network down');
      }
      throw new Error(`Unexpected API path: ${path}`);
    });
    render(<ServerStateSection mode="monitoring" readOnly={false} />);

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

  it('shows a read-only hint in monitoring without fetching metrics', async () => {
    render(<ServerStateSection mode="monitoring" readOnly={true} />);

    expect(await screen.findByText('Server load chart is available to platform operators')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Save' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Clean up now' })).not.toBeInTheDocument();
    expect(vi.mocked(apiRequest).mock.calls.some(([path]) =>
      typeof path === 'string' && path.startsWith('/runtime/server-state/metrics'),
    )).toBe(false);
  });
});
