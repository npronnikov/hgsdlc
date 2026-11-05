/**
 * useProjectSettings — state-хук для ProjectSettingsPage.
 * Изолирует load, saveTemplates, saveRepositories, переключение секций.
 *
 * Порт дословный из state-блока pages/ProjectSettings.jsx.
 */

import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Form } from 'antd';
import { useTranslation } from 'react-i18next';
import { message, useServerFeedback, createFieldFeedback, type ServerFeedback } from '@shared/index';
import {
  type Project,
  type ScmProviderConfig,
  type ProjectCommitSettings,
  loadProjectSettings,
  updateProject,
  updateProjectPublicationTemplates,
  resetProjectPublicationTemplates,
  updateProjectCommitSettings,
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
  {
    key: 'External Gates',
    titleKey: 'projectSettings.sectionExternalGates',
    descKey: 'projectSettings.descExternalGates',
  },
  {
    key: 'Webhooks',
    titleKey: 'projectSettings.sectionWebhooks',
    descKey: 'projectSettings.descWebhooks',
  },
] as const;

export const REPOSITORIES_SECTION = 'Repositories';
export const COMMIT_TEMPLATES_SECTION = 'Commit message templates';
export const PROJECT_RULES_SECTION = 'Project rules';
export const LAUNCH_PROFILES_SECTION = 'Launch profiles';
export const EXTERNAL_GATES_SECTION = 'External Gates';
export const WEBHOOKS_SECTION = 'Webhooks';

export interface TemplateDefaultFlags {
  publish_commit_message_template: boolean;
  publish_pr_title_template: boolean;
  publish_pr_body_template: boolean;
  human_approval_commit_message_template: boolean;
  takeover_snapshot_commit_message_template: boolean;
  failure_snapshot_commit_message_template: boolean;
}

const TEMPLATE_FIELDS = [
  'publish_commit_message_template',
  'publish_pr_title_template',
  'publish_pr_body_template',
  'human_approval_commit_message_template',
  'takeover_snapshot_commit_message_template',
  'failure_snapshot_commit_message_template',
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
    failure_snapshot_commit_message_template: Boolean(source.failure_snapshot_commit_message_is_default),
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
  commitIdentityMode: ProjectCommitSettings['gate_commit_identity_mode'];
  hasUnsavedCommitSettings: boolean;
  setCommitIdentityMode: (mode: ProjectCommitSettings['gate_commit_identity_mode']) => void;
  authorshipSaving: boolean;
  saveCommitSettings: () => Promise<void>;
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
  isTemplateFieldDirty: (field: keyof TemplateDefaultFlags) => boolean;
  saveRepositories: (
    values: { scm_provider_id?: string; repositories: { repo_url?: string }[] },
  ) => Promise<void>;
  onRulesSaved: (savedProjectId: string, previousVersion: number, savedVersion: number) => void;
  reload: (projectId: string) => Promise<void>;
  /** Персистентная диагностика настроек (сводка) + адаптеры полей двух форм. */
  saveFeedback: ServerFeedback;
  settingsFields: ReturnType<typeof createFieldFeedback>;
  repositoryFields: ReturnType<typeof createFieldFeedback>;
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
  // Персистентная диагностика настроек проекта: сводка + разбор по двум AntD-формам.
  const saveFeedback = useServerFeedback();
  const settingsFields = useMemo(() => createFieldFeedback(form), [form]);
  const repositoryFields = useMemo(() => createFieldFeedback(repositoryForm), [repositoryForm]);
  const [activeSection, setActiveSection] = useState<string>(COMMIT_TEMPLATES_SECTION);
  const [loading, setLoading] = useState(false);
  const [saving, setSaving] = useState(false);
  const [templateOperationPending, setTemplateOperationPending] = useState(false);
  const [templateResetPending, setTemplateResetPending] = useState(false);
  const [commitIdentityMode, setCommitIdentityMode] = useState<ProjectCommitSettings['gate_commit_identity_mode']>('technical');
  const [authorshipSaving, setAuthorshipSaving] = useState(false);
  const commitIdentityBaselineRef = useRef<ProjectCommitSettings['gate_commit_identity_mode']>('technical');
  const activeAuthorshipOperationRef = useRef(false);
  const authorshipGenerationRef = useRef(0);
  const projectRef = useRef<Project | null>(null);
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
    failure_snapshot_commit_message_template: true,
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
        if (!projectData || typeof projectData.resource_version !== 'number'
          || projectData.resource_version !== state.commitSettings.resource_version) {
          throw new Error('Project and commit settings resource_version mismatch');
        }
        const incomingVersion = projectData.resource_version;
        const currentProject = projectRef.current;
        if (currentProject?.id === pid && (currentProject.resource_version ?? -1) > incomingVersion) return;
        projectRef.current = projectData;
        setProject(projectData);
        commitIdentityBaselineRef.current = state.commitSettings.gate_commit_identity_mode;
        setCommitIdentityMode(state.commitSettings.gate_commit_identity_mode);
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
    setAuthorshipSaving(false);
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
      activeAuthorshipOperationRef.current = false;
      authorshipGenerationRef.current++;
      baselineRef.current = null;
      projectRef.current = null;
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
      const feedbackToken = saveFeedback.begin();
      setTemplateOperationPending(true);
      setSaving(true);
      try {
        const saved = await updateProjectPublicationTemplates(projectId, submitted);
        if (!isCurrent()) return;
        baselineRef.current = submitted;
        setDefaultFlags(templateFlags(saved));
        saveFeedback.clear();
        message.success(t('projectSettings.settingsSaved'));
      } catch (err) {
        if (!isCurrent() || !saveFeedback.isCurrent(feedbackToken)) return;
        saveFeedback.fail(feedbackToken, err);
        settingsFields.apply(err);
        message.errorFrom(err as Error, t('projectSettings.failedSaveSettings'));
      } finally {
        if (isCurrent()) {
          activeTemplateOperationRef.current = false;
          setTemplateOperationPending(false);
          setSaving(false);
        }
      }
    },
    [projectId, t, saveFeedback, settingsFields],
  );

  const hasUnsavedTemplateChanges = useCallback(() => {
    const baseline = baselineRef.current;
    return baseline !== null && !sameTemplates(templateValues(form.getFieldsValue([...TEMPLATE_FIELDS])), baseline);
  }, [form]);

  const isTemplateFieldDirty = useCallback((field: keyof TemplateDefaultFlags) => {
    const baseline = baselineRef.current;
    return baseline !== null && form.getFieldValue(field) !== baseline[field];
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
    const feedbackToken = saveFeedback.begin();
    try {
      const response = await resetProjectPublicationTemplates(projectId);
      if (!isCurrent()) return;
      const defaults = templateValues(response);
      baselineRef.current = defaults;
      setDefaultFlags(templateFlags(response));
      if (sameTemplates(templateValues(form.getFieldsValue([...TEMPLATE_FIELDS])), captured)) {
        form.setFieldsValue(defaults);
      }
      saveFeedback.clear();
      message.success(t('projectSettings.templatesRestored'));
    } catch (err) {
      if (!isCurrent() || !saveFeedback.isCurrent(feedbackToken)) return;
      saveFeedback.fail(feedbackToken, err);
      settingsFields.apply(err);
      message.errorFrom(err as Error, t('projectSettings.failedRestoreTemplates'));
    } finally {
      if (isCurrent()) {
        activeTemplateOperationRef.current = false;
        setTemplateOperationPending(false);
        setTemplateResetPending(false);
      }
    }
  }, [form, projectId, t, saveFeedback, settingsFields]);

  const saveCommitSettings = useCallback(async () => {
    if (!projectId || !mountedRef.current || projectIdRef.current !== projectId || activeAuthorshipOperationRef.current) return;
    const currentProject = projectRef.current;
    if (!currentProject || currentProject.resource_version == null) return;
    const submitted = commitIdentityMode;
    if (submitted === commitIdentityBaselineRef.current) return;
    const generation = ++authorshipGenerationRef.current;
    const isCurrent = () => mountedRef.current && projectIdRef.current === projectId
      && authorshipGenerationRef.current === generation;
    activeAuthorshipOperationRef.current = true;
    setAuthorshipSaving(true);
    const feedbackToken = saveFeedback.begin();
    try {
      const saved = await updateProjectCommitSettings(projectId, {
        gate_commit_identity_mode: submitted,
        resource_version: currentProject.resource_version,
      });
      if (!isCurrent()) return;
      commitIdentityBaselineRef.current = saved.gate_commit_identity_mode;
      setCommitIdentityMode((draft) => draft === submitted ? saved.gate_commit_identity_mode : draft);
      const latest = projectRef.current;
      if (latest && saved.resource_version > (latest.resource_version ?? -1)) {
        projectRef.current = { ...latest, resource_version: saved.resource_version };
        setProject(projectRef.current);
      }
      saveFeedback.clear();
      message.success(tRef.current('projectSettings.commitSettingsSaved'));
    } catch (err) {
      if (isCurrent()) {
        saveFeedback.fail(feedbackToken, err);
        message.errorFrom(err as Error, tRef.current('projectSettings.failedSaveCommitSettings'));
      }
    } finally {
      if (isCurrent()) {
        activeAuthorshipOperationRef.current = false;
        setAuthorshipSaving(false);
      }
    }
  }, [commitIdentityMode, projectId, saveFeedback]);

  const onRulesSaved = useCallback((savedProjectId: string, previousVersion: number, savedVersion: number) => {
    const currentProject = projectRef.current;
    if (!mountedRef.current || projectIdRef.current !== savedProjectId
      || currentProject?.id !== savedProjectId
      || currentProject.resource_version !== previousVersion
      || savedVersion <= previousVersion) return;
    projectRef.current = { ...currentProject, resource_version: savedVersion };
    setProject(projectRef.current);
  }, []);

  const saveRepositories = useCallback(
    async (values: {
      scm_provider_id?: string;
      repositories: { repo_url?: string }[];
    }) => {
      const currentProject = projectRef.current;
      if (!projectId || !currentProject || projectIdRef.current !== projectId) return;
      const repositories = normalizeRepositories({
        repositories: values.repositories as {
          alias?: string;
          repo_url?: string;
          default_branch?: string;
        }[],
      });
      const primaryRepository = repositories[0];
      const feedbackToken = saveFeedback.begin();
      setSaving(true);
      try {
        const saved = await updateProject(projectId, {
          name: currentProject.name,
          description: currentProject.description || '',
          repo_url: primaryRepository?.repo_url || '',
          default_branch: primaryRepository?.default_branch || 'main',
          team_id: currentProject.team_id || undefined,
          scm_provider_id: values.scm_provider_id || undefined,
          resource_version: currentProject.resource_version ?? null,
          repositories,
        });
        if (!mountedRef.current || projectIdRef.current !== projectId) return;
        if ((saved.resource_version ?? -1) >= (projectRef.current?.resource_version ?? -1)) {
          projectRef.current = saved;
          setProject(saved);
        }
        repositoryForm.setFieldsValue({
          scm_provider_id: saved?.scm_provider_id || undefined,
          repositories: repositoriesForForm(saved),
        });
        saveFeedback.clear();
        repositoryFields.clearAll();
        message.success(t('projectSettings.repositoriesSaved'));
      } catch (err) {
        if (mountedRef.current && projectIdRef.current === projectId && saveFeedback.isCurrent(feedbackToken)) {
          saveFeedback.fail(feedbackToken, err);
          repositoryFields.apply(err);
          message.errorFrom(err as Error, t('projectSettings.failedSaveRepositories'));
        }
      } finally {
        if (mountedRef.current && projectIdRef.current === projectId) setSaving(false);
      }
    },
    [projectId, repositoryForm, t, saveFeedback, repositoryFields],
  );

  return {
    project,
    scmProviders,
    loading,
    saving,
    templateOperationPending,
    templateResetPending,
    commitIdentityMode,
    hasUnsavedCommitSettings: commitIdentityMode !== commitIdentityBaselineRef.current,
    setCommitIdentityMode,
    authorshipSaving,
    saveCommitSettings,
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
    isTemplateFieldDirty,
    saveRepositories,
    onRulesSaved,
    reload,
    saveFeedback,
    settingsFields,
    repositoryFields,
  };
}

function toScmProviderLike(
  provider: ScmProviderConfig | null | undefined,
): { api_base_url?: string; name?: string } | null | undefined {
  if (!provider) return provider;
  return { api_base_url: provider.api_base_url || undefined, name: provider.name };
}
