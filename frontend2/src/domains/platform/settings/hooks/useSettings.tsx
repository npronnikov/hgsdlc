/**
 * useSettings — state hook для SettingsPage.
 * Дословный порт логики load/handleSave/runRepair/openProviderModal/...
 * из pages/Settings.jsx (function Settings).
 *
 * Form instance пробрасывается снаружи (createHook(form) —lazy),
 * чтобы избежать глобал-объектов.
 */

import { useCallback, useEffect, useState } from 'react';
import { Modal, Typography, type FormInstance } from 'antd';
import { message, isFormValidationError } from '@shared/index';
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

const { Text } = Typography;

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
  const [formInstance, setFormInstance] = useState<FormInstance<SettingsFormValues> | null>(null);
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
      message.errorFrom(err as Error, 'Failed to load settings');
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
  }, [formInstance]);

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
        message.errorFrom(err as Error, 'Failed to load agent commands');
      }
    };
    void loadAgentCommand();
    return () => {
      active = false;
    };
  }, [codingAgentValue, commandAgent, formInstance, initialValues]);

  const handleCodingAgentChange = useCallback((value: string) => {
    setCodingAgentValue(value);
  }, []);

  const handleSaveRuntime = useCallback(async () => {
    if (isReadOnlySettings || !formInstance) return;
    setSaving(true);
    try {
      const values = await formInstance.validateFields();
      const agent = values.coding_agent || 'qwen';
      await updateRuntimeSettings({
        ...values,
        coding_agent: agent,
        agent_launch_command: values.agent_launch_command || defaultAgentLaunchCommand(agent),
      });
      message.success('Settings saved');
    } catch (err) {
      if (isFormValidationError(err)) return;
      message.errorFrom(err as Error, 'Failed to save settings');
    } finally {
      setSaving(false);
    }
  }, [formInstance, isReadOnlySettings]);

  const handleSaveCatalog = useCallback(async () => {
    if (isReadOnlySettings || !formInstance) return;
    setSaving(true);
    try {
      const values = await formInstance.validateFields();
      await updateCatalogSettings({
        catalog_repo_url: values.catalog_repo_url,
        catalog_default_branch: values.catalog_default_branch,
        catalog_verify_checksum: values.catalog_verify_checksum ?? true,
        catalog_scm_provider_id: values.catalog_scm_provider_id || undefined,
        local_git_username: values.local_git_username,
        local_git_email: values.local_git_email,
      });
      message.success('Settings saved');
    } catch (err) {
      if (isFormValidationError(err)) return;
      message.errorFrom(err as Error, 'Failed to save settings');
    } finally {
      setSaving(false);
    }
  }, [formInstance, isReadOnlySettings]);

  const runRepair = useCallback(
    async (mode: string) => {
      if (isReadOnlySettings) return;
      try {
        setSaving(true);
        const result = await repairCatalog(mode);
        const summary = [
          `Status: ${result?.status || 'unknown'}`,
          `Mode: ${result?.mode || 'unknown'}`,
          `Scanned: skills=${result?.scanned_skills ?? 0}, subagents=${result?.scanned_subagents ?? 0}, flows=${result?.scanned_flows ?? 0}`,
          `Merge: inserted=${result?.inserted ?? 0}, updated=${result?.updated ?? 0}, skipped=${result?.skipped ?? 0}`,
        ];
        const status = String(result?.status || '').toLowerCase();
        const errors = Array.isArray(result?.errors) ? result.errors : [];
        setRepairModalOpen(false);
        if (status === 'failed') {
          message.error(result?.message || 'Catalog repair failed');
        } else if (errors.length > 0 || status === 'completed_with_errors') {
          const errorPreview = errors
            .slice(0, 20)
            .map((e) => `- ${e.path}: ${e.message}`)
            .join('\n');
          Modal.warning({
            title: 'Catalog repair completed with errors',
            width: 880,
            content: (
              <div>
                <div>{summary.join(' | ')}</div>
                <pre style={{ whiteSpace: 'pre-wrap', marginTop: 12, maxHeight: 320, overflow: 'auto' }}>
                  {errorPreview}
                </pre>
                {errors.length > 20 && (
                  <Text type="secondary">Showing first 20 of {errors.length} errors.</Text>
                )}
              </div>
            ),
          });
        } else if (status === 'running') {
          message.warning(result?.message || 'Catalog repair is already running');
        } else {
          message.success(result?.message || 'Catalog repair completed');
        }
      } catch (err) {
        message.errorFrom(err as Error, 'Failed to repair catalog');
      } finally {
        setSaving(false);
      }
    },
    [isReadOnlySettings],
  );

  const openProviderModal = useCallback((provider: ScmProviderConfig | null) => {
    setEditingProvider(provider);
    setProviderModalOpen(true);
  }, []);

  const submitProvider = useCallback(
    async (values: ProviderFormValues) => {
      if (isReadOnlySettings) return;
      try {
        const saved = editingProvider
          ? await updateScmProvider(
              editingProvider.id,
              values,
              Boolean(editingProvider.token_masked) && values.api_token === '********',
            )
          : await createScmProvider(values);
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
        message.success('SCM provider saved');
      } catch (err) {
        if (isFormValidationError(err)) return;
        message.errorFrom(err as Error, 'Failed to save SCM provider');
      }
    },
    [editingProvider, formInstance, isReadOnlySettings],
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
        message.errorFrom(err as Error, 'Failed to load SCM provider usage');
      } finally {
        setDeleteProviderLoading(false);
      }
    },
    [formInstance, isReadOnlySettings],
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
      message.success('SCM provider deleted');
      cancelDeleteProvider();
    } catch (err) {
      message.errorFrom(err as Error, 'Failed to delete SCM provider');
    } finally {
      setDeleteProviderLoading(false);
    }
  }, [cancelDeleteProvider, deleteProviderTarget, formInstance, isReadOnlySettings]);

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
