/**
 * useApiKeys — state hook для ApiKeysSection.
 * Инкапсулирует list/revoke/create. UI — только отображает.
 */

import { useCallback, useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { message } from '@shared/index';
import { createApiKey, listApiKeys, revokeApiKey, updateApiKeyProjects, listActiveProjects } from '../api';
import { listApiKeyUsers } from '../api/settingsApi';
import type { ApiKey, ApiKeyCreateRequest, ApiKeyUser } from '../model/types';

export interface UseApiKeysResult {
  keys: ApiKey[];
  keysLoading: boolean;
  projectsById: Record<string, string>;
  revoking: string | null;
  load: () => Promise<void>;
  users: ApiKeyUser[];
  createKey: (payload: ApiKeyCreateRequest) => Promise<string>;
  revoke: (id: string) => Promise<void>;
  updateProjects: (id: string, allowedProjectIds: string[]) => Promise<void>;
  loadActiveProjects: () => Promise<{ id: string; name?: string }[]>;
}

export function useApiKeys(canManage: boolean): UseApiKeysResult {
  const { t } = useTranslation();
  const [users, setUsers] = useState<ApiKeyUser[]>([]);
  useEffect(() => {
    if (!canManage) return;
    let current = true;
    listApiKeyUsers()
      .then((accounts) => {
        if (current) setUsers(accounts.filter((account) => account.enabled));
      })
      .catch((err) => {
        if (current) message.errorFrom(err as Error, t('settingsPage.failedLoadApiKeyUsers'));
      });
    return () => { current = false; };
  }, [canManage, t]);

  const [keys, setKeys] = useState<ApiKey[]>([]);
  const [keysLoading, setKeysLoading] = useState(true);
  const [projectsById, setProjectsById] = useState<Record<string, string>>({});
  const [revoking, setRevoking] = useState<string | null>(null);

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
    async (payload: ApiKeyCreateRequest): Promise<string> => {
      const result = await createApiKey(payload);
      return result?.api_key || result?.key?.api_key || '';
    },
    [],
  );

  const revoke = useCallback(
    async (id: string) => {
      setRevoking(id);
      try {
        await revokeApiKey(id);
        message.success(t('settingsPage.apiKeyRevoked'));
        await load();
      } catch (err) {
        message.errorFrom(err as Error, t('settingsPage.failedRevokeKey'));
      } finally {
        setRevoking(null);
      }
    },
    [load, t],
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
    users,
    keys,
    keysLoading,
    projectsById,
    revoking,
    load,
    createKey,
    revoke,
    updateProjects,
    loadActiveProjects,
  };
}
