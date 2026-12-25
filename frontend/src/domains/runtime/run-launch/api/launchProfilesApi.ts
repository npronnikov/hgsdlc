/**
 * launchProfilesApi — именованные конфигурации запуска уровня проекта:
 * артефакт-репозиторий, режим публикации/гейта и привязки адаптеров внешних
 * гейтов. Задача (описание + файлы) — не часть конфигурации. Применяются в
 * консоль запуска явным выбором из поиска (имя/флоу). Секретов нет: только ID.
 */

import { apiRequest } from '@shared/index';

export interface LaunchProfileBindingHealth {
  node_id: string;
  adapter_id: string;
  status: 'ok' | 'disabled' | 'missing';
}

export interface ProjectLaunchProfile {
  id: string;
  project_id: string;
  project_name: string | null;
  name: string;
  flow_canonical_name: string;
  flow_repository_alias: string | null;
  publish_mode: string;
  gate_mode: string;
  external_gate_bindings: Record<string, string>;
  flow_status: 'ok' | 'missing' | 'unpublished' | 'retired';
  repository_alias_status: 'ok' | 'missing' | 'unset';
  bindings_health: LaunchProfileBindingHealth[];
  created_by: string;
  created_at: string;
  updated_at: string;
  resource_version: number;
  shared_with_product_owner: boolean;
  product_owner_repository_alias: string | null;
}

export interface SaveLaunchProfilePayload {
  name: string;
  flow_canonical_name: string;
  flow_repository_alias: string | null;
  publish_mode: string;
  gate_mode: string;
  external_gate_bindings: Record<string, string>;
  expected_resource_version: number | null;
}

/** Все конфигурации проекта (для вкладки настроек и CAS при сохранении). */
export function fetchProjectLaunchProfiles(projectId: string): Promise<ProjectLaunchProfile[]> {
  return apiRequest<ProjectLaunchProfile[]>(`/projects/${projectId}/launch-profiles`);
}

/** Конфигурации всех доступных проектов для открытия выпадающего списка. */
export function fetchAccessibleLaunchProfiles(): Promise<ProjectLaunchProfile[]> {
  return apiRequest<ProjectLaunchProfile[]>('/launch-profiles');
}

/** Кросс-проектный поиск по имени конфигурации, проекту или флоу: результат
 *  несёт всё для применения в форму — ленивых догрузок нет. */
export function searchLaunchProfiles(query: string): Promise<ProjectLaunchProfile[]> {
  return apiRequest<ProjectLaunchProfile[]>(
    `/launch-profiles/search?q=${encodeURIComponent(query)}`,
  );
}

/** Имя — ключ upsert в теле запроса: новое имя создаёт конфигурацию,
 *  существующее — обновляет её по resource_version (CAS). */
export function saveProjectLaunchProfile(
  projectId: string,
  payload: SaveLaunchProfilePayload,
): Promise<ProjectLaunchProfile> {
  return apiRequest<ProjectLaunchProfile>(
    `/projects/${projectId}/launch-profiles`,
    { method: 'PUT', body: JSON.stringify(payload) },
  );
}

export function deleteProjectLaunchProfile(projectId: string, profileId: string): Promise<void> {
  return apiRequest<void>(
    `/projects/${projectId}/launch-profiles/${profileId}`,
    { method: 'DELETE' },
  );
}

export function setProductOwnerProfileAccess(projectId: string, profileId: string, payload: {
  shared_with_product_owner: boolean;
  product_owner_repository_alias: string | null;
  expected_resource_version: number;
}): Promise<ProjectLaunchProfile> {
  return apiRequest<ProjectLaunchProfile>(
    `/projects/${projectId}/launch-profiles/${profileId}/product-owner-access`,
    { method: 'PUT', body: JSON.stringify(payload) },
  );
}

export function startProfileRun(profile: ProjectLaunchProfile, task: string, headers: Record<string, string>) {
  return apiRequest<{ run_id: string }>(`/projects/${profile.project_id}/launch-profiles/${profile.id}/runs`, {
    method: 'POST',
    headers,
    body: JSON.stringify({ feature_request: task, expected_resource_version: profile.resource_version }),
  });
}
