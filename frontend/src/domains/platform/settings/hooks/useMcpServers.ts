/**
 * useMcpServers — state hook для McpServersSection.
 * Дословный порт state-части из pages/Settings.jsx (функция McpServersSection).
 * API-вызовы инкапсулированы здесь (lint rule: ui → hooks → api).
 *
 * submit() пробрасывает ошибку наверх (после показа тоста), чтобы секция
 * не закрывала модалку при ошибке сохранения.
 */

import { useCallback, useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { ApiRequestError, message } from '@shared/index';
import {
  createMcpServer,
  deleteMcpServer,
  diagnoseMcpServer,
  listMcpServers,
  renderMcpServerPreview,
  setMcpServerEnabled,
  updateMcpServer,
} from '../api';
import type {
  McpDiagnosticPayload, McpDiagnosticResult, McpServer, McpServerFormValues,
  McpServerPayload, McpServerPreview, McpServerPreviewPayload,
} from '../model';

export interface UseMcpServersResult {
  servers: McpServer[];
  diagnostics: ReturnType<typeof useMcpDiagnostics>;
  loading: boolean;
  saving: boolean;
  load: () => Promise<void>;
  submit: (values: McpServerFormValues, config: unknown, editing: McpServer | null) => Promise<void>;
  renderPreview: (payload: McpServerPreviewPayload) => Promise<McpServerPreview>;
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
  const diagnostics = useMcpDiagnostics(projectId);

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
    async (values: McpServerFormValues, config: unknown, editing: McpServer | null) => {
      const payload: McpServerPayload = {
        canonical_name: values.canonical_name,
        description: values.description || null,
        enabled: editing?.enabled ?? true,
        config,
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

  return { servers, loading, saving, load, submit, renderPreview, toggleEnabled, remove, diagnostics };
}

function useMcpDiagnostics(projectId?: string) {
  const [result, setResult] = useState<McpDiagnosticResult | null>(null);
  const [loading, setLoading] = useState(false);
  const active = useRef<AbortController | null>(null);

  const invalidate = useCallback(() => {
    active.current?.abort();
    active.current = null;
    setResult(null);
    setLoading(false);
  }, []);

  useEffect(() => {
    invalidate();
    return () => active.current?.abort();
  }, [invalidate, projectId]);

  const diagnose = useCallback(async (payload: McpDiagnosticPayload) => {
    invalidate();
    const check = new AbortController();
    active.current = check;
    setLoading(true);
    try {
      const data = await diagnoseMcpServer(payload, projectId, check.signal);
      if (!check.signal.aborted) setResult(data);
    } catch (err) {
      if (check.signal.aborted) return;
      const status = err instanceof ApiRequestError ? err.status : undefined;
      const stage = status === 403 ? 'FORBIDDEN' : status === 404 ? 'NOT_FOUND' : 'REQUEST_FAILED';
      setResult({ success: false, stage });
    } finally {
      if (!check.signal.aborted) {
        active.current = null;
        setLoading(false);
      }
    }
  }, [invalidate, projectId]);

  return { result, loading, diagnose, invalidate };
}
