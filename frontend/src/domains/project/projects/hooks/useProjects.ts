/**
 * useProjects — state-хук для ProjectsPage. Изолирует load, создание/редактирование
 * project и SCM provider helpers. UI — презентационный.
 *
 * Порт дословный из state-блока pages/Projects.jsx.
 */

import { usePermissionModal } from '@shared/rbac/PermissionModal';
import { useCallback, useEffect, useMemo, useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { canCreateProject, useAuth, canAssignProjectTeam, message } from '@shared/index';
import {
  type Project,
  type Team,
  type ScmProviderConfig,
  type CreateProjectPayload,
  type UpdateProjectPayload,
  listProjects,
  listTeams,
  listScmProviderConfigs,
  createProject as apiCreateProject,
  updateProject as apiUpdateProject,
  archiveProject as apiArchiveProject,
  restoreProject as apiRestoreProject,
} from '../api';

const MAIN_REPOSITORY_ALIAS = 'main';

export interface RepositoryFormRow {
  alias?: string;
  repo_url?: string;
  default_branch?: string;
}

export interface ProjectFormValues {
  name?: string;
  description?: string;
  scm_provider_id?: string;
  team_id?: string;
  repositories?: RepositoryFormRow[];
}

export function deriveRepositoryAlias(repoUrl: string): string {
  const normalized = String(repoUrl || '').trim().replace(/\\/g, '/');
  const tail = normalized.split(/[/:]/).filter(Boolean).pop() || '';
  return tail
    .replace(/\.git$/i, '')
    .replace(/[^A-Za-z0-9._-]/g, '-')
    .replace(/^-+|-+$/g, '');
}

export function repositoriesForForm(project: Partial<Project> | null): RepositoryFormRow[] {
  const repositories =
    Array.isArray(project?.repositories) && project.repositories.length > 0
      ? project.repositories
      : [
          {
            alias: MAIN_REPOSITORY_ALIAS,
            repo_url: '',
            default_branch: 'main',
          },
        ];
  return repositories.map((repository, index) => ({
    alias: repository.alias || (index === 0 ? MAIN_REPOSITORY_ALIAS : ''),
    repo_url: repository.repo_url || '',
    default_branch: repository.default_branch || 'main',
  }));
}

export interface ProjectRepositoryCard {
  alias: string;
  repo_url: string;
  default_branch: string;
}

export function repositoriesForCard(project: Partial<Project> | null): ProjectRepositoryCard[] {
  const repositories = Array.isArray(project?.repositories) ? project.repositories : [];
  return repositories
    .map((repository, index) => ({
      alias: repository.alias || (index === 0 ? MAIN_REPOSITORY_ALIAS : `repo-${index + 1}`),
      repo_url: repository.repo_url || '',
      default_branch: repository.default_branch || 'main',
    }))
    .filter((repository) => repository.repo_url);
}

export function normalizeRepositories(values: ProjectFormValues): {
  alias: string;
  repo_url: string;
  default_branch: string;
}[] {
  const rows = Array.isArray(values.repositories) ? values.repositories : [];
  return rows
    .map((repository) => {
      const repoUrl = repository?.repo_url?.trim() || '';
      const derivedAlias = deriveRepositoryAlias(repoUrl) || MAIN_REPOSITORY_ALIAS;
      return {
        alias: repository?.alias?.trim() || derivedAlias,
        repo_url: repoUrl,
        default_branch: repository?.default_branch?.trim() || 'main',
      };
    })
    .filter((repository) => repository.repo_url);
}

export type ProjectStatusFilter = 'active' | 'inactive';

export interface ProjectFilters {
  /** Подстрока без учёта регистра: имя, описание, алиас или адрес репозитория. */
  search: string;
  teamId: string | null;
  status: ProjectStatusFilter;
}

export function emptyProjectFilters(): ProjectFilters {
  return { search: '', teamId: null, status: 'active' };
}

export function parseProjectFilters(params: URLSearchParams): ProjectFilters {
  return {
    search: params.get('q') ?? '',
    teamId: params.get('team') || null,
    status: params.get('status') === 'inactive' ? 'inactive' : 'active',
  };
}

/**
 * Значения по умолчанию в адрес не пишутся, чтобы ссылка оставалась короткой.
 * Пробелы в поиске сохраняются как есть, иначе между словами нельзя поставить пробел.
 */
export function projectFilterParams(filters: ProjectFilters): URLSearchParams {
  const params = new URLSearchParams();
  if (filters.search) params.set('q', filters.search);
  if (filters.teamId) params.set('team', filters.teamId);
  if (filters.status !== 'active') params.set('status', filters.status);
  return params;
}

/**
 * Команда из адреса, которой у пользователя нет (например, ссылка от администратора), не сужает
 * список: иначе фильтр показывал бы голый идентификатор и пустой результат. Пока команды не
 * загружены (knownTeamIds === null), идентификатор остаётся как есть — после загрузки адрес
 * пересматривается. Пустой набор после ошибки запроса считается загруженным: фильтр по команде
 * тогда скрыт, и оставлять его в действии значило бы показать пустой список без видимой причины.
 */
export function resolveProjectFilters(filters: ProjectFilters, knownTeamIds: ReadonlySet<string> | null): ProjectFilters {
  if (filters.teamId === null || knownTeamIds === null || knownTeamIds.has(filters.teamId)) {
    return filters;
  }
  return { ...filters, teamId: null };
}

export function matchesProjectFilters(project: Project, filters: ProjectFilters): boolean {
  if (filters.status === 'active' ? project.status !== 'active' : project.status === 'active') {
    return false;
  }
  if (filters.teamId && project.team_id !== filters.teamId) {
    return false;
  }
  const query = filters.search.trim().toLowerCase();
  if (!query) {
    return true;
  }
  const repositories = Array.isArray(project.repositories) ? project.repositories : [];
  const searchable = [
    project.name ?? '',
    project.description ?? '',
    ...repositories.flatMap((repository) => [repository?.alias ?? '', repository?.repo_url ?? '']),
  ];
  return searchable.some((value) => String(value).toLowerCase().includes(query));
}

export interface ProjectsState {
  projects: Project[];
  teams: Team[];
  scmProviders: ScmProviderConfig[];
  loading: boolean;
  submitting: boolean;
  isModalOpen: boolean;
  editingProject: Project | null;
  /** Единственный источник — адрес страницы: фильтры переживают перезагрузку и делятся ссылкой. */
  filters: ProjectFilters;
  /** Команды получены (возможно, пустые после ошибки): чужой идентификатор в адресе больше не действует. */
  teamsLoaded: boolean;
  canCreate: boolean;
  canAssignTeam: boolean;
  setFilters: (next: ProjectFilters | ((prev: ProjectFilters) => ProjectFilters)) => void;
  openCreate: () => void;
  openEdit: (project: Project) => void;
  closeModal: () => void;
  submit: (values: ProjectFormValues) => Promise<void>;
  archive: (project: Project) => Promise<void>;
  restore: (project: Project) => Promise<void>;
  load: () => Promise<void>;
}

export function useProjects(): ProjectsState {
  const modal = usePermissionModal();
  const { t } = useTranslation();
  const { user } = useAuth();
  const canAssignTeam = canAssignProjectTeam(user);
  const canCreate = Boolean(canCreateProject(user));

  const [projects, setProjects] = useState<Project[]>([]);
  const [teams, setTeams] = useState<Team[]>([]);
  // true и после ошибки запроса: «команды известны» и «команды ещё не загружены» — разные состояния
  const [teamsLoaded, setTeamsLoaded] = useState(false);
  const [scmProviders, setScmProviders] = useState<ScmProviderConfig[]>([]);
  const [loading, setLoading] = useState(false);
  const [submitting, setSubmitting] = useState(false);
  const [isModalOpen, setIsModalOpen] = useState(false);
  const [editingProject, setEditingProject] = useState<Project | null>(null);
  const [searchParams, setSearchParams] = useSearchParams();
  const knownTeamIds = useMemo(
    () => (teamsLoaded ? new Set(teams.map((team) => team.id)) : null),
    [teams, teamsLoaded],
  );
  const filters = useMemo(
    () => resolveProjectFilters(parseProjectFilters(searchParams), knownTeamIds),
    [searchParams, knownTeamIds],
  );

  const setFilters = useCallback<ProjectsState['setFilters']>((next) => {
    setSearchParams(
      (prev) => projectFilterParams(
        typeof next === 'function'
          ? next(resolveProjectFilters(parseProjectFilters(prev), knownTeamIds))
          : next,
      ),
      { replace: true },
    );
  }, [setSearchParams, knownTeamIds]);

  const load = useCallback(async () => {
    setLoading(true);
    try {
      const data = await listProjects();
      setProjects(data);
      const teamsData = await listTeams().catch(() => [] as Team[]);
      setTeams(teamsData);
      setTeamsLoaded(true);
      const providersData = await listScmProviderConfigs().catch(() => [] as ScmProviderConfig[]);
      setScmProviders(providersData);
    } catch (err) {
      message.errorFrom(err as Error, t('projects.failedLoadProjects'));
    } finally {
      setLoading(false);
    }
  }, [t]);

  useEffect(() => {
    load();
  }, [load]);

  const openCreate = useCallback(() => {
    setEditingProject(null);
    setIsModalOpen(true);
  }, []);

  const openEdit = useCallback((project: Project) => {
    setEditingProject(project);
    setIsModalOpen(true);
  }, []);

  const closeModal = useCallback(() => {
    setIsModalOpen(false);
    setEditingProject(null);
  }, []);

  const submit = useCallback(
    async (values: ProjectFormValues) => {
      setSubmitting(true);
      try {
        const repositories = normalizeRepositories(values);
        const primaryRepository = repositories[0];
        const payload: CreateProjectPayload = {
          name: (values.name || '').trim(),
          description: (values.description || '').trim(),
          repo_url: primaryRepository?.repo_url || '',
          default_branch: primaryRepository?.default_branch || 'main',
          team_id: values.team_id || undefined,
          scm_provider_id: values.scm_provider_id || undefined,
          repositories,
        };

        if (editingProject) {
          const updatePayload: UpdateProjectPayload = {
            ...payload,
            resource_version: editingProject.resource_version ?? null,
          };
          const response = await apiUpdateProject(editingProject.id, updatePayload);
          setProjects((prev) => prev.map((item) => (item.id === response.id ? response : item)));
          message.success(t('projects.projectUpdated'));
        } else {
          const response = await apiCreateProject(payload);
          setProjects((prev) => [response, ...prev]);
          message.success(t('projects.projectCreated'));
        }
        setIsModalOpen(false);
        setEditingProject(null);
      } catch (err) {
        message.errorFrom(err as Error, t('projects.failedSaveProject'));
      } finally {
        setSubmitting(false);
      }
    },
    [editingProject, t],
  );

  const archive = useCallback(
    async (project: Project) => {
      modal.confirm({
        title: t('projects.markInactiveTitle', { name: project.name }),
        content: t('projects.markInactiveContent'),
        okText: t('projects.markInactive'),
        okButtonProps: { danger: true },
        cancelText: t('common.cancel'),
        onOk: async () => {
          try {
            await apiArchiveProject(project.id);
            setProjects((prev) =>
              prev.map((item) =>
                item.id === project.id ? { ...item, status: 'archived' } : item,
              ),
            );
            message.success(t('projects.projectMarkedInactive'));
          } catch (err) {
            message.errorFrom(err as Error, t('projects.failedMarkInactive'));
          }
        },
      });
    },
    [modal, t],
  );

  const restore = useCallback(async (project: Project) => {
    try {
      const restored = await apiRestoreProject(project.id);
      setProjects((prev) => prev.map((item) => (item.id === restored.id ? restored : item)));
      message.success(t('projects.projectRestored'));
    } catch (err) {
      message.errorFrom(err as Error, t('projects.failedRestoreProject'));
    }
  }, [t]);

  return {
    projects,
    teams,
    scmProviders,
    loading,
    submitting,
    isModalOpen,
    editingProject,
    filters,
    teamsLoaded,
    canCreate,
    canAssignTeam,
    setFilters,
    openCreate,
    openEdit,
    closeModal,
    submit,
    archive,
    restore,
    load,
  };
}

/** Список, суженный текущими фильтрами. */
export function useFilteredProjects(projects: Project[], filters: ProjectFilters): Project[] {
  return useMemo(
    () => projects.filter((project) => matchesProjectFilters(project, filters)),
    [projects, filters],
  );
}
