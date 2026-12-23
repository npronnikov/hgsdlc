import { cleanup, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, expect, it, vi } from 'vitest';
import i18n from 'i18next';
import { TESTIDS } from '@shared/index';
import { listProjects, type Project } from '../api';
import { ProjectsPage } from './ProjectsPage';

vi.mock('../api', async () => ({
  ...await vi.importActual<typeof import('../api')>('../api'),
  listProjects: vi.fn(),
  listTeams: vi.fn().mockResolvedValue([{ id: 'team-a', name: 'Platform' }, { id: 'team-b', name: 'Mobile' }]),
  listScmProviderConfigs: vi.fn().mockResolvedValue([]),
}));

vi.mock('@shared/index', async () => ({
  ...await vi.importActual<typeof import('@shared/index')>('@shared/index'),
  useAuth: () => ({ user: null }),
}));

vi.mock('@app/shell', async () => ({
  ...await vi.importActual<typeof import('@app/shell')>('@app/shell'),
  HeaderActionsPortal: ({ children }: { children?: React.ReactNode }) => <div>{children}</div>,
}));

afterEach(cleanup);

const PROJECTS: Project[] = Array.from({ length: 10000 }, (_, i) => ({
  id: `p${i}`, name: `Project ${i}`, status: i % 9 === 0 ? 'archived' : 'active', team_id: i % 2 ? 'team-b' : 'team-a',
}));

it('keeps only the rows near the viewport in the DOM while the filtered list is complete', async () => {
  vi.mocked(listProjects).mockResolvedValue(PROJECTS);
  await i18n.changeLanguage('en');

  render(<MemoryRouter initialEntries={['/projects']} future={{ v7_startTransition: true, v7_relativeSplatPath: true }}><ProjectsPage /></MemoryRouter>);

  // 8888 активных из 10 000 (каждый девятый в архиве): в DOM лишь окно у верхней границы
  await waitFor(() => expect(screen.getByTestId(TESTIDS.project.grid)).toHaveAttribute('data-count', '8888'), { timeout: 3000 });
  expect(screen.getAllByTestId(TESTIDS.project.card).length).toBeLessThan(20);
  expect(screen.getAllByTestId(TESTIDS.project.card).length).toBeGreaterThan(0);
  // Ряды — отдельные строки сетки, у каждой своя высота
  expect(screen.getAllByTestId(TESTIDS.project.card).length).toBeLessThan(20);
  expect(document.querySelector('[data-virtual-row="0"]')).not.toBeNull();
  expect(document.querySelector('[data-virtual-row="100"]')).toBeNull();
  // Первые карточки списка на месте; архивные и дальние ряды в DOM не попадают
  expect(screen.getByText('Project 1')).toBeInTheDocument();
  expect(screen.queryByText('Project 0')).not.toBeInTheDocument();
  expect(screen.queryByText('Project 5000')).not.toBeInTheDocument();
});
