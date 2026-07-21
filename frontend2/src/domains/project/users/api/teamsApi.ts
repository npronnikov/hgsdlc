/**
 * Api-слой teams. Порт дословный из frontend/src/api/teams.js.
 *
 * Idempotency: createTeam обёрнут idempotencyHeader (POST /admin/teams).
 */

import { apiRequest, withIdempotencyKey } from '@shared/index';

export interface AdminTeam {
  id: string;
  name: string;
  status?: string | null;
  default_team?: boolean | null;
  resource_version?: number | null;
  [key: string]: unknown;
}

export interface CreateTeamPayload {
  name: string;
}

export interface UpdateTeamPayload {
  name?: string;
  status?: string;
  resource_version?: number | null;
}

/** GET /teams. */
export async function listTeams(): Promise<AdminTeam[]> {
  const data = await apiRequest<unknown>('/teams');
  return Array.isArray(data) ? (data as AdminTeam[]) : [];
}

/** GET /admin/teams. */
export async function listAdminTeams(): Promise<AdminTeam[]> {
  const data = await apiRequest<unknown>('/admin/teams');
  return Array.isArray(data) ? (data as AdminTeam[]) : [];
}

/** POST /admin/teams (idempotency). */
export async function createTeam(payload: CreateTeamPayload): Promise<AdminTeam> {
  return apiRequest<AdminTeam>('/admin/teams', {
    method: 'POST',
    headers: withIdempotencyKey(),
    body: JSON.stringify(payload),
  });
}

/** PATCH /admin/teams/:id. */
export async function updateTeam(
  teamId: string,
  payload: UpdateTeamPayload,
): Promise<AdminTeam> {
  return apiRequest<AdminTeam>(`/admin/teams/${teamId}`, {
    method: 'PATCH',
    body: JSON.stringify(payload),
  });
}
