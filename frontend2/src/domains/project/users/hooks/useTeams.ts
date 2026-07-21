/**
 * useTeams — state-хук для UsersPage. Инкапсулирует load, create/update/archive/restore team.
 *
 * Порт дословный из state-блока pages/Users.jsx (team-часть).
 */

import { useCallback } from 'react';
import { Modal } from 'antd';
import { message } from '@shared/index';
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
}

export function useTeamsApi(reload: () => Promise<void>): UseTeamsApi {
  const load = useCallback(async (): Promise<AdminTeam[]> => {
    return listAdminTeams();
  }, []);

  const submit = useCallback(
    async (team: AdminTeam | null, values: TeamFormValues) => {
      try {
        if (team) {
          await apiUpdateTeam(team.id, {
            name: (values.name || '').trim(),
            status: values.status,
            resource_version: team.resource_version ?? null,
          });
          message.success('Team updated');
        } else {
          await apiCreateTeam({
            name: (values.name || '').trim(),
          });
          message.success('Team created');
        }
        await reload();
      } catch (err) {
        // Серверная ошибка (конфликт resource_version при rename и т.п.):
        // показываем тост (порт Users.jsx:425) и пробрасываем, чтобы
        // страница не закрывала модал и не звала reload.
        message.errorFrom(err as Error, 'Failed to save team');
        throw err;
      }
    },
    [reload],
  );

  const confirmStatusChange = useCallback(
    async (team: AdminTeam, status: string) => {
      const isArchive = status === 'archived';
      Modal.confirm({
        title: `${isArchive ? 'Archive' : 'Restore'} team "${team.name}"?`,
        content: isArchive
          ? 'Users and projects stay linked to the team. You can restore it later.'
          : 'Team will become active again.',
        okText: isArchive ? 'Archive' : 'Restore',
        okButtonProps: isArchive ? { danger: true } : undefined,
        cancelText: 'Cancel',
        onOk: async () => {
          try {
            await apiUpdateTeam(team.id, {
              status,
              resource_version: team.resource_version ?? null,
            });
            message.success(isArchive ? 'Team archived' : 'Team restored');
            await reload();
          } catch (err) {
            message.errorFrom(err as Error, 'Failed to update team');
          }
        },
      });
    },
    [reload],
  );

  return { load, submit, confirmStatusChange };
}

export type { CreateTeamPayload, UpdateTeamPayload };
