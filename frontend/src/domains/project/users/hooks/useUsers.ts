/**
 * useUsers — state-хук для UsersPage. Изолирует load, create/update/delete user,
 * change password, нормализацию payload.
 *
 * Порт дословный из state-блока pages/Users.jsx (user-часть).
 */

import { usePermissionModal } from '@shared/rbac/PermissionModal';
import { useCallback } from 'react';
import { useTranslation } from 'react-i18next';
import { message, useServerFeedback, type ServerFeedback } from '@shared/index';
import {
  type AdminUser,
  type CreateUserPayload,
  type UpdateUserPayload,
  listUsers,
  createUser as apiCreateUser,
  updateUser as apiUpdateUser,
  changePassword as apiChangePassword,
  deleteUser as apiDeleteUser,
} from '../api';

export interface UserFormValues {
  username?: string;
  password?: string;
  display_name?: string;
  account_type?: 'global' | 'team';
  global_role?: string;
  team_role?: string;
  team_id?: string;
  enabled?: boolean;
}

export interface PasswordFormValues {
  password: string;
}

export function normalizePayload(
  values: UserFormValues,
): CreateUserPayload | UpdateUserPayload {
  const isGlobal = values.account_type === 'global';
  return {
    display_name: (values.display_name || '').trim(),
    global_role: isGlobal ? values.global_role || undefined : undefined,
    team_role: !isGlobal ? values.team_role || undefined : undefined,
    team_id: !isGlobal ? values.team_id || undefined : undefined,
    roles: undefined,
  } as CreateUserPayload | UpdateUserPayload;
}

export interface UseUsersApi {
  load: () => Promise<AdminUser[]>;
  submit: (userId: string | null, values: UserFormValues) => Promise<void>;
  changePassword: (userId: string, values: PasswordFormValues) => Promise<void>;
  confirmDelete: (user: AdminUser) => Promise<void>;
  /** Персистентная диагностика save/password (сводка + поля модалки). */
  saveFeedback: ServerFeedback;
}

export function useUsersApi(reload: () => Promise<void>): UseUsersApi {
  const modal = usePermissionModal();
  const { t } = useTranslation();
  const saveFeedback = useServerFeedback();
  const load = useCallback(async (): Promise<AdminUser[]> => {
    return listUsers();
  }, []);

  const submit = useCallback(
    async (userId: string | null, values: UserFormValues) => {
      const feedbackToken = saveFeedback.begin();
      const payload = normalizePayload(values);
      try {
        if (userId) {
          await apiUpdateUser(userId, {
            ...(payload as UpdateUserPayload),
            enabled: values.enabled,
          });
          message.success(t('users.userUpdated'));
        } else {
          await apiCreateUser({
            username: (values.username || '').trim().toLowerCase(),
            password: values.password || '',
            ...(payload as Omit<CreateUserPayload, 'username' | 'password'>),
          });
          message.success(t('users.userCreated'));
        }
        saveFeedback.clear();
        await reload();
      } catch (err) {
        // Серверная ошибка (дубликат username, слабый пароль и т.п.):
        // показываем тост (порт Users.jsx:396) и пробрасываем, чтобы
        // страница не закрывала модал и не звала reload.
        saveFeedback.fail(feedbackToken, err);
        message.errorFrom(err as Error, t('users.failedSaveUser'));
        throw err;
      }
    },
    [reload, t, saveFeedback],
  );

  const changePassword = useCallback(
    async (userId: string, values: PasswordFormValues) => {
      const feedbackToken = saveFeedback.begin();
      try {
        await apiChangePassword(userId, values.password);
        saveFeedback.clear();
        message.success(t('users.passwordChanged'));
      } catch (err) {
        // Порт Users.jsx:444. Пробрасываем, чтобы модал смены пароля не закрылся.
        saveFeedback.fail(feedbackToken, err);
        message.errorFrom(err as Error, t('users.failedChangePassword'));
        throw err;
      }
    },
    [t, saveFeedback],
  );

  const confirmDelete = useCallback(
    async (user: AdminUser) => {
      modal.confirm({
        title: t('users.deleteUserTitle', { username: user.username }),
        content: t('users.deleteUserContent'),
        okText: t('common.delete'),
        okButtonProps: { danger: true },
        cancelText: t('common.cancel'),
        onOk: async () => {
          try {
            await apiDeleteUser(user.id);
            message.success(t('users.userDeleted'));
            await reload();
          } catch (err) {
            message.errorFrom(err as Error, t('users.failedDeleteUser'));
          }
        },
      });
    },
    [modal, reload, t],
  );

  return { load, submit, changePassword, confirmDelete, saveFeedback };
}
