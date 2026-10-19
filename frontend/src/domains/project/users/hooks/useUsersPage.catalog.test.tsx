import { renderHook, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { describe, expect, it, vi } from 'vitest';
import { useUsersPage, roleOptions } from './useUsersPage';
import type { RoleCatalog } from '@shared/auth/types';
const metadata: RoleCatalog = {
  roles: [{ id: 'CUSTOM_OWNER', scope: 'team', category: 'owner', label: 'Custom owner', color: 'green' },
    { id: 'CUSTOM_MEMBER', scope: 'team', category: 'member', label: 'Custom member' }],
  assignments: { global_roles: [], team_roles: ['CUSTOM_OWNER', 'CUSTOM_MEMBER'], approval_assignees: ['CUSTOM_MEMBER'], approval_reviewers: ['CUSTOM_OWNER'], human_input_roles: ['CUSTOM_MEMBER'] },
  defaults: { approval_assignee: 'CUSTOM_MEMBER', human_input_roles: ['CUSTOM_MEMBER'] },
  constraints: { reviewers_exclude_assignee: true },
};
vi.mock('@shared/index', async () => ({
  ...await vi.importActual<typeof import('@shared/index')>('@shared/index'),
  useAuth: () => ({ user: { username: 'current', roles: [] }, roleCatalog: metadata }),
}));
vi.mock('../api', async () => ({
  ...await vi.importActual<typeof import('../api')>('../api'),
  listUsers: vi.fn().mockResolvedValue([
    { id: '1', username: 'owner', team_role: 'CUSTOM_OWNER', team_id: 'team1' },
    { id: '2', username: 'member', team_role: 'CUSTOM_MEMBER', team_id: 'team1' },
    { id: '3', username: 'historical', team_role: 'PRODUCT_OWNER', team_id: 'team1' },
  ]),
  listAdminTeams: vi.fn().mockResolvedValue([{ id: 'team1', name: 'Team', status: 'ACTIVE' }]),
  listProjectsForUsers: vi.fn().mockResolvedValue([{ id: 'project1', team_id: 'team1' }]),
}));
describe('user catalog metadata', () => {
  it('counts owners and members from category metadata and retains unknown historical users', async () => {
    const { result } = renderHook(() => useUsersPage(), { wrapper: ({ children }) => <MemoryRouter>{children}</MemoryRouter> });
    await waitFor(() => expect(result.current.users).toHaveLength(3));
    expect(result.current.teamStatsById.get('team1')).toEqual({ users: 3, owners: 1, members: 1, projects: 1 });
  });
  it('uses descriptor labels and plain text fallback for unknown historical ids', () => {
    expect(roleOptions(['CUSTOM_OWNER', 'HISTORICAL'], metadata)).toEqual([
      { value: 'CUSTOM_OWNER', label: 'Custom owner' }, { value: 'HISTORICAL', label: 'HISTORICAL' },
    ]);
  });
});
