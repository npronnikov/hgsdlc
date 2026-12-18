/**
 * Api-слой users. Порт дословный из frontend/src/api/users.js.
 *
 * Idempotency: createUser обёрнут idempotencyHeader (POST /admin/users).
 */

import { apiRequest, withIdempotencyKey, fetchProjectsLookup } from '@shared/index';

export interface AdminUser {
  id: string;
  username: string;
  display_name?: string | null;
  global_role?: string | null;
  team_role?: string | null;
  team_id?: string | null;
  enabled?: boolean;
  created_at?: string | null;
  [key: string]: unknown;
}

export interface CreateUserPayload {
  username: string;
  password: string;
  display_name?: string;
  global_role?: string;
  team_role?: string;
  team_id?: string;
  roles?: undefined;
}

/** PATCH /admin/users/:id. `reason` относится к блокировке: журнал сохраняет его, учётная запись — нет. */
export interface UpdateUserPayload {
  display_name?: string;
  global_role?: string;
  team_role?: string;
  team_id?: string;
  enabled?: boolean;
  reason?: string;
  roles?: undefined;
}

/** Минимальная запись проекта, нужная useUsersPage (team_id + repositories для team stats).
 *  Делегирует к @shared/api/lookups; array-guard + .catch сохранены (caller ожидал `[]`
 *  при ошибке сети — это часть контракта reload). */
export interface ProjectLike {
  id: string;
  team_id?: string | null;
  name?: string;
  repositories?: { repo_url?: string; default_branch?: string }[] | null;
  status?: string | null;
}

/** GET /admin/users. */
export async function listUsers(): Promise<AdminUser[]> {
  const data = await apiRequest<unknown>('/admin/users');
  return Array.isArray(data) ? (data as AdminUser[]) : [];
}

/** GET /projects — список для useUsersPage (team stats + репозиториев). */
export async function listProjectsForUsers(): Promise<ProjectLike[]> {
  const data = await fetchProjectsLookup<ProjectLike>().catch(() => [] as ProjectLike[]);
  return Array.isArray(data) ? data : [];
}

/** POST /admin/users (idempotency). */
export async function createUser(payload: CreateUserPayload): Promise<AdminUser> {
  return apiRequest<AdminUser>('/admin/users', {
    method: 'POST',
    headers: withIdempotencyKey(),
    body: JSON.stringify(payload),
  });
}

/** PATCH /admin/users/:id. */
export async function updateUser(
  userId: string,
  payload: UpdateUserPayload,
): Promise<AdminUser> {
  return apiRequest<AdminUser>(`/admin/users/${userId}`, {
    method: 'PATCH',
    body: JSON.stringify(payload),
  });
}

/** PUT /admin/users/:id/password. */
export async function changePassword(userId: string, password: string): Promise<void> {
  await apiRequest(`/admin/users/${userId}/password`, {
    method: 'PUT',
    body: JSON.stringify({ password }),
  });
}

/** DELETE /admin/users/:id. */
export async function deleteUser(userId: string): Promise<void> {
  await apiRequest(`/admin/users/${userId}`, { method: 'DELETE' });
}
