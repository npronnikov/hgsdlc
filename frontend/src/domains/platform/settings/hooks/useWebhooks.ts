/**
 * useWebhooks — state hook для WebhooksSettingsSection.
 */

import { useCallback, useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { message } from '@shared/index';
import {
  deleteOutboundWebhook,
  getWebhookSettings,
  listOutboundWebhooks,
  saveOutboundWebhook,
  updateWebhookSettings,
} from '../api';
import type {
  OutboundHookFormValues,
  OutboundWebhook,
  WebhookSettings as WebhookSettingsShape,
} from '../model';

function normalizeSettings(
  data: Partial<WebhookSettingsShape> | null | undefined,
): WebhookSettingsShape {
  return {
    outbound_enabled: Boolean(data?.outbound_enabled),
  };
}

export interface UseWebhooksResult {
  settings: WebhookSettingsShape;
  setSettings: React.Dispatch<React.SetStateAction<WebhookSettingsShape>>;
  outboundHooks: OutboundWebhook[];
  loading: boolean;
  settingsSaving: boolean;
  saveSettings: () => Promise<void>;
  loadHooks: () => Promise<void>;
  submitOutbound: (values: OutboundHookFormValues, existingId: string | null) => Promise<void>;
  removeOutbound: (record: OutboundWebhook) => Promise<void>;
}

export function useWebhooks(): UseWebhooksResult {
  const { t } = useTranslation();
  const [settings, setSettings] = useState<WebhookSettingsShape>({
    outbound_enabled: false,
  });
  const [outboundHooks, setOutboundHooks] = useState<OutboundWebhook[]>([]);
  const [loading, setLoading] = useState(false);
  const [settingsSaving, setSettingsSaving] = useState(false);

  const loadHooks = useCallback(async () => {
    const outboundData = await listOutboundWebhooks();
    setOutboundHooks(outboundData);
  }, []);

  const load = useCallback(async () => {
    setLoading(true);
    try {
      const settingsData = await getWebhookSettings();
      setSettings(normalizeSettings(settingsData));
      await loadHooks();
    } catch (err) {
      message.errorFrom(err as Error, t('settingsPage.failedLoadWebhooks'));
    } finally {
      setLoading(false);
    }
  }, [loadHooks, t]);

  useEffect(() => {
    void load();
  }, [load]);

  const saveSettings = useCallback(async () => {
    setSettingsSaving(true);
    try {
      const saved = await updateWebhookSettings(settings);
      setSettings(normalizeSettings(saved || settings));
      message.success(t('settingsPage.webhookSettingsSaved'));
    } catch (err) {
      message.errorFrom(err as Error, t('settingsPage.failedSaveWebhookSettings'));
    } finally {
      setSettingsSaving(false);
    }
  }, [settings, t]);

  const submitOutbound = useCallback(
    async (values: OutboundHookFormValues, existingId: string | null) => {
      await saveOutboundWebhook(values, existingId);
      await loadHooks();
    },
    [loadHooks],
  );

  const removeOutbound = useCallback(
    async (record: OutboundWebhook) => {
      await deleteOutboundWebhook(record.id);
      await loadHooks();
    },
    [loadHooks],
  );

  return {
    settings,
    setSettings,
    outboundHooks,
    loading,
    settingsSaving,
    saveSettings,
    loadHooks,
    submitOutbound,
    removeOutbound,
  };
}
