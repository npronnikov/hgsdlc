/**
 * useUsers — state-хук для UsersPage. Изолирует load, create/update/delete user,
 * change password, нормализацию payload.
 *
 * Порт дословный из state-блока pages/Users.jsx (user-часть).
 */

import { useCallback } from 'react';
import { Modal } from 'antd';
import { message } from '@shared/index';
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
}

export function useUsersApi(reload: () => Promise<void>): UseUsersApi {
  const load = useCallback(async (): Promise<AdminUser[]> => {
    return listUsers();
  }, []);

  const submit = useCallback(
    async (userId: string | null, values: UserFormValues) => {
      const payload = normalizePayload(values);
      try {
        if (userId) {
          await apiUpdateUser(userId, {
            ...(payload as UpdateUserPayload),
            enabled: values.enabled,
          });
          message.success('User updated');
        } else {
          await apiCreateUser({
            username: (values.username || '').trim().toLowerCase(),
            password: values.password || '',
            ...(payload as Omit<CreateUserPayload, 'username' | 'password'>),
          });
          message.success('User created');
        }
        await reload();
      } catch (err) {
        // Серверная ошибка (дубликат username, слабый пароль и т.п.):
        // показываем тост (порт Users.jsx:396) и пробрасываем, чтобы
        // страница не закрывала модал и не звала reload.
        message.errorFrom(err as Error, 'Failed to save user');
        throw err;
      }
    },
    [reload],
  );

  const changePassword = useCallback(
    async (userId: string, values: PasswordFormValues) => {
      try {
        await apiChangePassword(userId, values.password);
        message.success('Password changed');
      } catch (err) {
        // Порт Users.jsx:444. Пробрасываем, чтобы модал смены пароля не закрылся.
        message.errorFrom(err as Error, 'Failed to change password');
        throw err;
      }
    },
    [],
  );

  const confirmDelete = useCallback(
    async (user: AdminUser) => {
      Modal.confirm({
        title: `Delete user "${user.username}"?`,
        content: 'This action cannot be undone.',
        okText: 'Delete',
        okButtonProps: { danger: true },
        cancelText: 'Cancel',
        onOk: async () => {
          try {
            await apiDeleteUser(user.id);
            message.success('User deleted');
            await reload();
          } catch (err) {
            message.errorFrom(err as Error, 'Failed to delete user');
          }
        },
      });
    },
    [reload],
  );

  return { load, submit, changePassword, confirmDelete };
}
