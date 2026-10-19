/**
 * useUsersPage — композиционный state-хук для UsersPage. Объединяет загрузку users+teams+projects,
 * фильтры и логику выбора team.
 *
 * Порт дословный из state-блока pages/Users.jsx.
 */

import { useCallback, useEffect, useMemo, useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { message } from '@shared/index';
import { useAuth } from '@shared/index';
import {
  type AdminUser,
  type AdminTeam,
  type ProjectLike,
  listUsers,
  listAdminTeams,
  listProjectsForUsers,
} from '../api';
import { useUsersApi } from './useUsers';
import { useTeamsApi } from './useTeams';
import type { RoleCatalog } from '@shared/auth/types';

export interface TeamStats {
  users: number;
  owners: number;
  members: number;
  projects: number;
}

function normalizeOptional(value: string | null): string | null {
  const normalized = String(value || '').trim();
  return normalized || null;
}

function sameId(left: unknown, right: unknown): boolean {
  return left != null && right != null && String(left) === String(right);
}

export function roleOptions(values: readonly string[], catalog?: RoleCatalog | null): { value: string; label: string }[] {
  return values.map((value) => ({ value, label: catalog?.roles.find((role) => role.id === value)?.label || value }));
}

export interface UseUsersPageState {
  users: AdminUser[];
  teams: AdminTeam[];
  projects: ProjectLike[];
  loading: boolean;
  submitting: boolean;
  setSubmitting: (value: boolean) => void;
  reload: () => Promise<void>;
  usersApi: ReturnType<typeof useUsersApi>;
  teamsApi: ReturnType<typeof useTeamsApi>;
  workspaceMode: 'team' | 'global';
  setWorkspaceMode: (value: 'team' | 'global') => void;
  teamStatusFilter: 'active' | 'archived' | 'all';
  setTeamStatusFilter: (value: 'active' | 'archived' | 'all') => void;
  userStatusFilter: 'all' | 'active' | 'disabled';
  setUserStatusFilter: (value: 'all' | 'active' | 'disabled') => void;
  teamRoleFilter: string;
  setTeamRoleFilter: (value: string) => void;
  globalRoleFilter: string;
  setGlobalRoleFilter: (value: string) => void;
  visibleTeams: AdminTeam[];
  selectedTeamId: string | null;
  setSelectedTeamIdFromUrl: (teamId: string | null) => void;
  teamStatsById: Map<string, TeamStats>;
  selectedTeam: AdminTeam | null;
  selectedTeamStats: TeamStats;
  selectedTeamUsers: AdminUser[];
  selectedTeamProjects: ProjectLike[];
  globalUsers: AdminUser[];
  filteredTeamUsers: AdminUser[];
  filteredGlobalUsers: AdminUser[];
  isSelf: (target: AdminUser) => boolean;
  teamOptions: { value: string; label: string }[];
}

export function useUsersPage(): UseUsersPageState {
  const { t } = useTranslation();
  const [searchParams, setSearchParams] = useSearchParams();
  const { user: currentUser, roleCatalog } = useAuth();
  const selectedTeamIdFromUrl = normalizeOptional(searchParams.get('teamId'));

  const [users, setUsers] = useState<AdminUser[]>([]);
  const [teams, setTeams] = useState<AdminTeam[]>([]);
  const [projects, setProjects] = useState<ProjectLike[]>([]);
  const [loading, setLoading] = useState(false);
  const [submitting, setSubmitting] = useState(false);
  const [workspaceMode, setWorkspaceMode] = useState<'team' | 'global'>('team');
  const [teamStatusFilter, setTeamStatusFilter] = useState<'active' | 'archived' | 'all'>('active');
  const [userStatusFilter, setUserStatusFilter] = useState<'all' | 'active' | 'disabled'>('all');
  const [teamRoleFilter, setTeamRoleFilter] = useState<string>('all');
  const [globalRoleFilter, setGlobalRoleFilter] = useState<string>('all');

  const reload = useCallback(async () => {
    setLoading(true);
    try {
      const [usersData, teamsData, projectsData] = await Promise.all([
        listUsers(),
        listAdminTeams(),
        listProjectsForUsers(),
      ]);
      setUsers(Array.isArray(usersData) ? usersData : []);
      setTeams(Array.isArray(teamsData) ? teamsData : []);
      setProjects(Array.isArray(projectsData) ? projectsData : []);
    } catch (err) {
      message.errorFrom(err as Error, t('users.failedLoadUsers'));
    } finally {
      setLoading(false);
    }
  }, [t]);

  const usersApi = useUsersApi(reload);
  const teamsApi = useTeamsApi(reload);

  useEffect(() => {
    reload();
  }, [reload]);

  const visibleTeams = useMemo(
    () =>
      teams.filter((team) =>
        teamStatusFilter === 'all' ? true : team.status === teamStatusFilter,
      ),
    [teamStatusFilter, teams],
  );

  const selectedTeamId = useMemo<string | null>(() => {
    if (visibleTeams.length === 0) {
      return null;
    }
    const requestedTeam = visibleTeams.find((team) => sameId(team.id, selectedTeamIdFromUrl));
    return requestedTeam ? requestedTeam.id : visibleTeams[0]?.id || null;
  }, [selectedTeamIdFromUrl, visibleTeams]);

  useEffect(() => {
    if (teams.length === 0) {
      return;
    }
    const nextParams = new URLSearchParams(searchParams);
    if (selectedTeamId == null) {
      nextParams.delete('teamId');
    } else {
      nextParams.set('teamId', String(selectedTeamId));
    }
    if (nextParams.toString() !== searchParams.toString()) {
      setSearchParams(nextParams, { replace: true });
    }
  }, [selectedTeamId, searchParams, setSearchParams, teams.length]);

  const teamStatsById = useMemo(() => {
    const stats = new Map<string, TeamStats>();
    teams.forEach((team) => {
      stats.set(team.id, { users: 0, owners: 0, members: 0, projects: 0 });
    });
    users.forEach((user) => {
      if (!user.team_id) {
        return;
      }
      const current = stats.get(user.team_id) || { users: 0, owners: 0, members: 0, projects: 0 };
      current.users += 1;
      if (roleCatalog?.roles.find((role) => role.id === user.team_role)?.category === 'owner') {
        current.owners += 1;
      }
      if (roleCatalog?.roles.find((role) => role.id === user.team_role)?.category === 'member') {
        current.members += 1;
      }
      stats.set(user.team_id, current);
    });
    projects.forEach((project) => {
      if (!project.team_id) {
        return;
      }
      const current = stats.get(project.team_id) || { users: 0, owners: 0, members: 0, projects: 0 };
      current.projects += 1;
      stats.set(project.team_id, current);
    });
    return stats;
  }, [projects, teams, users, roleCatalog]);

  const selectedTeam = useMemo(
    () => teams.find((team) => sameId(team.id, selectedTeamId)) || null,
    [selectedTeamId, teams],
  );

  const selectedTeamStats: TeamStats = selectedTeamId
    ? teamStatsById.get(selectedTeamId) || { users: 0, owners: 0, members: 0, projects: 0 }
    : { users: 0, owners: 0, members: 0, projects: 0 };

  const selectedTeamUsers = useMemo(
    () => users.filter((user) => sameId(user.team_id, selectedTeamId) && Boolean(user.team_role)),
    [selectedTeamId, users],
  );

  const globalUsers = useMemo(() => users.filter((user) => Boolean(user.global_role)), [users]);

  const filteredTeamUsers = useMemo(
    () =>
      selectedTeamUsers.filter((user) => {
        const matchesRole = teamRoleFilter === 'all' || user.team_role === teamRoleFilter;
        const matchesStatus =
          userStatusFilter === 'all' || (userStatusFilter === 'active' ? user.enabled : !user.enabled);
        return matchesRole && matchesStatus;
      }),
    [selectedTeamUsers, teamRoleFilter, userStatusFilter],
  );

  const filteredGlobalUsers = useMemo(
    () =>
      globalUsers.filter((user) => {
        const matchesRole = globalRoleFilter === 'all' || user.global_role === globalRoleFilter;
        const matchesStatus =
          userStatusFilter === 'all' || (userStatusFilter === 'active' ? user.enabled : !user.enabled);
        return matchesRole && matchesStatus;
      }),
    [globalRoleFilter, globalUsers, userStatusFilter],
  );

  const selectedTeamProjects = useMemo(
    () => projects.filter((project) => sameId(project.team_id, selectedTeamId)),
    [projects, selectedTeamId],
  );

  const isSelf = useCallback(
    (target: AdminUser) => target.id === currentUser?.id,
    [currentUser?.id],
  );

  const teamOptions = useMemo(
    () =>
      teams.map((team) => ({
        value: team.id,
        label: team.status === 'archived' ? t('users.archivedOption', { name: team.name }) : team.name,
      })),
    [teams, t],
  );

  const setSelectedTeamIdFromUrl = useCallback(
    (teamId: string | null) => {
      setSearchParams(
        (prev) => {
          const next = new URLSearchParams(prev);
          if (teamId == null) {
            next.delete('teamId');
          } else {
            next.set('teamId', String(teamId));
          }
          return next;
        },
        { replace: true },
      );
    },
    [setSearchParams],
  );

  return {
    users,
    teams,
    projects,
    loading,
    submitting,
    setSubmitting,
    reload,
    usersApi,
    teamsApi,
    workspaceMode,
    setWorkspaceMode,
    teamStatusFilter,
    setTeamStatusFilter,
    userStatusFilter,
    setUserStatusFilter,
    teamRoleFilter,
    setTeamRoleFilter,
    globalRoleFilter,
    setGlobalRoleFilter,
    visibleTeams,
    selectedTeamId,
    setSelectedTeamIdFromUrl,
    teamStatsById,
    selectedTeam,
    selectedTeamStats,
    selectedTeamUsers,
    selectedTeamProjects,
    globalUsers,
    filteredTeamUsers,
    filteredGlobalUsers,
    isSelf,
    teamOptions,
  };
}
