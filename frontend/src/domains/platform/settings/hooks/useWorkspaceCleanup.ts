/**
 * useWorkspaceCleanup — настройки очистки и её статус для серверных разделов.
 */

import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { message } from '@shared/index';
import {
  getRuntimeSettings,
  getWorkspaceCleanupStatus,
  purgeRunsBefore,
  updateServerStateSettings,
} from '../api';
import type { ServerStateSettings, WorkspaceCleanupStatus } from '../model';

const DEFAULT_SERVER_STATE_SETTINGS: ServerStateSettings = {
  disk_min_free_gb: 10,
  workspace_retention_days_terminal: 3,
  workspace_retention_days_active: 10,
  workspace_cleanup_cron: '0 0 3 * * *',
  server_metric_interval_seconds: 10,
  server_metric_retention_days: 7,
  scheduler_history_retention_days: 7,
  assistant_chat_retention_days: 30,
};

export interface UseWorkspaceCleanupResult {
  status: WorkspaceCleanupStatus | null;
  settings: ServerStateSettings;
  settingsLoaded: boolean;
  loading: boolean;
  saving: boolean;
  running: boolean;
  byteUnits: string[];
  saveSettings: (values: ServerStateSettings) => Promise<void>;
  triggerPurge: (deleteBefore: string, includeBenchmarkRuns?: boolean) => Promise<boolean>;
}

export function useWorkspaceCleanup(skipStatus = false, skipSettings = false): UseWorkspaceCleanupResult {
  const { t } = useTranslation();
  const [status, setStatus] = useState<WorkspaceCleanupStatus | null>(null);
  const [settings, setSettings] = useState<ServerStateSettings>(DEFAULT_SERVER_STATE_SETTINGS);
  const [settingsLoaded, setSettingsLoaded] = useState(false);
  const [loading, setLoading] = useState(true);
  const [saving, setSaving] = useState(false);
  const [running, setRunning] = useState(false);
  const statusReqSeq = useRef(0);

  const byteUnits = useMemo(
    () => [
      t('settingsPage.unitBytes'),
      t('settingsPage.unitKb'),
      t('settingsPage.unitMb'),
      t('settingsPage.unitGb'),
      t('settingsPage.unitTb'),
    ],
    [t],
  );

  const loadStatus = useCallback(async () => {
    const reqSeq = ++statusReqSeq.current;
    try {
      const nextStatus = await getWorkspaceCleanupStatus();
      // поздно резолвившийся запрос не должен перезатирать более свежий статус
      if (statusReqSeq.current === reqSeq) {
        setStatus(nextStatus);
      }
    } catch (err) {
      message.errorFrom(err as Error, t('settingsPage.failedLoadWorkspaceCleanup'));
    }
  }, [t]);

  const load = useCallback(async (withStatus: boolean) => {
    setLoading(true);
    try {
      if (withStatus) {
        await loadStatus();
      }
      if (skipSettings) return;
      const runtimeSettings = await getRuntimeSettings();
      setSettings({
        disk_min_free_gb: Number(
          runtimeSettings?.disk_min_free_gb ?? DEFAULT_SERVER_STATE_SETTINGS.disk_min_free_gb,
        ),
        workspace_retention_days_terminal: Number(
          runtimeSettings?.workspace_retention_days_terminal
            ?? DEFAULT_SERVER_STATE_SETTINGS.workspace_retention_days_terminal,
        ),
        workspace_retention_days_active: Number(
          runtimeSettings?.workspace_retention_days_active
            ?? DEFAULT_SERVER_STATE_SETTINGS.workspace_retention_days_active,
        ),
        workspace_cleanup_cron:
          runtimeSettings?.workspace_cleanup_cron
          ?? DEFAULT_SERVER_STATE_SETTINGS.workspace_cleanup_cron,
        server_metric_interval_seconds: Number(
          runtimeSettings?.server_metric_interval_seconds
            ?? DEFAULT_SERVER_STATE_SETTINGS.server_metric_interval_seconds,
        ),
        server_metric_retention_days: Number(
          runtimeSettings?.server_metric_retention_days
            ?? DEFAULT_SERVER_STATE_SETTINGS.server_metric_retention_days,
        ),
        scheduler_history_retention_days: Number(
          runtimeSettings?.scheduler_history_retention_days
            ?? DEFAULT_SERVER_STATE_SETTINGS.scheduler_history_retention_days,
        ),
        assistant_chat_retention_days: Number(
          runtimeSettings?.assistant_chat_retention_days
            ?? DEFAULT_SERVER_STATE_SETTINGS.assistant_chat_retention_days,
        ),
      });
      setSettingsLoaded(true);
    } catch (err) {
      message.errorFrom(err as Error, t('settingsPage.failedLoadWorkspaceCleanup'));
    } finally {
      setLoading(false);
    }
  }, [loadStatus, skipSettings, t]);

  useEffect(() => {
    void load(!skipStatus);
  }, [load, skipStatus]);

  const saveSettings = useCallback(async (values: ServerStateSettings) => {
    setSaving(true);
    try {
      await updateServerStateSettings(values);
      message.success(t('settingsPage.settingsSaved'));
    } catch (err) {
      message.errorFrom(err as Error, t('settingsPage.failedSaveWorkspaceCleanup'));
    } finally {
      setSaving(false);
    }
  }, [t]);

  const triggerPurge = useCallback(async (deleteBefore: string, includeBenchmarkRuns = false): Promise<boolean> => {
    setRunning(true);
    try {
      const result = await purgeRunsBefore(deleteBefore, includeBenchmarkRuns);
      message.success(t('settingsPage.purgeRunsDone', { count: result.candidate_run_count }));
      return true;
    } catch (err) {
      message.errorFrom(err as Error, t('settingsPage.failedPurgeRuns'));
      return false;
    } finally {
      setRunning(false);
    }
  }, [t]);

  return {
    status,
    settings,
    settingsLoaded,
    loading,
    saving,
    running,
    byteUnits,
    saveSettings,
    triggerPurge,
  };
}
