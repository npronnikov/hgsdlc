import { cleanup, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { useProjects, type ScmProviderConfig } from '../hooks';
import { ProjectsPage } from './ProjectsPage';

vi.mock('../hooks', async () => ({
  ...await vi.importActual<typeof import('../hooks')>('../hooks'),
  useProjects: vi.fn(),
}));

vi.mock('@shared/index', async () => ({
  ...await vi.importActual<typeof import('@shared/index')>('@shared/index'),
  useAuth: () => ({ user: null }),
}));

vi.mock('@app/shell', () => ({ HeaderActionsPortal: () => null }));

afterEach(cleanup);

function renderNewProject(scmProviders: ScmProviderConfig[]) {
  vi.mocked(useProjects).mockReturnValue({
    projects: [], teams: [], scmProviders, loading: false, submitting: false,
    isModalOpen: true, editingProject: null, statusFilter: 'active', canAssignTeam: false, canCreate: true,
    load: vi.fn().mockResolvedValue(undefined),
    setStatusFilter: vi.fn(), openCreate: vi.fn(), openEdit: vi.fn(), closeModal: vi.fn(),
    submit: vi.fn(), archive: vi.fn(),
    saveFeedback: {
      begin: () => 0, isCurrent: () => true, fail: () => undefined, record: () => undefined, clear: () => undefined,
      onFieldEdit: () => undefined, hasErrors: false, summaryError: null, fieldErrors: {},
    },
  });
  return render(<MemoryRouter future={{ v7_startTransition: true, v7_relativeSplatPath: true }}><ProjectsPage /></MemoryRouter>);
}

describe('new project SCM selection', () => {
  it.each([false, undefined])('does not auto-select a sole connection with enabled=%s', (enabled) => {
    renderNewProject([{ id: 'unavailable-provider-id', name: 'Unavailable connection', enabled }]);
    expect(screen.queryByText('unavailable-provider-id')).not.toBeInTheDocument();
    expect(screen.queryByText('Unavailable connection')).not.toBeInTheDocument();
  });

  it('auto-selects the only enabled connection when disabled connections also exist', () => {
    renderNewProject([
      { id: 'disabled-id', name: 'Disabled connection', enabled: false },
      { id: 'active-id', name: 'Active connection', enabled: true },
    ]);
    expect(screen.getByText('Active connection')).toBeInTheDocument();
    expect(screen.queryByText('Disabled connection')).not.toBeInTheDocument();
  });
});
