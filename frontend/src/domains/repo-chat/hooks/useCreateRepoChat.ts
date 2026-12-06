import { useCallback, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { message as notify } from '@shared/index';
import { createRepoChat } from '../api';
import type { CreateRepoChatPayload, RepoChat } from '../model';

/** Создание чата из стартового окна; ошибки валидации backend показываются уведомлением. */
export function useCreateRepoChat(): { create: (payload: CreateRepoChatPayload) => Promise<RepoChat | null>; creating: boolean } {
  const { t } = useTranslation();
  const [creating, setCreating] = useState(false);
  const create = useCallback(async (payload: CreateRepoChatPayload) => {
    setCreating(true);
    try {
      return await createRepoChat(payload);
    } catch (error) {
      notify.errorFrom(error, t('repoChat.errors.create'));
      return null;
    } finally {
      setCreating(false);
    }
  }, [t]);
  return { create, creating };
}
