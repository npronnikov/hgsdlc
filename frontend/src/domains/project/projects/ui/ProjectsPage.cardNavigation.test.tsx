import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import i18n from 'i18next';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { TESTIDS } from '@shared/index';
import { useProjects, type Project } from '../hooks';
import { ProjectsPage } from './ProjectsPage';

vi.mock('../hooks', async () => ({
  ...await vi.importActual<typeof import('../hooks')>('../hooks'),
  useProjects: vi.fn(),
}));

let currentUser: { permissions?: Record<string, boolean> } | null = null;

vi.mock('@shared/index', async () => ({
  ...await vi.importActual<typeof import('@shared/index')>('@shared/index'),
  useAuth: () => ({ user: currentUser }),
}));

vi.mock('@app/shell', () => ({ HeaderActionsPortal: () => null }));

afterEach(() => {
  currentUser = null;
  cleanup();
});

const PROJECT: Project = { id: 'project-1', name: 'Alpha', status: 'active' };

function renderProjects(permissions: Record<string, boolean>, project = PROJECT) {
  currentUser = { permissions };
  vi.mocked(useProjects).mockReturnValue({
    projects: [project], teams: [], scmProviders: [], loading: false, submitting: false,
    isModalOpen: false, editingProject: null, filters: { search: '', teamId: null, status: project.status === 'archived' ? 'inactive' : 'active' }, teamsLoaded: true, canAssignTeam: false, canCreate: false,
    load: vi.fn().mockResolvedValue(undefined),
    setFilters: vi.fn(), openCreate: vi.fn(), openEdit: vi.fn(), closeModal: vi.fn(),
    submit: vi.fn(), archive: vi.fn(), restore: vi.fn(),
  });
  return render(
    <MemoryRouter
      initialEntries={['/projects']}
      future={{ v7_startTransition: true, v7_relativeSplatPath: true }}
    >
      <Routes>
        <Route path="/projects" element={<ProjectsPage />} />
        <Route path="/projects/:projectId/settings" element={<div>Project settings page</div>} />
      </Routes>
    </MemoryRouter>,
  );
}

describe('project card navigation', () => {
  it('opens project settings on card click when settings may be edited', async () => {
    renderProjects({ project_settings_edit: true });

    await userEvent.click(screen.getByTestId(TESTIDS.project.card));

    expect(screen.getByText('Project settings page')).toBeInTheDocument();
  });

  it('keeps the card inert without project_settings_edit', async () => {
    renderProjects({ project_settings_edit: false });

    await userEvent.click(screen.getByTestId(TESTIDS.project.card));

    expect(screen.queryByText('Project settings page')).not.toBeInTheDocument();
    expect(screen.getByText('Alpha')).toBeInTheDocument();
  });

  it('offers project settings in the menu without edit permission', async () => {
    renderProjects({ project_settings_edit: false });

    await userEvent.click(document.querySelector('.resource-card-menu') as HTMLElement);
    await userEvent.click(await screen.findByText(i18n.t('projects.projectSettings')));

    expect(screen.getByText('Project settings page')).toBeInTheDocument();
  });

  it('offers restore for archived projects and invokes it', async () => {
    const archived = { ...PROJECT, status: 'archived' };
    renderProjects({ project_settings_edit: true }, archived);

    await userEvent.click(document.querySelector('.resource-card-menu') as HTMLElement);
    expect(screen.queryByText(i18n.t('common.delete'))).not.toBeInTheDocument();
    await userEvent.click(await screen.findByText(i18n.t('projects.restore')));

    expect(vi.mocked(useProjects).mock.results.at(-1)?.value.restore).toHaveBeenCalledWith(archived);
  });
});

it('opens the project background in another tab and exposes its destination link', () => {
  const open = vi.spyOn(window, 'open').mockReturnValue(null);
  renderProjects({ project_settings_edit: true });
  expect(screen.getByRole('link', { name: 'Alpha' })).toHaveAttribute('href', '/projects/project-1/settings');
  fireEvent.click(screen.getByTestId(TESTIDS.project.card), { ctrlKey: true });
  expect(open).toHaveBeenCalledWith('/projects/project-1/settings', '_blank', 'noopener');
  expect(screen.queryByText('Project settings page')).not.toBeInTheDocument();
  open.mockRestore();
});
