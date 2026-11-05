import { useCallback, useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { message, useServerFeedback } from '@shared/index';
import type { ServerFeedback } from '@shared/index';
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
  /** Персистентная обратная связь мутаций вебхуков (тост + summary + поля). */
  saveFeedback: ServerFeedback;
  saveSettings: () => Promise<void>;
  submitOutbound: (values: OutboundHookFormValues, existingId: string | null) => Promise<void>;
  removeOutbound: (record: ProjectOutboundWebhook) => Promise<void>;
}

export function useProjectWebhooks(projectId: string): UseProjectWebhooksResult {
  const { t } = useTranslation();
  const [settings, setSettings] = useState<ProjectWebhookSettings>({ outbound_enabled: false });
  const [outboundHooks, setOutboundHooks] = useState<ProjectOutboundWebhook[]>([]);
  const [loading, setLoading] = useState(true);
  const [settingsSaving, setSettingsSaving] = useState(false);
  const saveFeedback = useServerFeedback();
  const loadHooks = useCallback(async () => {
    const data = await listProjectOutboundWebhooks(projectId);
    setOutboundHooks(data);
  }, [projectId]);

  useEffect(() => {
    let active = true;
    setSettings({ outbound_enabled: false });
    setOutboundHooks([]);
    setLoading(true);
    void Promise.all([
      getProjectWebhookSettings(projectId),
      listProjectOutboundWebhooks(projectId),
    ]).then(([loadedSettings, hooks]) => {
      if (!active) return;
      setSettings({ outbound_enabled: Boolean(loadedSettings?.outbound_enabled) });
      setOutboundHooks(hooks);
    }).catch((err: Error) => {
      if (active) {
        message.errorFrom(err, t('projectSettings.webhooks.failedLoadWebhooks'));
      }
    }).finally(() => {
      if (active) setLoading(false);
    });
    return () => { active = false; };
  }, [projectId, t]);

  const saveSettings = useCallback(async () => {
    const feedbackToken = saveFeedback.begin();
    setSettingsSaving(true);
    try {
      const saved = await updateProjectWebhookSettings(projectId, settings);
      setSettings({ outbound_enabled: Boolean(saved.outbound_enabled) });
      saveFeedback.clear();
      message.success(t('projectSettings.webhooks.webhookSettingsSaved'));
    } catch (err) {
      saveFeedback.fail(feedbackToken, err);
      message.errorFrom(err as Error, t('projectSettings.webhooks.failedSaveWebhookSettings'));
    } finally {
      setSettingsSaving(false);
    }
  }, [projectId, saveFeedback, settings, t]);

  const submitOutbound = useCallback(async (values: OutboundHookFormValues, existingId: string | null) => {
    const feedbackToken = saveFeedback.begin();
    try {
      await saveProjectOutboundWebhook(projectId, values, existingId);
    } catch (err) {
      saveFeedback.fail(feedbackToken, err);
      throw err;
    }
    saveFeedback.clear();
    await loadHooks();
  }, [projectId, loadHooks, saveFeedback]);

  const removeOutbound = useCallback(async (record: ProjectOutboundWebhook) => {
    await deleteProjectOutboundWebhook(projectId, record.id);
    await loadHooks();
  }, [projectId, loadHooks]);

  return {
    settings,
    setSettings,
    outboundHooks,
    loading,
    settingsSaving,
    saveFeedback,
    saveSettings,
    submitOutbound,
    removeOutbound,
  };
}
