/**
 * useTeams — state-хук для UsersPage. Инкапсулирует load, create/update/archive/restore team.
 *
 * Порт дословный из state-блока pages/Users.jsx (team-часть).
 */

import { usePermissionModal } from '@shared/rbac/PermissionModal';
import { useCallback } from 'react';
import { useTranslation } from 'react-i18next';
import { message, useServerFeedback, type ServerFeedback } from '@shared/index';
import {
  type AdminTeam,
  type CreateTeamPayload,
  type UpdateTeamPayload,
  listAdminTeams,
  createTeam as apiCreateTeam,
  updateTeam as apiUpdateTeam,
} from '../api';

export interface TeamFormValues {
  name?: string;
  default_team?: boolean;
  status?: string;
}

export interface UseTeamsApi {
  load: () => Promise<AdminTeam[]>;
  submit: (team: AdminTeam | null, values: TeamFormValues) => Promise<void>;
  confirmStatusChange: (team: AdminTeam, status: string) => Promise<void>;
  /** Персистентная диагностика save team (сводка + поля модалки). */
  saveFeedback: ServerFeedback;
}

export function useTeamsApi(reload: () => Promise<void>): UseTeamsApi {
  const modal = usePermissionModal();
  const { t } = useTranslation();
  const saveFeedback = useServerFeedback();
  const load = useCallback(async (): Promise<AdminTeam[]> => {
    return listAdminTeams();
  }, []);

  const submit = useCallback(
    async (team: AdminTeam | null, values: TeamFormValues) => {
      const feedbackToken = saveFeedback.begin();
      try {
        if (team) {
          await apiUpdateTeam(team.id, {
            name: (values.name || '').trim(),
            status: values.status,
            resource_version: team.resource_version ?? null,
          });
          message.success(t('users.teamUpdated'));
        } else {
          await apiCreateTeam({
            name: (values.name || '').trim(),
          });
          message.success(t('users.teamCreated'));
        }
        saveFeedback.clear();
        await reload();
      } catch (err) {
        // Серверная ошибка (конфликт resource_version при rename и т.п.):
        // показываем тост (порт Users.jsx:425) и пробрасываем, чтобы
        // страница не закрывала модал и не звала reload.
        saveFeedback.fail(feedbackToken, err);
        message.errorFrom(err as Error, t('users.failedSaveTeam'));
        throw err;
      }
    },
    [reload, t, saveFeedback],
  );

  const confirmStatusChange = useCallback(
    async (team: AdminTeam, status: string) => {
      const isArchive = status === 'archived';
      modal.confirm({
        title: isArchive
          ? t('users.archiveTeamTitle', { name: team.name })
          : t('users.restoreTeamTitle', { name: team.name }),
        content: isArchive
          ? t('users.archiveTeamContent')
          : t('users.restoreTeamContent'),
        okText: isArchive ? t('users.archive') : t('users.restore'),
        okButtonProps: isArchive ? { danger: true } : undefined,
        cancelText: t('common.cancel'),
        onOk: async () => {
          try {
            await apiUpdateTeam(team.id, {
              status,
              resource_version: team.resource_version ?? null,
            });
            message.success(isArchive ? t('users.teamArchived') : t('users.teamRestored'));
            await reload();
          } catch (err) {
            message.errorFrom(err as Error, t('users.failedUpdateTeam'));
          }
        },
      });
    },
    [modal, reload, t],
  );

  return { load, submit, confirmStatusChange, saveFeedback };
}

export type { CreateTeamPayload, UpdateTeamPayload };
