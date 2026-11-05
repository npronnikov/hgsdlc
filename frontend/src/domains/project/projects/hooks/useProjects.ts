/**
 * useProjects — state-хук для ProjectsPage. Изолирует load, создание/редактирование
 * project и SCM provider helpers. UI — презентационный.
 *
 * Порт дословный из state-блока pages/Projects.jsx.
 */

import { usePermissionModal } from '@shared/rbac/PermissionModal';
import { useCallback, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { canCreateProject, useAuth, canAssignProjectTeam, message, useServerFeedback, type ServerFeedback } from '@shared/index';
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

export interface ProjectsState {
  projects: Project[];
  teams: Team[];
  scmProviders: ScmProviderConfig[];
  loading: boolean;
  submitting: boolean;
  isModalOpen: boolean;
  editingProject: Project | null;
  statusFilter: 'active' | 'inactive';
  canCreate: boolean;
  canAssignTeam: boolean;
  setStatusFilter: (value: 'active' | 'inactive') => void;
  openCreate: () => void;
  openEdit: (project: Project) => void;
  closeModal: () => void;
  submit: (values: ProjectFormValues) => Promise<void>;
  archive: (project: Project) => Promise<void>;
  load: () => Promise<void>;
  /** Персистентная диагностика create/update (сводка + поля). */
  saveFeedback: ServerFeedback;
}

export function useProjects(): ProjectsState {
  const saveFeedback = useServerFeedback();
  const modal = usePermissionModal();
  const { t } = useTranslation();
  const { user } = useAuth();
  const canAssignTeam = canAssignProjectTeam(user);
  const canCreate = Boolean(canCreateProject(user));

  const [projects, setProjects] = useState<Project[]>([]);
  const [teams, setTeams] = useState<Team[]>([]);
  const [scmProviders, setScmProviders] = useState<ScmProviderConfig[]>([]);
  const [loading, setLoading] = useState(false);
  const [submitting, setSubmitting] = useState(false);
  const [isModalOpen, setIsModalOpen] = useState(false);
  const [editingProject, setEditingProject] = useState<Project | null>(null);
  const [statusFilter, setStatusFilter] = useState<'active' | 'inactive'>('active');

  const load = useCallback(async () => {
    setLoading(true);
    try {
      const data = await listProjects();
      setProjects(data);
      const teamsData = await listTeams().catch(() => [] as Team[]);
      setTeams(teamsData);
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
    saveFeedback.clear();
    setEditingProject(null);
    setIsModalOpen(true);
  }, [saveFeedback.clear]);

  const openEdit = useCallback((project: Project) => {
    saveFeedback.clear();
    setEditingProject(project);
    setIsModalOpen(true);
  }, [saveFeedback.clear]);

  const closeModal = useCallback(() => {
    setIsModalOpen(false);
    setEditingProject(null);
    saveFeedback.clear();
  }, [saveFeedback]);

  const submit = useCallback(
    async (values: ProjectFormValues) => {
      const feedbackToken = saveFeedback.begin();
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
          if (!saveFeedback.isCurrent(feedbackToken)) return;
          setProjects((prev) => prev.map((item) => (item.id === response.id ? response : item)));
          message.success(t('projects.projectUpdated'));
        } else {
          const response = await apiCreateProject(payload);
          if (!saveFeedback.isCurrent(feedbackToken)) return;
          setProjects((prev) => [response, ...prev]);
          message.success(t('projects.projectCreated'));
        }
        saveFeedback.clear();
        setIsModalOpen(false);
        setEditingProject(null);
      } catch (err) {
        // черновик формы сохраняется: причина остаётся в сводке и на полях
        if (!saveFeedback.isCurrent(feedbackToken)) return;
        saveFeedback.fail(feedbackToken, err);
        message.errorFrom(err as Error, t('projects.failedSaveProject'));
      } finally {
        setSubmitting(false);
      }
    },
    [editingProject, t, saveFeedback],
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

  return {
    projects,
    teams,
    scmProviders,
    loading,
    submitting,
    isModalOpen,
    editingProject,
    statusFilter,
    canCreate,
    canAssignTeam,
    setStatusFilter,
    openCreate,
    openEdit,
    closeModal,
    submit,
    archive,
    load,
    saveFeedback,
  };
}

/** Отфильтрованный по статусу список (active/inactive). */
export function useFilteredProjects(
  projects: Project[],
  statusFilter: 'active' | 'inactive',
): Project[] {
  return useMemo(
    () =>
      projects.filter((project) =>
        statusFilter === 'active' ? project.status === 'active' : project.status !== 'active',
      ),
    [projects, statusFilter],
  );
}
