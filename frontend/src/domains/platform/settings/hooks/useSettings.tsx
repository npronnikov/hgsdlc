/**
 * useSettings — state hook для SettingsPage.
 * Дословный порт логики load/handleSave/runRepair/openProviderModal/...
 * из pages/Settings.jsx (function Settings).
 *
 * Form instance пробрасывается снаружи (createHook(form) —lazy),
 * чтобы избежать глобал-объектов.
 */

import { usePermissionModal } from '@shared/rbac/PermissionModal';
import { useCallback, useEffect, useMemo, useState } from 'react';
import type { FormInstance } from 'antd';
import { useTranslation } from 'react-i18next';
import { createFieldFeedback, isFormValidationError, message, useServerFeedback } from '@shared/index';
import type { ServerFeedback } from '@shared/index';
import {
  createScmProvider,
  deleteScmProvider,
  getAcpStatus,
  getAgentLaunchCommand,
  getRuntimeSettings,
  listProjectsForProviderUsage,
  listScmProviderConfigs,
  repairCatalog,
  updateCatalogSettings,
  updateRuntimeSettings,
  updateScmProvider,
} from '../api';
import {
  defaultAgentLaunchCommand,
  defaultAgentSettingsJsonTemplate,
  defaultSettingsFormValues,
  runtimeDataToFormValues,
} from '../lib';
import type {
  AcpStatus,
  ProviderFormValues,
  ScmProviderConfig,
  ScmProviderOption,
  SettingsFormValues,
} from '../model';


export interface UseSettingsResult {
  loading: boolean;
  saving: boolean;
  initialValues: SettingsFormValues | null;
  scmProviderOptions: ScmProviderOption[];
  scmProviderConfigs: ScmProviderConfig[];
  acpStatus: AcpStatus | null;
  codingAgentValue: string;
  agentSettingsDefaults: string;
  commandAgent: string | null;
  isReadOnlySettings: boolean;
  repairModalOpen: boolean;
  setRepairModalOpen: (open: boolean) => void;
  providerModalOpen: boolean;
  setProviderModalOpen: (open: boolean) => void;
  editingProvider: ScmProviderConfig | null;
  setEditingProvider: (provider: ScmProviderConfig | null) => void;
  deleteProviderTarget: ScmProviderConfig | null;
  deleteProviderUsage: { projects: { id: string; name?: string }[]; catalog: boolean };
  deleteProviderLoading: boolean;
  /** Персистентная обратная связь сохранения настроек/провайдеров (тост + summary + поля). */
  saveFeedback: ServerFeedback;
  load: () => Promise<void>;
  handleCodingAgentChange: (value: string) => void;
  handleSaveRuntime: () => Promise<void>;
  handleSaveCatalog: () => Promise<void>;
  runRepair: (mode: string) => Promise<void>;
  openProviderModal: (provider: ScmProviderConfig | null) => void;
  submitProvider: (values: ProviderFormValues) => Promise<void>;
  openDeleteProviderModal: (provider: ScmProviderConfig) => Promise<void>;
  cancelDeleteProvider: () => void;
  confirmDeleteProvider: () => Promise<void>;
  loadAgentCommandDefaults: () => void;
  loadAgentSettingsDefaults: () => void;
  setFormInstance: (form: FormInstance<SettingsFormValues> | null) => void;
}

export function useSettings(isReadOnlySettings: boolean): UseSettingsResult {
  const modal = usePermissionModal(!isReadOnlySettings);
  const { t } = useTranslation();
  const [formInstance, setFormInstance] = useState<FormInstance<SettingsFormValues> | null>(null);
  const saveFeedback = useServerFeedback();
  // Серверные ошибки полей основной формы настроек; черновик сохраняется
  const settingsFieldFeedback = useMemo(
    () => (formInstance ? createFieldFeedback(formInstance) : null),
    [formInstance],
  );
  useEffect(() => {
    const adapter = settingsFieldFeedback;
    if (!adapter) return;
    if (saveFeedback.summaryError) {
      adapter.apply(saveFeedback.summaryError);
    } else {
      adapter.clearAll();
    }
  }, [settingsFieldFeedback, saveFeedback.summaryError]);
  const [loading, setLoading] = useState(true);
  const [saving, setSaving] = useState(false);
  const [initialValues, setInitialValues] = useState<SettingsFormValues | null>(null);
  const [scmProviderOptions, setScmProviderOptions] = useState<ScmProviderOption[]>([]);
  const [scmProviderConfigs, setScmProviderConfigs] = useState<ScmProviderConfig[]>([]);
  const [acpStatus, setAcpStatus] = useState<AcpStatus | null>(null);
  const [codingAgentValue, setCodingAgentValue] = useState<string>('qwen');
  const [commandAgent, setCommandAgent] = useState<string | null>(null);
  const [agentSettingsDefaults, setAgentSettingsDefaults] = useState<string>(
    defaultAgentSettingsJsonTemplate('qwen'),
  );
  const [repairModalOpen, setRepairModalOpen] = useState(false);
  const [providerModalOpen, setProviderModalOpen] = useState(false);
  const [editingProvider, setEditingProvider] = useState<ScmProviderConfig | null>(null);
  const [deleteProviderTarget, setDeleteProviderTarget] = useState<ScmProviderConfig | null>(null);
  const [deleteProviderUsage, setDeleteProviderUsage] = useState<{
    projects: { id: string; name?: string }[];
    catalog: boolean;
  }>({ projects: [], catalog: false });
  const [deleteProviderLoading, setDeleteProviderLoading] = useState(false);

  const load = useCallback(async () => {
    setLoading(true);
    try {
      const data = await getRuntimeSettings();
      void getAcpStatus().then(setAcpStatus);
      const configuredProviders = await listScmProviderConfigs();
      const values = runtimeDataToFormValues(data);
      setInitialValues(values);
      setScmProviderOptions(Array.isArray(data?.scm_providers) ? data.scm_providers : []);
      setScmProviderConfigs(configuredProviders);
      setCommandAgent(values.coding_agent);
      setCodingAgentValue(values.coding_agent);
      setAgentSettingsDefaults(
        data?.agent_settings_json_template ||
          defaultAgentSettingsJsonTemplate(values.coding_agent),
      );
      formInstance?.setFieldsValue(values);
    } catch (err) {
      message.errorFrom(err as Error, t('settingsPage.failedLoadSettings'));
      const fallback = defaultSettingsFormValues('qwen');
      setInitialValues(fallback);
      setScmProviderOptions([]);
      setScmProviderConfigs([]);
      setCommandAgent('qwen');
      setCodingAgentValue('qwen');
      setAgentSettingsDefaults(defaultAgentSettingsJsonTemplate('qwen'));
      formInstance?.setFieldsValue(fallback);
    } finally {
      setLoading(false);
    }
  }, [formInstance, t]);

  useEffect(() => {
    void load();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  // Reload once formInstance becomes available.
  useEffect(() => {
    if (formInstance && initialValues) {
      formInstance.setFieldsValue(initialValues);
    }
  }, [formInstance, initialValues]);

  // Load agent launch command + settings json template when codingAgentValue changes
  useEffect(() => {
    let active = true;
    const loadAgentCommand = async (): Promise<void> => {
      if (!codingAgentValue || !initialValues) return;
      if (codingAgentValue === commandAgent) return;
      try {
        const data = await getAgentLaunchCommand(codingAgentValue);
        if (!active) return;
        formInstance?.setFieldValue(
          'agent_launch_command',
          data?.agent_launch_command || defaultAgentLaunchCommand(codingAgentValue),
        );
        formInstance?.setFieldValue(
          'agent_settings_json',
          typeof data?.agent_settings_json === 'string' ? data.agent_settings_json : '',
        );
        formInstance?.setFieldValue(
          'agent_settings_json_enabled',
          Boolean(data?.agent_settings_json_enabled),
        );
        setAgentSettingsDefaults(
          data?.agent_settings_json_template ||
            defaultAgentSettingsJsonTemplate(codingAgentValue),
        );
        setCommandAgent(
          String(data?.coding_agent || codingAgentValue).trim().toLowerCase(),
        );
      } catch (err) {
        if (!active) return;
        formInstance?.setFieldValue(
          'agent_launch_command',
          defaultAgentLaunchCommand(codingAgentValue),
        );
        formInstance?.setFieldValue('agent_settings_json', '');
        formInstance?.setFieldValue('agent_settings_json_enabled', false);
        setAgentSettingsDefaults(defaultAgentSettingsJsonTemplate(codingAgentValue));
        setCommandAgent(String(codingAgentValue).trim().toLowerCase());
        message.errorFrom(err as Error, t('settingsPage.failedLoadAgentCommands'));
      }
    };
    void loadAgentCommand();
    return () => {
      active = false;
    };
  }, [codingAgentValue, commandAgent, formInstance, initialValues, t]);

  const handleCodingAgentChange = useCallback((value: string) => {
    setCodingAgentValue(value);
  }, []);

  const handleSaveRuntime = useCallback(async () => {
    if (isReadOnlySettings || !formInstance) return;
    const feedbackToken = saveFeedback.begin();
    setSaving(true);
    try {
      const values = await formInstance.validateFields();
      const agent = values.coding_agent || 'qwen';
      await updateRuntimeSettings({
        ...values,
        coding_agent: agent,
        agent_launch_command: values.agent_launch_command || defaultAgentLaunchCommand(agent),
      });
      saveFeedback.clear();
      message.success(t('settingsPage.settingsSaved'));
    } catch (err) {
      if (isFormValidationError(err)) return;
      saveFeedback.fail(feedbackToken, err);
      message.errorFrom(err as Error, t('settingsPage.failedSaveSettings'));
    } finally {
      setSaving(false);
    }
  }, [formInstance, isReadOnlySettings, saveFeedback, t]);

  const handleSaveCatalog = useCallback(async () => {
    if (isReadOnlySettings || !formInstance) return;
    const feedbackToken = saveFeedback.begin();
    setSaving(true);
    try {
      const values = await formInstance.validateFields();
      await updateCatalogSettings({
        catalog_repo_url: values.catalog_repo_url,
        catalog_default_branch: values.catalog_default_branch,
        catalog_verify_checksum: values.catalog_verify_checksum,
        catalog_scm_provider_id: values.catalog_scm_provider_id || undefined,
        local_git_username: values.local_git_username,
        local_git_email: values.local_git_email,
      });
      saveFeedback.clear();
      message.success(t('settingsPage.settingsSaved'));
    } catch (err) {
      if (isFormValidationError(err)) return;
      saveFeedback.fail(feedbackToken, err);
      message.errorFrom(err as Error, t('settingsPage.failedSaveSettings'));
    } finally {
      setSaving(false);
    }
  }, [formInstance, isReadOnlySettings, saveFeedback, t]);

  const runRepair = useCallback(
    async (mode: string) => {
      if (isReadOnlySettings) return;
      try {
        setSaving(true);
        const result = await repairCatalog(mode);
        const summary = [
          `${t('settingsPage.repairStatusLabel')}: ${result?.status || t('common.unknown')}`,
          `${t('settingsPage.repairModeLabel')}: ${result?.mode || t('common.unknown')}`,
          t('settingsPage.repairScannedSummary', {
            skills: result?.scanned_skills ?? 0,
            subagents: result?.scanned_subagents ?? 0,
            flows: result?.scanned_flows ?? 0,
          }),
          t('settingsPage.repairMergeSummary', {
            inserted: result?.inserted ?? 0,
            updated: result?.updated ?? 0,
            skipped: result?.skipped ?? 0,
          }),
        ];
        const status = String(result?.status || '').toLowerCase();
        const errors = Array.isArray(result?.errors) ? result.errors : [];
        setRepairModalOpen(false);
        if (status === 'failed') {
          message.error(result?.message || t('settingsPage.catalogRepairFailed'));
        } else if (errors.length > 0 || status === 'completed_with_errors') {
          // O02: весь возвращённый список ошибок доступен (скролл без усечения);
          // частичный результат отличается от полного успеха (warning ≠ success).
          const errorList = errors
            .map((e) => `- ${e.path}: ${e.code && e.code !== 'validation_failed' ? `[${e.code}] ` : ''}${e.message}`)
            .join('\n');
          modal.warning({
            title: t('settingsPage.catalogRepairCompletedWithErrors'),
            width: 880,
            content: (
              <div>
                <div>{summary.join(' | ')}</div>
                <pre style={{ whiteSpace: 'pre-wrap', marginTop: 12, maxHeight: 320, overflow: 'auto' }}>
                  {errorList}
                </pre>
              </div>
            ),
          });
        } else if (status === 'running') {
          message.warning(result?.message || t('settingsPage.catalogRepairAlreadyRunning'));
        } else {
          message.success(result?.message || t('settingsPage.catalogRepairCompleted'));
        }
      } catch (err) {
        message.errorFrom(err as Error, t('settingsPage.failedRepairCatalog'));
      } finally {
        setSaving(false);
      }
    },
    [isReadOnlySettings, modal, t],
  );

  const openProviderModal = useCallback((provider: ScmProviderConfig | null) => {
    setEditingProvider(provider);
    setProviderModalOpen(true);
  }, []);

  const submitProvider = useCallback(
    async (values: ProviderFormValues) => {
      if (isReadOnlySettings) return;
      const feedbackToken = saveFeedback.begin();
      try {
        const saved = editingProvider
          ? await updateScmProvider(
              editingProvider.id,
              values,
              Boolean(editingProvider.token_masked) && values.api_token === '********',
            )
          : await createScmProvider(values);
        if (!saveFeedback.isCurrent(feedbackToken)) return;
        setScmProviderConfigs((current) => {
          if (!editingProvider) {
            return [...current, saved].sort((a, b) =>
              String(a.name).localeCompare(String(b.name)),
            );
          }
          return current
            .map((item) => (item.id === saved.id ? saved : item))
            .sort((a, b) => String(a.name).localeCompare(String(b.name)));
        });
        if (formInstance && !formInstance.getFieldValue('catalog_scm_provider_id')) {
          formInstance.setFieldValue('catalog_scm_provider_id', saved.id);
        }
        setProviderModalOpen(false);
        setEditingProvider(null);
        saveFeedback.clear();
        message.success(t('settingsPage.scmProviderSaved'));
      } catch (err) {
        if (isFormValidationError(err)) return;
        saveFeedback.fail(feedbackToken, err);
        message.errorFrom(err as Error, t('settingsPage.failedSaveScmProvider'));
      }
    },
    [editingProvider, formInstance, isReadOnlySettings, saveFeedback, t],
  );

  const openDeleteProviderModal = useCallback(
    async (provider: ScmProviderConfig) => {
      if (isReadOnlySettings) return;
      setDeleteProviderTarget(provider);
      setDeleteProviderUsage({
        projects: [],
        catalog: formInstance?.getFieldValue('catalog_scm_provider_id') === provider.id,
      });
      setDeleteProviderLoading(true);
      try {
        const projects = await listProjectsForProviderUsage();
        const usedProjects = projects.filter((project) => project?.scm_provider_id === provider.id);
        setDeleteProviderUsage({
          projects: usedProjects,
          catalog: formInstance?.getFieldValue('catalog_scm_provider_id') === provider.id,
        });
      } catch (err) {
        message.errorFrom(err as Error, t('settingsPage.failedLoadScmProviderUsage'));
      } finally {
        setDeleteProviderLoading(false);
      }
    },
    [formInstance, isReadOnlySettings, t],
  );

  const cancelDeleteProvider = useCallback(() => {
    setDeleteProviderTarget(null);
    setDeleteProviderUsage({ projects: [], catalog: false });
    setDeleteProviderLoading(false);
  }, []);

  const confirmDeleteProvider = useCallback(async () => {
    if (isReadOnlySettings || !deleteProviderTarget || !formInstance) return;
    try {
      setDeleteProviderLoading(true);
      await deleteScmProvider(deleteProviderTarget.id);
      setScmProviderConfigs((current) =>
        current.filter((provider) => provider.id !== deleteProviderTarget.id),
      );
      if (formInstance.getFieldValue('catalog_scm_provider_id') === deleteProviderTarget.id) {
        formInstance.setFieldValue('catalog_scm_provider_id', '');
      }
      message.success(t('settingsPage.scmProviderDeleted'));
      cancelDeleteProvider();
    } catch (err) {
      message.errorFrom(err as Error, t('settingsPage.failedDeleteScmProvider'));
    } finally {
      setDeleteProviderLoading(false);
    }
  }, [cancelDeleteProvider, deleteProviderTarget, formInstance, isReadOnlySettings, t]);

  const loadAgentCommandDefaults = useCallback(() => {
    formInstance?.setFieldValue(
      'agent_launch_command',
      defaultAgentLaunchCommand(codingAgentValue || 'qwen'),
    );
  }, [codingAgentValue, formInstance]);

  const loadAgentSettingsDefaults = useCallback(() => {
    formInstance?.setFieldValue('agent_settings_json', agentSettingsDefaults || '');
  }, [agentSettingsDefaults, formInstance]);

  return {
    loading,
    saving,
    initialValues,
    scmProviderOptions,
    scmProviderConfigs,
    acpStatus,
    codingAgentValue,
    agentSettingsDefaults,
    commandAgent,
    isReadOnlySettings,
    repairModalOpen,
    setRepairModalOpen,
    providerModalOpen,
    setProviderModalOpen,
    editingProvider,
    setEditingProvider,
    deleteProviderTarget,
    deleteProviderUsage,
    deleteProviderLoading,
    saveFeedback,
    load,
    handleCodingAgentChange,
    handleSaveRuntime,
    handleSaveCatalog,
    runRepair,
    openProviderModal,
    submitProvider,
    openDeleteProviderModal,
    cancelDeleteProvider,
    confirmDeleteProvider,
    loadAgentCommandDefaults,
    loadAgentSettingsDefaults,
    setFormInstance,
  };
}
