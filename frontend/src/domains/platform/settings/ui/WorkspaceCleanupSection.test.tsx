import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { apiRequest, message, type ApiRequestOptions } from '@shared/index';
import { fetchRuntimeSettings } from '@shared/api/lookups';
import { WorkspaceCleanupSection } from './WorkspaceCleanupSection';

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

describe('WorkspaceCleanupSection', () => {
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
    });
  });

  afterEach(() => {
    headerActionsRoot.remove();
  });

  it('renders free space line, log columns and cleanup entries', async () => {
    render(<WorkspaceCleanupSection readOnly={false} />);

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
    expect(screen.getByRole('button', { name: 'Save' })).toBeInTheDocument();
    await waitFor(() => expect(screen.getByRole('textbox')).toHaveValue('0 0 13 * * *'));
  });

  it('saves only the cleanup fields via PUT /settings/runtime', async () => {
    const user = userEvent.setup();
    render(<WorkspaceCleanupSection readOnly={false} />);

    await screen.findByText('Free 1.5 GB of 32.0 GB');
    const inputs = screen.getAllByRole('spinbutton');
    await waitFor(() => {
      expect(inputs[0]).toHaveValue('10');
      expect(inputs[1]).toHaveValue('7');
      expect(inputs[2]).toHaveValue('21');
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
    });
  });

  it('runs cleanup on demand and refreshes the status', async () => {
    const user = userEvent.setup();
    render(<WorkspaceCleanupSection readOnly={false} />);

    await screen.findByText('Free 1.5 GB of 32.0 GB');
    await user.click(screen.getByRole('button', { name: 'Clean up now' }));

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
    render(<WorkspaceCleanupSection readOnly={false} />);

    await screen.findByText('Free 1.5 GB of 32.0 GB');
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
    render(<WorkspaceCleanupSection readOnly={false} />);

    expect(await screen.findByText('Workspace cleanup')).toBeInTheDocument();
    await waitFor(() =>
      expect(message.errorFrom).toHaveBeenCalledWith(
        expect.any(Error),
        'Failed to load workspace cleanup status',
      ),
    );
    expect(screen.getByRole('button', { name: 'Clean up now' })).toBeInTheDocument();
  });

  it('disables inputs and buttons in read-only mode without fetching status', async () => {
    render(<WorkspaceCleanupSection readOnly={true} />);

    expect(await screen.findByText('Workspace cleanup')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Save' })).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Clean up now' })).toBeDisabled();
    screen.getAllByRole('spinbutton').forEach((input) => expect(input).toBeDisabled());
    expect(
      vi.mocked(apiRequest).mock.calls.filter(([path]) => path === '/runtime/workspace-cleanup'),
    ).toHaveLength(0);
  });
});
