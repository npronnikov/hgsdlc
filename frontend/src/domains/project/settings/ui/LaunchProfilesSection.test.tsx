import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { describe, expect, it, vi, beforeEach } from 'vitest';

import { LaunchProfilesSection } from './LaunchProfilesSection';
import { apiRequest } from '@shared/api/request';
import { deleteProjectLaunchProfile } from '@domains/runtime/run-launch/api';

vi.mock('@shared/api/request', async () => {
  const actual = await vi.importActual<typeof import('@shared/api/request')>('@shared/api/request');
  return { ...actual, apiRequest: vi.fn() };
});

vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  return {
    ...actual,
    useAuth: () => ({
      user: { username: 'dev', roles: ['DEV'], permissions: { run_console: true, catalog_view: true } },
    }),
  };
});

const apiRequestMock = vi.mocked(apiRequest);
const deleteMock = vi.fn();

vi.mock('@domains/runtime/run-launch/api', async () => {
  const actual = await vi.importActual<typeof import('@domains/runtime/run-launch/api')>(
    '@domains/runtime/run-launch/api',
  );
  return {
    ...actual,
    fetchProjectLaunchProfiles: vi.fn(),
    deleteProjectLaunchProfile: (...args: Parameters<typeof deleteProjectLaunchProfile>) => deleteMock(...args),
  };
});

import { fetchProjectLaunchProfiles } from '@domains/runtime/run-launch/api';
const fetchMock = vi.mocked(fetchProjectLaunchProfiles);

const profile = {
  id: 'p1',
  project_id: 'proj-1',
  name: 'Ночная сборка',
  flow_canonical_name: 'payments@1.0',
  flow_status: 'ok',
  flow_repository_alias: 'artifacts',
  publish_mode: 'pr',
  gate_mode: 'require_all_gates',
  external_gate_bindings: { 'gate-a': 'jenkins@ci' },
  repository_alias_status: 'ok',
  bindings_health: [
    { node_id: 'gate-a', adapter_id: 'jenkins@ci', status: 'ok' },
  ],
  created_by: 'tester',
  created_at: '2026-10-20T10:00:00Z',
  updated_at: '2026-10-20T10:00:00Z',
  resource_version: 3,
} as const;

describe('LaunchProfilesSection', () => {
  beforeEach(() => {
    fetchMock.mockReset().mockResolvedValue([profile as never]);
    deleteMock.mockReset().mockResolvedValue(undefined);
    apiRequestMock.mockReset();
  });

  it('renders saved profiles with name, health and delete for launch-capable user', async () => {
    render(<LaunchProfilesSection projectId="proj-1" />);

    expect(await screen.findByText('Ночная сборка')).toBeInTheDocument();
    expect(screen.getByText('payments@1.0')).toBeInTheDocument();
    expect(screen.getByText(/gate-a → jenkins@ci/)).toBeInTheDocument();
    // health-тег адаптера
    expect(screen.getAllByText(/^(ok|ок)$/i).length).toBeGreaterThan(0);
    expect(screen.getByTestId('launch-profile-delete-p1')).toBeInTheDocument();
  });

  it('delete calls api by profile id and reloads the list', async () => {
    render(<LaunchProfilesSection projectId="proj-1" />);
    await screen.findByText('Ночная сборка');

    fireEvent.click(screen.getByTestId('launch-profile-delete-p1'));
    const confirm = await screen.findByRole('button', { name: /^(ok|yes|да)$/i });
    fireEvent.click(confirm);

    await waitFor(() => expect(deleteMock).toHaveBeenCalledWith('proj-1', 'p1'));
    await waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(2));
  });

  it('marks profiles whose flow was removed', async () => {
    fetchMock.mockResolvedValue([{
      ...profile,
      flow_status: 'missing',
    } as never]);
    render(<LaunchProfilesSection projectId="proj-1" />);

    expect(await screen.findByText('payments@1.0')).toBeInTheDocument();
    expect(screen.getByText(/flow removed|флоу удалён/i)).toBeInTheDocument();
  });

  it('shows stale adapter health from the backend', async () => {
    fetchMock.mockResolvedValue([{
      ...profile,
      bindings_health: [{ node_id: 'gate-a', adapter_id: 'jenkins@gone', status: 'missing' }],
    } as never]);
    render(<LaunchProfilesSection projectId="proj-1" />);

    expect(await screen.findByText(/gate-a → jenkins@gone/)).toBeInTheDocument();
    expect(screen.getByText(/jenkins@gone . (missing|не найден)/)).toBeInTheDocument();
  });
});
