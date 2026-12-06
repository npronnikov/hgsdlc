import { useCallback, useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { message as notify } from '@shared/index';
import { downloadRepoChatPatch, fetchRepoChatChanges, fetchRepoChatDiff } from '../api';
import type { RepoChatChange } from '../model';

export interface UseRepoChatChangesResult {
  changes: RepoChatChange[];
  loading: boolean;
  selectedPath: string | null;
  diff: string | null;
  diffLoading: boolean;
  select: (path: string | null) => void;
  reload: () => void;
  downloadPatch: () => Promise<void>;
  downloading: boolean;
}

/** Изменения песочницы относительно базового коммита, diff выбранного файла и выгрузка патча. */
/** Имя файла патча — как в Content-Disposition сервера: {@code <alias>-chat-<id8>.patch}. */
export function patchFileName(chatId: string, repositoryAlias?: string | null): string {
  return `${repositoryAlias || 'repo'}-chat-${chatId.slice(0, 8)}.patch`;
}

export function useRepoChatChanges(
  chatId: string | undefined,
  enabled: boolean,
  revision: number,
  repositoryAlias?: string | null,
): UseRepoChatChangesResult {
  const { t } = useTranslation();
  const [changes, setChanges] = useState<RepoChatChange[]>([]);
  const [loading, setLoading] = useState(false);
  const [selectedPath, setSelectedPath] = useState<string | null>(null);
  const [diff, setDiff] = useState<string | null>(null);
  const [diffLoading, setDiffLoading] = useState(false);
  const [downloading, setDownloading] = useState(false);
  const [reloadKey, setReloadKey] = useState(0);

  const reload = useCallback(() => setReloadKey((value) => value + 1), []);

  useEffect(() => {
    setChanges([]);
    setSelectedPath(null);
    setDiff(null);
  }, [chatId]);

  useEffect(() => {
    if (!chatId || !enabled) return undefined;
    let active = true;
    setLoading(true);
    fetchRepoChatChanges(chatId)
      .then((data) => {
        if (!active) return;
        setChanges(data);
        setSelectedPath((path) => (path && data.some((change) => change.path === path) ? path : null));
      })
      .catch((error: unknown) => {
        if (active) notify.errorFrom(error, t('repoChat.errors.changes'));
      })
      .finally(() => {
        if (active) setLoading(false);
      });
    return () => {
      active = false;
    };
  }, [chatId, enabled, revision, reloadKey, t]);

  useEffect(() => {
    if (!chatId || !selectedPath) {
      setDiff(null);
      return undefined;
    }
    let active = true;
    setDiff(null);
    setDiffLoading(true);
    fetchRepoChatDiff(chatId, selectedPath)
      .then((data) => {
        if (active) setDiff(data.diff);
      })
      .catch((error: unknown) => {
        if (active) notify.errorFrom(error, t('repoChat.errors.diff'));
      })
      .finally(() => {
        if (active) setDiffLoading(false);
      });
    return () => {
      active = false;
    };
  }, [chatId, selectedPath, revision, reloadKey, t]);

  const downloadPatch = useCallback(async () => {
    if (!chatId) return;
    setDownloading(true);
    try {
      const blob = await downloadRepoChatPatch(chatId);
      const url = URL.createObjectURL(blob);
      const link = document.createElement('a');
      link.href = url;
      link.download = patchFileName(chatId, repositoryAlias);
      document.body.appendChild(link);
      link.click();
      link.remove();
      window.setTimeout(() => URL.revokeObjectURL(url), 0);
    } catch (error) {
      notify.errorFrom(error, t('repoChat.errors.patch'));
    } finally {
      setDownloading(false);
    }
  }, [chatId, repositoryAlias, t]);

  return {
    changes, loading, selectedPath, diff, diffLoading, select: setSelectedPath, reload, downloadPatch, downloading,
  };
}
