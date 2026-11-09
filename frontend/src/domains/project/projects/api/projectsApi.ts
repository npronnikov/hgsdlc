/**
 * Api-слой project/projects. Все apiRequest — здесь; hooks/ui зовут только эти функции.
 *
 * Порт дословный из frontend/src/pages/Projects.jsx (loadProjects/submitForm/deleteProject) +
 * frontend/src/pages/ProjectSettings.jsx (loadSettings/saveTemplates/saveRepositories).
 *
 * Idempotency: createProject = POST /projects (idempotency).
 */

import { apiRequest, withIdempotencyKey, fetchProjectsLookup, fetchRuntimeSettingsLookup } from '@shared/index';

export interface ProjectRepository {
  alias?: string;
  repo_url?: string;
  default_branch?: string;
}

export interface Project {
  id: string;
  name: string;
  description?: string | null;
  status?: string | null;
  repo_url?: string | null;
  default_branch?: string | null;
  team_id?: string | null;
  team_name?: string | null;
  scm_provider_id?: string | null;
  resource_version?: number | null;
  repositories?: ProjectRepository[] | null;
  [key: string]: unknown;
}

export interface Team {
  id: string;
  name: string;
  status?: string | null;
  default_team?: boolean | null;
  [key: string]: unknown;
}

export interface ScmProviderOption {
  value: string;
  label: string;
  default_provider?: boolean | null;
  default_api_base_url?: string | null;
  [key: string]: unknown;
}

export interface ScmProviderConfig {
  id: string;
  enabled?: boolean;
  name: string;
  scm_provider?: string | null;
  api_base_url?: string | null;
  username?: string | null;
  token_masked?: string | null;
  [key: string]: unknown;
}

export interface RuntimeSettings {
  scm_providers?: ScmProviderOption[];
  [key: string]: unknown;
}

export interface ProjectRepositoryPayload {
  alias: string;
  repo_url: string;
  default_branch: string;
}

export interface CreateProjectPayload {
  name: string;
  description?: string;
  repo_url?: string;
  default_branch?: string;
  team_id?: string;
  scm_provider_id?: string;
  repositories: ProjectRepositoryPayload[];
}

export interface UpdateProjectPayload extends CreateProjectPayload {
  resource_version?: number | null;
}

/** GET /projects. Делегирует к @shared/api/lookups; array-guard сохранён. */
export async function listProjects(): Promise<Project[]> {
  const data = await fetchProjectsLookup<Project>();
  return Array.isArray(data) ? data : [];
}

/** GET /teams. */
export async function listTeams(): Promise<Team[]> {
  const data = await apiRequest<unknown>('/teams');
  return Array.isArray(data) ? (data as Team[]) : [];
}

/** GET /settings/scm-providers. */
export async function listScmProviderConfigs(): Promise<ScmProviderConfig[]> {
  const data = await apiRequest<unknown>('/settings/scm-providers');
  return Array.isArray(data) ? (data as ScmProviderConfig[]) : [];
}

/** GET /settings/runtime (для списка доступных scm_provider-ов в форме Projects).
 *  Делегирует к @shared/api/lookups. */
export async function getRuntimeSettings(): Promise<RuntimeSettings> {
  return fetchRuntimeSettingsLookup<RuntimeSettings>();
}

/** GET /projects/:id. */
export async function getProject(projectId: string): Promise<Project> {
  return apiRequest<Project>(`/projects/${projectId}`);
}

export type GateCommitIdentityMode = 'technical' | 'platform_user';

export interface ProjectCommitSettings {
  gate_commit_identity_mode: GateCommitIdentityMode;
  resource_version: number;
}

/** GET /projects/:id/commit-settings. */
export async function getProjectCommitSettings(projectId: string): Promise<ProjectCommitSettings> {
  return apiRequest<ProjectCommitSettings>(`/projects/${projectId}/commit-settings`);
}

/** PATCH /projects/:id/commit-settings. */
export async function updateProjectCommitSettings(
  projectId: string,
  payload: ProjectCommitSettings,
): Promise<ProjectCommitSettings> {
  return apiRequest<ProjectCommitSettings>(`/projects/${projectId}/commit-settings`, {
    method: 'PATCH',
    body: JSON.stringify(payload),
  });
}

/** POST /projects (idempotency). */
export async function createProject(payload: CreateProjectPayload): Promise<Project> {
  return apiRequest<Project>('/projects', {
    method: 'POST',
    headers: withIdempotencyKey(),
    body: JSON.stringify(payload),
  });
}

/** PATCH /projects/:id. */
export async function updateProject(
  projectId: string,
  payload: UpdateProjectPayload,
): Promise<Project> {
  return apiRequest<Project>(`/projects/${projectId}`, {
    method: 'PATCH',
    body: JSON.stringify(payload),
  });
}

/** DELETE /projects/:id — пометить неактивным. */
export async function archiveProject(projectId: string): Promise<void> {
  await apiRequest(`/projects/${projectId}`, { method: 'DELETE' });
}

/** POST /projects/:id/restore — вернуть архивный проект в активные. */
export async function restoreProject(projectId: string): Promise<Project> {
  return apiRequest<Project>(`/projects/${projectId}/restore`, { method: 'POST' });
}

/** GET /projects/:id/publication-templates. */
export async function getProjectPublicationTemplates(
  projectId: string,
): Promise<Record<string, unknown>> {
  return apiRequest<Record<string, unknown>>(`/projects/${projectId}/publication-templates`);
}

export interface ProjectPublicationTemplatesPayload {
  publish_commit_message_template: string;
  publish_pr_title_template: string;
  publish_pr_body_template: string;
  human_approval_commit_message_template: string;
  takeover_snapshot_commit_message_template: string;
  failure_snapshot_commit_message_template: string;
}

/** PUT /projects/:id/publication-templates. */
export async function updateProjectPublicationTemplates(
  projectId: string,
  payload: ProjectPublicationTemplatesPayload,
): Promise<Record<string, unknown>> {
  return apiRequest<Record<string, unknown>>(`/projects/${projectId}/publication-templates`, {
    method: 'PUT',
    body: JSON.stringify(payload),
  });
}

/** DELETE /projects/:id/publication-templates. */
export async function resetProjectPublicationTemplates(projectId: string): Promise<Record<string, unknown>> {
  return apiRequest<Record<string, unknown>>(`/projects/${projectId}/publication-templates`, {
    method: 'DELETE',
  });
}

/** PUT /settings/scm-providers/:id (для SCM Provider editor). */
export async function updateScmProviderConfig(
  providerId: string,
  payload: Record<string, unknown>,
): Promise<ScmProviderConfig> {
  return apiRequest<ScmProviderConfig>(`/settings/scm-providers/${providerId}`, {
    method: 'PATCH',
    body: JSON.stringify(payload),
  });
}

/** POST /settings/scm-providers. */
export async function createScmProviderConfig(
  payload: Record<string, unknown>,
): Promise<ScmProviderConfig> {
  return apiRequest<ScmProviderConfig>('/settings/scm-providers', {
    method: 'POST',
    body: JSON.stringify(payload),
  });
}

/** DELETE /settings/scm-providers/:id. */
export async function deleteScmProviderConfig(providerId: string): Promise<void> {
  await apiRequest(`/settings/scm-providers/${providerId}`, { method: 'DELETE' });
}
