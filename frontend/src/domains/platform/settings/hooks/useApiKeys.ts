/**
 * useApiKeys — state hook для ApiKeysSection.
 * Инкапсулирует list/revoke/create. UI — только отображает.
 */

import { useCallback, useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { message, useServerFeedback } from '@shared/index';
import type { ServerFeedback } from '@shared/index';
import { createApiKey, listApiKeys, revokeApiKey, updateApiKeyProjects, listActiveProjects } from '../api';
import type { ApiKey } from '../model';

export interface UseApiKeysResult {
  keys: ApiKey[];
  keysLoading: boolean;
  projectsById: Record<string, string>;
  revoking: string | null;
  /** Персистентная обратная связь revoke (тост + summary). */
  saveFeedback: ServerFeedback;
  load: () => Promise<void>;
  createKey: (payload: {
    name: string;
    expires_at: string;
    allowed_project_ids: string[];
  }) => Promise<string>;
  revoke: (id: string) => Promise<void>;
  updateProjects: (id: string, allowedProjectIds: string[]) => Promise<void>;
  loadActiveProjects: () => Promise<{ id: string; name?: string }[]>;
}

export function useApiKeys(): UseApiKeysResult {
  const { t } = useTranslation();
  const [keys, setKeys] = useState<ApiKey[]>([]);
  const [keysLoading, setKeysLoading] = useState(true);
  const [projectsById, setProjectsById] = useState<Record<string, string>>({});
  const [revoking, setRevoking] = useState<string | null>(null);
  const saveFeedback = useServerFeedback();

  const load = useCallback(async () => {
    setKeysLoading(true);
    try {
      const keysData = await listApiKeys();
      setKeys(keysData);
      const map: Record<string, string> = {};
      for (const key of keysData) {
        const allowedProjects = Array.isArray(key?.allowed_projects) ? key.allowed_projects : [];
        for (const project of allowedProjects) {
          if (project?.id && project?.name) {
            map[project.id] = project.name;
          }
        }
      }
      setProjectsById(map);
    } catch (err) {
      message.errorFrom(err as Error, t('settingsPage.failedLoadApiKeys'));
    } finally {
      setKeysLoading(false);
    }
  }, [t]);

  useEffect(() => {
    void load();
  }, [load]);

  const createKey = useCallback(
    async (payload: {
      name: string;
      expires_at: string;
      allowed_project_ids: string[];
    }): Promise<string> => {
      const result = await createApiKey(payload);
      return result?.api_key || result?.key?.api_key || '';
    },
    [],
  );

  const revoke = useCallback(
    async (id: string) => {
      const feedbackToken = saveFeedback.begin();
      setRevoking(id);
      try {
        await revokeApiKey(id);
        message.success(t('settingsPage.apiKeyRevoked'));
        await load();
      } catch (err) {
        saveFeedback.fail(feedbackToken, err);
        message.errorFrom(err as Error, t('settingsPage.failedRevokeKey'));
      } finally {
        setRevoking(null);
      }
    },
    [load, saveFeedback, t],
  );

  const updateProjects = useCallback(
    async (id: string, allowedProjectIds: string[]) => {
      await updateApiKeyProjects(id, allowedProjectIds);
      message.success(t('settingsPage.apiKeyProjectsUpdated'));
      await load();
    },
    [load, t],
  );

  const loadActiveProjects = useCallback(async () => listActiveProjects(), []);

  return {
    keys,
    keysLoading,
    projectsById,
    revoking,
    saveFeedback,
    load,
    createKey,
    revoke,
    updateProjects,
    loadActiveProjects,
  };
}
