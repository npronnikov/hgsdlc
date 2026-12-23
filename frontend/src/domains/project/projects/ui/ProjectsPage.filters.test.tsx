import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, useLocation } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import i18n from 'i18next';
import { TESTIDS } from '@shared/index';
import { listProjects, listTeams, type Project, type Team } from '../api';
import { ProjectsPage } from './ProjectsPage';

vi.mock('../api', async () => ({
  ...await vi.importActual<typeof import('../api')>('../api'),
  listProjects: vi.fn(),
  listTeams: vi.fn(),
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

// jsdom не реализует прокрутку окна; реестр прокручивает его к началу при смене фильтра
beforeEach(() => {
  window.scrollTo = vi.fn();
});

afterEach(() => {
  cleanup();
  vi.mocked(listProjects).mockReset();
  vi.mocked(listTeams).mockReset();
});

const ALPHA: Project = {
  id: 'p1',
  name: 'Billing',
  status: 'active',
  team_id: 'team-a',
  repositories: [{ alias: 'infra', repo_url: 'git@git.example.com:org/billing.git', default_branch: 'main' }],
};
const BETA: Project = {
  id: 'p2',
  name: 'Mobile',
  status: 'active',
  team_id: 'team-b',
  repositories: [{ alias: 'app', repo_url: 'https://git.example.com/org/mobile.git', default_branch: 'main' }],
  description: 'Мобильное приложение банка для клиентов',
};
const TEAMS: Team[] = [{ id: 'team-a', name: 'Platform' }, { id: 'team-b', name: 'Mobile' }];

let currentSearch = '';

function LocationObserver() {
  currentSearch = useLocation().search;
  return null;
}

async function renderProjects(projects: Project[], teams: Team[], url = '/projects') {
  vi.mocked(listProjects).mockResolvedValue(projects);
  vi.mocked(listTeams).mockResolvedValue(teams);
  await i18n.changeLanguage('en');
  const view = render(
    <MemoryRouter initialEntries={[url]} future={{ v7_startTransition: true, v7_relativeSplatPath: true }}>
      <LocationObserver />
      <ProjectsPage />
    </MemoryRouter>,
  );
  await waitFor(() => {
    expect(screen.queryByText(i18n.t('common.loading'))).not.toBeInTheDocument();
  });
  return view;
}

const cardNames = () => screen.getAllByTestId(TESTIDS.project.card).map((card) => card.querySelector('.resource-card-name')?.textContent);

describe('project registry filters', () => {
  it('narrows the cards by repository alias and URL', async () => {
    await renderProjects([ALPHA, BETA], TEAMS);
    expect(cardNames()).toEqual(['Billing', 'Mobile']);

    fireEvent.change(screen.getByTestId(TESTIDS.project.search), { target: { value: 'billing.git' } });

    expect(cardNames()).toEqual(['Billing']);
    expect(screen.getByTestId(TESTIDS.project.search)).toHaveValue('billing.git');
    expect(currentSearch).toBe('?q=billing.git');
  });

  it('searches by the project description', async () => {
    await renderProjects([ALPHA, BETA], TEAMS);

    fireEvent.change(screen.getByTestId(TESTIDS.project.search), { target: { value: 'приложение банка' } });

    expect(cardNames()).toEqual(['Mobile']);
    expect(currentSearch).toBe('?' + new URLSearchParams({ q: 'приложение банка' }).toString());
  });

  it('narrows the cards by team chosen in the filter', async () => {
    await renderProjects([ALPHA, BETA], TEAMS);

    const teamFilter = screen.getByTestId(TESTIDS.project.teamFilter);
    fireEvent.mouseDown(teamFilter.querySelector('.ant-select-selector') as HTMLElement);
    fireEvent.click(await screen.findByText('Mobile', { selector: '.ant-select-item-option-content' }));

    expect(cardNames()).toEqual(['Mobile']);
    expect(currentSearch).toBe('?team=team-b');
  });

  it('restores the filters from the address on open', async () => {
    await renderProjects([ALPHA, BETA], TEAMS, '/projects?q=mobile.git&status=inactive');

    expect(screen.queryByTestId(TESTIDS.project.card)).not.toBeInTheDocument();
    expect(screen.getByTestId(TESTIDS.project.search)).toHaveValue('mobile.git');
    expect(screen.getByText(i18n.t('projects.noProjectsMatch'))).toBeInTheDocument();
  });

  it('offers a message and a reset when nothing matches instead of the empty-registry text', async () => {
    await renderProjects([ALPHA, BETA], TEAMS);

    fireEvent.change(screen.getByTestId(TESTIDS.project.search), { target: { value: 'nothing-like-this' } });

    expect(screen.queryByTestId(TESTIDS.project.card)).not.toBeInTheDocument();
    expect(screen.getByText(i18n.t('projects.noProjectsMatch'))).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: i18n.t('projects.resetFilters') }));

    expect(cardNames()).toEqual(['Billing', 'Mobile']);
    expect(screen.getByTestId(TESTIDS.project.search)).toHaveValue('');
  });

  it('shows the team filter only when more than one team is available', async () => {
    await renderProjects([ALPHA], TEAMS);
    expect(screen.getByTestId(TESTIDS.project.teamFilter)).toBeInTheDocument();

    cleanup();
    await renderProjects([ALPHA], [{ id: 'team-a', name: 'Platform' }]);
    expect(screen.queryByTestId(TESTIDS.project.teamFilter)).not.toBeInTheDocument();
  });
});
