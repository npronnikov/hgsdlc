import { act, cleanup, renderHook, waitFor } from '@testing-library/react';
import { MemoryRouter, useLocation } from 'react-router-dom';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { listTeams, type Project } from '../api';
import {
  emptyProjectFilters,
  matchesProjectFilters,
  parseProjectFilters,
  projectFilterParams,
  useProjects,
  type ProjectFilters,
} from './useProjects';

vi.mock('../api', async () => ({
  ...await vi.importActual<typeof import('../api')>('../api'),
  listProjects: vi.fn().mockResolvedValue([]),
  listTeams: vi.fn().mockResolvedValue([]),
  listScmProviderConfigs: vi.fn().mockResolvedValue([]),
}));

vi.mock('@shared/index', async () => ({
  ...await vi.importActual<typeof import('@shared/index')>('@shared/index'),
  useAuth: () => ({ user: null }),
}));

afterEach(() => {
  cleanup();
  vi.mocked(listTeams).mockResolvedValue([]);
});

const ALPHA: Project = {
  id: 'p1',
  name: 'Billing',
  status: 'active',
  team_id: 'team-a',
  repositories: [
    { alias: 'main', repo_url: 'git@git.example.com:org/billing.git', default_branch: 'main' },
    { alias: 'infra', repo_url: 'git@git.example.com:org/billing-infra.git', default_branch: 'main' },
  ],
};
const BETA: Project = {
  id: 'p2',
  name: 'Mobile',
  status: 'archived',
  team_id: 'team-b',
  repositories: [{ alias: 'app', repo_url: 'https://git.example.com/org/mobile.git', default_branch: 'main' }],
};
const LEGACY: Project = { id: 'p3', name: 'Legacy', status: 'active', team_id: 'team-a', description: 'Выписки по счетам за прошлые годы', repositories: [{ alias: 'legacy', repo_url: 'git@old.example.com:legacy-only.git' }] };
const PROJECTS = [ALPHA, BETA, LEGACY];

function search(query: string): ProjectFilters {
  return { ...emptyProjectFilters(), search: query };
}

describe('matchesProjectFilters', () => {
  it('matches the project name, its description, a repository alias and a repository URL, ignoring case', () => {
    expect(PROJECTS.filter((project) => matchesProjectFilters(project, search('bilL')))).toEqual([ALPHA]);
    expect(PROJECTS.filter((project) => matchesProjectFilters(project, search('  ВЫПИСКИ  ')))).toEqual([LEGACY]);
    expect(PROJECTS.filter((project) => matchesProjectFilters(project, search('  infra  ')))).toEqual([ALPHA]);
    expect(PROJECTS.filter((project) => matchesProjectFilters(project, search('billing-infra.git')))).toEqual([ALPHA]);
    // Адреса ищутся только среди репозиториев проекта
    expect(PROJECTS.filter((project) => matchesProjectFilters(project, search('legacy-only.git')))).toEqual([LEGACY]);
    expect(PROJECTS.filter((project) => matchesProjectFilters(project, search('legacy.git')))).toEqual([]);
  });

  it('keeps archived projects out of the active view and active ones out of the inactive view', () => {
    expect(PROJECTS.filter((project) => matchesProjectFilters(project, emptyProjectFilters())).map((p) => p.id)).toEqual(['p1', 'p3']);
    expect(PROJECTS.filter((project) => matchesProjectFilters(project, { ...emptyProjectFilters(), status: 'inactive' }))).toEqual([BETA]);
  });

  it('narrows by team and combines it with the other filters', () => {
    const teamA = { ...emptyProjectFilters(), teamId: 'team-a' };
    expect(PROJECTS.filter((project) => matchesProjectFilters(project, teamA)).map((p) => p.id)).toEqual(['p1', 'p3']);
    expect(PROJECTS.filter((project) => matchesProjectFilters(project, { ...teamA, search: 'mobile' }))).toEqual([]);
  });
});

describe('project filter address parameters', () => {
  it('reads q, team and status and falls back to the defaults', () => {
    expect(parseProjectFilters(new URLSearchParams('q=billing&team=team-b&status=inactive'))).toEqual({
      search: 'billing',
      teamId: 'team-b',
      status: 'inactive',
    });
    expect(parseProjectFilters(new URLSearchParams('team=&status=unknown'))).toEqual(emptyProjectFilters());
  });

  it('writes only non-default values and keeps inner spaces of the search', () => {
    expect(projectFilterParams(emptyProjectFilters()).toString()).toBe('');
    expect(projectFilterParams({ search: 'billing app', teamId: 'team-b', status: 'inactive' }).toString())
      .toBe('q=billing+app&team=team-b&status=inactive');
  });
});

function LocationObserver({ onChange }: { onChange: (search: string) => void }) {
  const search = useLocation().search;
  onChange(search);
  return null;
}

describe('useProjects filters', () => {
  function renderAt(url: string) {
    let location = '';
    const view = renderHook(() => useProjects(), {
      wrapper: ({ children }) => (
        <MemoryRouter initialEntries={[url]}>
          <LocationObserver onChange={(search) => { location = search; }} />
          {children}
        </MemoryRouter>
      ),
    });
    return { ...view, url: () => location };
  }

  it('reads the filters from the address', () => {
    const { result } = renderAt('/projects?q=billing&team=team-b&status=inactive');

    expect(result.current.filters).toEqual({ search: 'billing', teamId: 'team-b', status: 'inactive' });
  });

  it('keeps a team from the address that the user has', async () => {
    vi.mocked(listTeams).mockResolvedValue([{ id: 'team-a', name: 'Platform' }, { id: 'team-b', name: 'Mobile' }]);
    const { result, url } = renderAt('/projects?team=team-b');

    await waitFor(() => expect(result.current.teams).toHaveLength(2));
    expect(result.current.filters.teamId).toBe('team-b');
    expect(url()).toBe('?team=team-b');
  });

  it('ignores a team from the address that the user does not have', async () => {
    vi.mocked(listTeams).mockResolvedValue([{ id: 'team-a', name: 'Platform' }, { id: 'team-b', name: 'Mobile' }]);
    const { result, url } = renderAt('/projects?team=not-a-team');

    // Пока команды не загружены, идентификатор остаётся как есть; адрес при этом не переписывается
    expect(result.current.filters.teamId).toBe('not-a-team');
    await waitFor(() => expect(result.current.filters.teamId).toBeNull());
    expect(url()).toBe('?team=not-a-team');

    // Следующее изменение фильтра пишется уже без чужого идентификатора
    act(() => result.current.setFilters((prev) => ({ ...prev, status: 'inactive' })));
    expect(url()).toBe('?status=inactive');
  });

  it('drops the team filter from the address when teams cannot be loaded', async () => {
    // Фильтр по команде скрыт, когда команд нет: оставшийся из адреса идентификатор сузил бы
    // список до пустого без видимой причины
    vi.mocked(listTeams).mockRejectedValue(new Error('500'));
    const { result } = renderAt('/projects?team=team-gone');

    await waitFor(() => expect(result.current.teamsLoaded).toBe(true));
    expect(result.current.filters.teamId).toBeNull();
    expect(result.current.filters.status).toBe('active');
  });

  it('writes changed filters to the address without adding a history entry', () => {
    const { result, url } = renderAt('/projects');

    act(() => result.current.setFilters((prev) => ({ ...prev, search: 'billing' })));
    expect(url()).toBe('?q=billing');

    act(() => result.current.setFilters((prev) => ({ ...prev, teamId: 'team-b', status: 'inactive' })));
    expect(url()).toBe('?q=billing&team=team-b&status=inactive');

    act(() => result.current.setFilters(emptyProjectFilters()));
    expect(url()).toBe('');
  });
});
