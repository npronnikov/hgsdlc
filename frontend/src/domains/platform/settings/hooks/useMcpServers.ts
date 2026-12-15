/**
 * useMcpServers — state hook для McpServersSection.
 * Дословный порт state-части из pages/Settings.jsx (функция McpServersSection).
 * API-вызовы инкапсулированы здесь (lint rule: ui → hooks → api).
 *
 * submit() пробрасывает ошибку наверх (после показа тоста), чтобы секция
 * не закрывала модалку при ошибке сохранения.
 */

import { useCallback, useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { message } from '@shared/index';
import {
  createMcpServer,
  deleteMcpServer,
  listMcpServers,
  renderMcpServerPreview,
  setMcpServerEnabled,
  testMcpConnection,
  updateMcpServer,
} from '../api';
import { buildMcpConfigFromForm } from '../lib';
import type { McpServer, McpServerFormValues, McpServerPayload, McpServerPreview, McpServerPreviewPayload, McpConnectionTestPayload, McpConnectionTestResult } from '../model';

export interface UseMcpServersResult {
  servers: McpServer[];
  loading: boolean;
  saving: boolean;
  load: () => Promise<void>;
  submit: (values: McpServerFormValues, editing: McpServer | null) => Promise<void>;
  renderPreview: (payload: McpServerPreviewPayload) => Promise<McpServerPreview>;
  testConnection: (payload: McpConnectionTestPayload) => Promise<McpConnectionTestResult>;
  toggleEnabled: (server: McpServer, enabled: boolean) => Promise<void>;
  remove: (server: McpServer) => Promise<void>;
}

function sortByCanonicalName(servers: McpServer[]): McpServer[] {
  return [...servers].sort((a, b) =>
    String(a.canonical_name).localeCompare(String(b.canonical_name)),
  );
}

export function useMcpServers(projectId?: string): UseMcpServersResult {
  const { t } = useTranslation();
  const [servers, setServers] = useState<McpServer[]>([]);
  const [loading, setLoading] = useState(false);
  const [saving, setSaving] = useState(false);

  const load = useCallback(async () => {
    setServers([]);
    setLoading(true);
    try {
      const data = await listMcpServers(projectId);
      setServers(data);
    } catch (err) {
      message.errorFrom(err as Error, t('settingsPage.failedLoadMcpServers'));
    } finally {
      setLoading(false);
    }
  }, [projectId, t]);

  useEffect(() => {
    void load();
  }, [load]);

  const submit = useCallback(
    async (values: McpServerFormValues, editing: McpServer | null) => {
      const payload: McpServerPayload = {
        canonical_name: values.canonical_name,
        description: values.description || null,
        enabled: editing?.enabled ?? true,
        config: buildMcpConfigFromForm(values),
      };
      if (editing) {
        payload.resource_version = editing.resource_version;
      }
      setSaving(true);
      try {
        const saved = editing
          ? await updateMcpServer(editing.id, payload, projectId)
          : await createMcpServer(payload, projectId);
        setServers((current) =>
          editing
            ? current.map((item) => (item.id === saved.id ? saved : item))
            : sortByCanonicalName([...current, saved]),
        );
        message.success(editing ? t('settingsPage.mcpServerSaved') : t('settingsPage.mcpServerAdded'));
      } catch (err) {
        message.errorFrom(err as Error, t('settingsPage.failedSaveMcpServer'));
        throw err;
      } finally {
        setSaving(false);
      }
    },
    [projectId, t],
  );

  const renderPreview = useCallback((payload: McpServerPreviewPayload) => (
    renderMcpServerPreview(payload, projectId)
  ), [projectId]);

  const testConnection = useCallback((payload: McpConnectionTestPayload) => (
    testMcpConnection(payload, projectId)
  ), [projectId]);

  const toggleEnabled = useCallback(async (server: McpServer, enabled: boolean) => {
    try {
      const saved = await setMcpServerEnabled(server.id, enabled, server.resource_version, projectId);
      setServers((current) => current.map((item) => (item.id === saved.id ? saved : item)));
    } catch (err) {
      message.errorFrom(err as Error, t('settingsPage.failedUpdateMcpServer'));
    }
  }, [projectId, t]);

  const remove = useCallback(async (server: McpServer) => {
    try {
      await deleteMcpServer(server.id, server.resource_version, projectId);
      setServers((current) => current.filter((item) => item.id !== server.id));
      message.success(t('settingsPage.mcpServerDeleted'));
    } catch (err) {
      message.errorFrom(err as Error, t('settingsPage.failedDeleteMcpServer'));
    }
  }, [projectId, t]);

  return { servers, loading, saving, load, submit, renderPreview, testConnection, toggleEnabled, remove };
}
