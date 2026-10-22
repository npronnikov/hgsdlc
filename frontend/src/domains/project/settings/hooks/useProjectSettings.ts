/**
 * useProjectSettings — state-хук для ProjectSettingsPage.
 * Изолирует load, saveTemplates, saveRepositories, переключение секций.
 *
 * Порт дословный из state-блока pages/ProjectSettings.jsx.
 */

import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Form } from 'antd';
import { useTranslation } from 'react-i18next';
import { message } from '@shared/index';
import {
  type Project,
  type ScmProviderConfig,
  loadProjectSettings,
  updateProject,
  updateProjectPublicationTemplates,
  resetProjectPublicationTemplates,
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
  {
    key: 'Launch profiles',
    titleKey: 'projectSettings.sectionLaunchProfiles',
    descKey: 'projectSettings.descLaunchProfiles',
  },
] as const;

export const REPOSITORIES_SECTION = 'Repositories';
export const COMMIT_TEMPLATES_SECTION = 'Commit message templates';
export const PROJECT_RULES_SECTION = 'Project rules';
export const LAUNCH_PROFILES_SECTION = 'Launch profiles';

export interface TemplateDefaultFlags {
  publish_commit_message_template: boolean;
  publish_pr_title_template: boolean;
  publish_pr_body_template: boolean;
  human_approval_commit_message_template: boolean;
  takeover_snapshot_commit_message_template: boolean;
}

const TEMPLATE_FIELDS = [
  'publish_commit_message_template',
  'publish_pr_title_template',
  'publish_pr_body_template',
  'human_approval_commit_message_template',
  'takeover_snapshot_commit_message_template',
] as const;

type TemplateValues = Record<(typeof TEMPLATE_FIELDS)[number], string>;

function templateValues(source: Record<string, unknown>): TemplateValues {
  return Object.fromEntries(TEMPLATE_FIELDS.map((field) => [field, String(source[field] ?? '')])) as TemplateValues;
}

function templateFlags(source: Record<string, unknown>): TemplateDefaultFlags {
  return {
    publish_commit_message_template: Boolean(source.publish_commit_message_is_default),
    publish_pr_title_template: Boolean(source.publish_pr_title_is_default),
    publish_pr_body_template: Boolean(source.publish_pr_body_is_default),
    human_approval_commit_message_template: Boolean(source.human_approval_commit_message_is_default),
    takeover_snapshot_commit_message_template: Boolean(source.takeover_snapshot_commit_message_is_default),
  };
}

function sameTemplates(left: TemplateValues, right: TemplateValues): boolean {
  return TEMPLATE_FIELDS.every((field) => left[field] === right[field]);
}

export interface ProjectSettingsHook {
  project: Project | null;
  scmProviders: ScmProviderConfig[];
  loading: boolean;
  saving: boolean;
  templateOperationPending: boolean;
  templateResetPending: boolean;
  activeSection: string;
  setActiveSection: (section: string) => void;
  defaultFlags: TemplateDefaultFlags;
  form: ReturnType<typeof Form.useForm>[0];
  repositoryForm: ReturnType<typeof Form.useForm>[0];
  hasRepositoryMismatch: boolean;
  validateRepositoryUrlForProvider: (_rule: unknown, value: string) => Promise<void>;
  revalidateRepositoryUrls: () => void;
  saveTemplates: (values: Record<string, string>) => Promise<void>;
  resetTemplates: () => Promise<void>;
  hasUnsavedTemplateChanges: () => boolean;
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
  const tRef = useRef(t);
  tRef.current = t;
  const [form] = Form.useForm();
  const [repositoryForm] = Form.useForm();
  const [activeSection, setActiveSection] = useState<string>(COMMIT_TEMPLATES_SECTION);
  const [loading, setLoading] = useState(false);
  const [saving, setSaving] = useState(false);
  const [templateOperationPending, setTemplateOperationPending] = useState(false);
  const [templateResetPending, setTemplateResetPending] = useState(false);
  const baselineRef = useRef<TemplateValues | null>(null);
  const operationGenerationRef = useRef(0);
  const activeTemplateOperationRef = useRef(false);
  const mountedRef = useRef(false);
  const projectIdRef = useRef(projectId);
  projectIdRef.current = projectId;
  const [project, setProject] = useState<Project | null>(null);
  const [scmProviders, setScmProviders] = useState<ScmProviderConfig[]>([]);
  const [defaultFlags, setDefaultFlags] = useState<TemplateDefaultFlags>({
    publish_commit_message_template: true,
    publish_pr_title_template: true,
    publish_pr_body_template: true,
    human_approval_commit_message_template: true,
    takeover_snapshot_commit_message_template: true,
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
        const tpl = templateValues(state.templates);
        baselineRef.current = tpl;
        form.setFieldsValue(tpl);
        setDefaultFlags(state.defaultFlags);
      } catch (err) {
        if (isActive && !isActive()) return;
        message.errorFrom(err as Error, tRef.current('projectSettings.failedLoadSettings'));
      } finally {
        if (!isActive || isActive()) {
          setLoading(false);
        }
      }
    },
    [form, repositoryForm],
  );

  useEffect(() => {
    mountedRef.current = true;
    setTemplateOperationPending(false);
    setTemplateResetPending(false);
    setSaving(false);
    if (!projectId) return () => { mountedRef.current = false; operationGenerationRef.current++; };
    let active = true;
    reload(projectId, () => active).catch(() => {
      /* error handled inside */
    });
    return () => {
      active = false;
      mountedRef.current = false;
      operationGenerationRef.current++;
      activeTemplateOperationRef.current = false;
      baselineRef.current = null;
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
      if (!projectId || !mountedRef.current || projectIdRef.current !== projectId || activeTemplateOperationRef.current) return;
      const submitted = templateValues(values);
      const generation = ++operationGenerationRef.current;
      const isCurrent = () => mountedRef.current && projectIdRef.current === projectId
        && operationGenerationRef.current === generation;
      activeTemplateOperationRef.current = true;
      setTemplateOperationPending(true);
      setSaving(true);
      try {
        const saved = await updateProjectPublicationTemplates(projectId, submitted);
        if (!isCurrent()) return;
        baselineRef.current = submitted;
        setDefaultFlags(templateFlags(saved));
        message.success(t('projectSettings.settingsSaved'));
      } catch (err) {
        if (!isCurrent()) return;
        message.errorFrom(err as Error, t('projectSettings.failedSaveSettings'));
      } finally {
        if (isCurrent()) {
          activeTemplateOperationRef.current = false;
          setTemplateOperationPending(false);
          setSaving(false);
        }
      }
    },
    [projectId, t],
  );

  const hasUnsavedTemplateChanges = useCallback(() => {
    const baseline = baselineRef.current;
    return baseline !== null && !sameTemplates(templateValues(form.getFieldsValue([...TEMPLATE_FIELDS])), baseline);
  }, [form]);

  const resetTemplates = useCallback(async () => {
    if (!projectId || !mountedRef.current || projectIdRef.current !== projectId || activeTemplateOperationRef.current) return;
    const captured = templateValues(form.getFieldsValue([...TEMPLATE_FIELDS]));
    const generation = ++operationGenerationRef.current;
    const isCurrent = () => mountedRef.current && projectIdRef.current === projectId
      && operationGenerationRef.current === generation;
    activeTemplateOperationRef.current = true;
    setTemplateOperationPending(true);
    setTemplateResetPending(true);
    try {
      const response = await resetProjectPublicationTemplates(projectId);
      if (!isCurrent()) return;
      const defaults = templateValues(response);
      baselineRef.current = defaults;
      setDefaultFlags(templateFlags(response));
      if (sameTemplates(templateValues(form.getFieldsValue([...TEMPLATE_FIELDS])), captured)) {
        form.setFieldsValue(defaults);
      }
      message.success(t('projectSettings.templatesRestored'));
    } catch (err) {
      if (!isCurrent()) return;
      message.errorFrom(err as Error, t('projectSettings.failedRestoreTemplates'));
    } finally {
      if (isCurrent()) {
        activeTemplateOperationRef.current = false;
        setTemplateOperationPending(false);
        setTemplateResetPending(false);
      }
    }
  }, [form, projectId, t]);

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
    templateOperationPending,
    templateResetPending,
    activeSection,
    setActiveSection,
    defaultFlags,
    form,
    repositoryForm,
    hasRepositoryMismatch,
    validateRepositoryUrlForProvider,
    revalidateRepositoryUrls,
    saveTemplates,
    resetTemplates,
    hasUnsavedTemplateChanges,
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
