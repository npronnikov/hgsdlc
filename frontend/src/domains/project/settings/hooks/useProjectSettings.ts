/**
 * useProjectSettings — state-хук для ProjectSettingsPage.
 * Изолирует load, saveTemplates, saveRepositories, переключение секций.
 *
 * Порт дословный из state-блока pages/ProjectSettings.jsx.
 */

import { useCallback, useEffect, useMemo, useState } from 'react';
import { Form } from 'antd';
import { useTranslation } from 'react-i18next';
import { message } from '@shared/index';
import {
  type Project,
  type ScmProviderConfig,
  loadProjectSettings,
  updateProject,
  updateProjectPublicationTemplates,
} from '../api';
import {
  deriveRepositoryAlias,
  repositoriesForForm,
} from '../../projects/hooks';
import { hasRepositoryProviderMismatch, validateRepositoryMatchesProvider } from '../../lib';

const MAIN_REPOSITORY_ALIAS = 'main';

export const PROJECT_SETTINGS_SECTIONS = [
  {
    key: 'Repositories',
    titleKey: 'projectSettings.sectionRepositories',
    descKey: 'projectSettings.descRepositories',
  },
  {
    key: 'Commit message templates',
    titleKey: 'projectSettings.sectionCommitTemplates',
    descKey: 'projectSettings.descCommitTemplates',
  },
  {
    key: 'Project rules',
    titleKey: 'projectSettings.sectionProjectRules',
    descKey: 'projectSettings.descProjectRules',
  },
] as const;

export const REPOSITORIES_SECTION = 'Repositories';
export const COMMIT_TEMPLATES_SECTION = 'Commit message templates';
export const PROJECT_RULES_SECTION = 'Project rules';

export interface TemplateDefaultFlags {
  publish_commit_message_template: boolean;
  publish_pr_title_template: boolean;
  publish_pr_body_template: boolean;
  human_approval_commit_message_template: boolean;
}

export interface ProjectSettingsHook {
  project: Project | null;
  scmProviders: ScmProviderConfig[];
  loading: boolean;
  saving: boolean;
  activeSection: string;
  setActiveSection: (section: string) => void;
  defaultFlags: TemplateDefaultFlags;
  form: ReturnType<typeof Form.useForm>[0];
  repositoryForm: ReturnType<typeof Form.useForm>[0];
  hasRepositoryMismatch: boolean;
  validateRepositoryUrlForProvider: (_rule: unknown, value: string) => Promise<void>;
  revalidateRepositoryUrls: () => void;
  saveTemplates: (values: Record<string, string>) => Promise<void>;
  saveRepositories: (
    values: { scm_provider_id?: string; repositories: { repo_url?: string }[] },
  ) => Promise<void>;
  reload: (projectId: string) => Promise<void>;
}

export function normalizeRepositories(values: {
  repositories?: { alias?: string; repo_url?: string; default_branch?: string }[];
}): { alias: string; repo_url: string; default_branch: string }[] {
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

export function useProjectSettings(projectId: string | undefined): ProjectSettingsHook {
  const { t } = useTranslation();
  const [form] = Form.useForm();
  const [repositoryForm] = Form.useForm();
  const [activeSection, setActiveSection] = useState<string>(COMMIT_TEMPLATES_SECTION);
  const [loading, setLoading] = useState(false);
  const [saving, setSaving] = useState(false);
  const [project, setProject] = useState<Project | null>(null);
  const [scmProviders, setScmProviders] = useState<ScmProviderConfig[]>([]);
  const [defaultFlags, setDefaultFlags] = useState<TemplateDefaultFlags>({
    publish_commit_message_template: true,
    publish_pr_title_template: true,
    publish_pr_body_template: true,
    human_approval_commit_message_template: true,
  });

  const reload = useCallback(
    async (pid: string, isActive?: () => boolean): Promise<void> => {
      setLoading(true);
      try {
        const state = await loadProjectSettings(pid);
        // Race-guard по образцу v1 (ProjectSettings.jsx:268-312) / useProjectRules:
        // если projectId успел смениться (или компонент размонтировался) за время
        // загрузки — не перезаписываем стейт и поля чужими данными другого проекта.
        if (isActive && !isActive()) return;
        const projectData = state.project;
        setProject(projectData);
        setScmProviders(state.scmProviders);
        repositoryForm.setFieldsValue({
          scm_provider_id: projectData?.scm_provider_id || undefined,
          repositories: repositoriesForForm(projectData),
        });
        const tpl = state.templates as Record<string, string>;
        form.setFieldsValue({
          publish_commit_message_template: tpl?.publish_commit_message_template || '',
          publish_pr_title_template: tpl?.publish_pr_title_template || '',
          publish_pr_body_template: tpl?.publish_pr_body_template || '',
          human_approval_commit_message_template: tpl?.human_approval_commit_message_template || '',
        });
        setDefaultFlags(state.defaultFlags);
      } catch (err) {
        if (isActive && !isActive()) return;
        message.errorFrom(err as Error, t('projectSettings.failedLoadSettings'));
      } finally {
        if (!isActive || isActive()) {
          setLoading(false);
        }
      }
    },
    [form, repositoryForm, t],
  );

  useEffect(() => {
    if (!projectId) return;
    let active = true;
    reload(projectId, () => active).catch(() => {
      /* error handled inside */
    });
    return () => {
      active = false;
    };
  }, [projectId, reload]);

  const selectedRepositoryProviderId = Form.useWatch(
    'scm_provider_id',
    repositoryForm,
  ) as string | undefined;
  const watchedRepositories = Form.useWatch('repositories', repositoryForm) as
    | { repo_url?: string }[]
    | undefined;
  const selectedRepositoryProvider = useMemo(
    () => scmProviders.find((provider) => provider.id === selectedRepositoryProviderId),
    [scmProviders, selectedRepositoryProviderId],
  );
  const hasRepositoryMismatch = useMemo(
    () =>
      hasRepositoryProviderMismatch(
        (watchedRepositories || []).map((r) => ({
          repo_url: r?.repo_url || null,
        })),
        toScmProviderLike(selectedRepositoryProvider),
      ),
    [selectedRepositoryProvider, watchedRepositories],
  );

  const repositoryUrlFieldPathsWithValues = useCallback((): (string | number)[][] => {
    const rows = (repositoryForm.getFieldValue('repositories') as { repo_url?: string }[]) || [];
    return rows
      .map((repository, index) =>
        String(repository?.repo_url || '').trim() ? ['repositories', index, 'repo_url'] : null,
      )
      .filter(Boolean) as (string | number)[][];
  }, [repositoryForm]);

  const revalidateRepositoryUrls = useCallback(() => {
    const paths = repositoryUrlFieldPathsWithValues();
    if (paths.length === 0) {
      return;
    }
    setTimeout(() => {
      repositoryForm.validateFields(paths).catch(() => {});
    }, 0);
  }, [repositoryForm, repositoryUrlFieldPathsWithValues]);

  const validateRepositoryUrlForProvider = useCallback(
    (_: unknown, value: string): Promise<void> => {
      const provider = scmProviders.find(
        (item) => item.id === repositoryForm.getFieldValue('scm_provider_id'),
      );
      const validation = validateRepositoryMatchesProvider(value, toScmProviderLike(provider), t);
      return validation.valid ? Promise.resolve() : Promise.reject(new Error(validation.message));
    },
    [repositoryForm, scmProviders, t],
  );

  useEffect(() => {
    if (activeSection !== REPOSITORIES_SECTION) {
      return;
    }
    revalidateRepositoryUrls();
  }, [activeSection, selectedRepositoryProviderId, revalidateRepositoryUrls]);

  const saveTemplates = useCallback(
    async (values: Record<string, string>) => {
      if (!projectId) return;
      setSaving(true);
      try {
        const saved = await updateProjectPublicationTemplates(projectId, {
          publish_commit_message_template: values.publish_commit_message_template,
          publish_pr_title_template: values.publish_pr_title_template,
          publish_pr_body_template: values.publish_pr_body_template,
          human_approval_commit_message_template: values.human_approval_commit_message_template,
        });
        setDefaultFlags({
          publish_commit_message_template: Boolean(
            (saved as { publish_commit_message_is_default?: boolean }).publish_commit_message_is_default,
          ),
          publish_pr_title_template: Boolean(
            (saved as { publish_pr_title_is_default?: boolean }).publish_pr_title_is_default,
          ),
          publish_pr_body_template: Boolean(
            (saved as { publish_pr_body_is_default?: boolean }).publish_pr_body_is_default,
          ),
          human_approval_commit_message_template: Boolean(
            (saved as { human_approval_commit_message_is_default?: boolean }).human_approval_commit_message_is_default,
          ),
        });
        message.success(t('projectSettings.settingsSaved'));
      } catch (err) {
        message.errorFrom(err as Error, t('projectSettings.failedSaveSettings'));
      } finally {
        setSaving(false);
      }
    },
    [projectId, t],
  );

  const saveRepositories = useCallback(
    async (values: {
      scm_provider_id?: string;
      repositories: { repo_url?: string }[];
    }) => {
      if (!projectId || !project) return;
      const repositories = normalizeRepositories({
        repositories: values.repositories as {
          alias?: string;
          repo_url?: string;
          default_branch?: string;
        }[],
      });
      const primaryRepository = repositories[0];
      setSaving(true);
      try {
        const saved = await updateProject(projectId, {
          name: project.name,
          description: project.description || '',
          repo_url: primaryRepository?.repo_url || '',
          default_branch: primaryRepository?.default_branch || 'main',
          team_id: project.team_id || undefined,
          scm_provider_id: values.scm_provider_id || undefined,
          resource_version: project.resource_version ?? null,
          repositories,
        });
        setProject(saved);
        repositoryForm.setFieldsValue({
          scm_provider_id: saved?.scm_provider_id || undefined,
          repositories: repositoriesForForm(saved),
        });
        message.success(t('projectSettings.repositoriesSaved'));
      } catch (err) {
        message.errorFrom(err as Error, t('projectSettings.failedSaveRepositories'));
      } finally {
        setSaving(false);
      }
    },
    [project, projectId, repositoryForm, t],
  );

  return {
    project,
    scmProviders,
    loading,
    saving,
    activeSection,
    setActiveSection,
    defaultFlags,
    form,
    repositoryForm,
    hasRepositoryMismatch,
    validateRepositoryUrlForProvider,
    revalidateRepositoryUrls,
    saveTemplates,
    saveRepositories,
    reload,
  };
}

function toScmProviderLike(
  provider: ScmProviderConfig | null | undefined,
): { api_base_url?: string; name?: string } | null | undefined {
  if (!provider) return provider;
  return { api_base_url: provider.api_base_url || undefined, name: provider.name };
}
