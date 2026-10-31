import { useCallback, useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { message } from '@shared/index';
import {
  deleteProjectOutboundWebhook,
  getProjectWebhookSettings,
  listProjectOutboundWebhooks,
  saveProjectOutboundWebhook,
  updateProjectWebhookSettings,
} from '../api/projectWebhooksApi';
import type {
  OutboundHookFormValues,
  ProjectOutboundWebhook,
  ProjectWebhookSettings,
} from '../model/projectWebhooks';

export interface UseProjectWebhooksResult {
  settings: ProjectWebhookSettings;
  setSettings: React.Dispatch<React.SetStateAction<ProjectWebhookSettings>>;
  outboundHooks: ProjectOutboundWebhook[];
  loading: boolean;
  settingsSaving: boolean;
  saveSettings: () => Promise<void>;
  submitOutbound: (values: OutboundHookFormValues, existingId: string | null) => Promise<void>;
  removeOutbound: (record: ProjectOutboundWebhook) => Promise<void>;
}

export function useProjectWebhooks(projectId: string): UseProjectWebhooksResult {
  const { t } = useTranslation();
  const [dataProjectId, setDataProjectId] = useState(projectId);
  const [settings, setSettings] = useState<ProjectWebhookSettings>({ outbound_enabled: false });
  const [outboundHooks, setOutboundHooks] = useState<ProjectOutboundWebhook[]>([]);
  const [loading, setLoading] = useState(true);
  const [settingsSaving, setSettingsSaving] = useState(false);
  const generation = useRef(0);
  const currentProjectId = useRef(projectId);
  currentProjectId.current = projectId;

  const loadHooks = useCallback(async () => {
    const data = await listProjectOutboundWebhooks(projectId);
    if (currentProjectId.current === projectId) setOutboundHooks(data);
  }, [projectId]);

  useEffect(() => {
    const request = ++generation.current;
    setDataProjectId(projectId);
    setSettings({ outbound_enabled: false });
    setOutboundHooks([]);
    setLoading(true);
    void Promise.all([
      getProjectWebhookSettings(projectId),
      listProjectOutboundWebhooks(projectId),
    ]).then(([loadedSettings, hooks]) => {
      if (request !== generation.current || currentProjectId.current !== projectId) return;
      setSettings({ outbound_enabled: Boolean(loadedSettings?.outbound_enabled) });
      setOutboundHooks(hooks);
    }).catch((err: Error) => {
      if (request === generation.current && currentProjectId.current === projectId) {
        message.errorFrom(err, t('settingsPage.failedLoadWebhooks'));
      }
    }).finally(() => {
      if (request === generation.current && currentProjectId.current === projectId) setLoading(false);
    });
    return () => { generation.current += 1; };
  }, [projectId, t]);

  const saveSettings = useCallback(async () => {
    if (currentProjectId.current !== projectId) return;
    setSettingsSaving(true);
    try {
      const saved = await updateProjectWebhookSettings(projectId, settings);
      if (currentProjectId.current === projectId) {
        setSettings({ outbound_enabled: Boolean(saved.outbound_enabled) });
        message.success(t('settingsPage.webhookSettingsSaved'));
      }
    } catch (err) {
      if (currentProjectId.current === projectId) {
        message.errorFrom(err as Error, t('settingsPage.failedSaveWebhookSettings'));
      }
    } finally {
      if (currentProjectId.current === projectId) setSettingsSaving(false);
    }
  }, [projectId, settings, t]);

  const submitOutbound = useCallback(async (values: OutboundHookFormValues, existingId: string | null) => {
    if (currentProjectId.current !== projectId) return;
    await saveProjectOutboundWebhook(projectId, values, existingId);
    await loadHooks();
  }, [projectId, loadHooks]);

  const removeOutbound = useCallback(async (record: ProjectOutboundWebhook) => {
    if (currentProjectId.current !== projectId) return;
    await deleteProjectOutboundWebhook(projectId, record.id);
    await loadHooks();
  }, [projectId, loadHooks]);

  return {
    settings: dataProjectId === projectId ? settings : { outbound_enabled: false },
    setSettings,
    outboundHooks: dataProjectId === projectId ? outboundHooks : [],
    loading: dataProjectId === projectId ? loading : true,
    settingsSaving: dataProjectId === projectId ? settingsSaving : false,
    saveSettings,
    submitOutbound,
    removeOutbound,
  };
}
