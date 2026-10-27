/**
 * externalGatesApi — REST /external-gates/adapters для секции Settings → External Gates.
 * Секрет write-only: бэкенд возвращает только secret_configured, значение не ходит.
 */

import { apiRequest } from '@shared/index';

export interface ExternalAdapterConfig {
  id: string;
  team_id: string;
  provider_type: string;
  display_name: string;
  config_yaml: string;
  config_sha256: string;
  secret_configured: boolean;
  status: string;
  completion_mode: string;
  completion_timeout_seconds: number;
  poll_interval_seconds: number;
  callback_api_key_id?: string | null;
  created_at: string;
  updated_at: string;
}

/** Completion-параметры адаптера — поля БД, не часть provider-YAML. */
export interface AdapterCompletionPayload {
  completionMode?: string;
  completionTimeoutSeconds?: number;
  pollIntervalSeconds?: number;
  /** UUID API-ключа, которым внешний колбек обязана авторизоваться (callback-режим). */
  callbackApiKey?: string | null;
}

export interface ExternalAdapterCreatePayload extends AdapterCompletionPayload {
  id: string;
  providerType: string;
  displayName: string;
  configYaml: string;
  secretInput: string;
  activate: boolean;
}

export interface ExternalAdapterUpdatePayload extends AdapterCompletionPayload {
  displayName?: string;
  configYaml?: string;
  secretInput?: string;
  status?: string;
}

export interface TestConnectionResult {
  ok: boolean;
  code: string;
  message: string;
  jobInfo: string | null;
}

export interface ManageableTeam {
  id: string;
  name: string;
}

/** Команды, чьи настройки доступны: ADMIN — все, FLOW_CONFIGURATOR — своя. */
export function fetchManageableTeams(): Promise<ManageableTeam[]> {
  return apiRequest<ManageableTeam[]>('/team-settings/teams');
}

const teamAdaptersBase = (teamId: string): string => `/teams/${encodeURIComponent(teamId)}/external-gates/adapters`;

export function listExternalAdapters(teamId: string): Promise<ExternalAdapterConfig[]> {
  return apiRequest<ExternalAdapterConfig[]>(teamAdaptersBase(teamId));
}

export function createExternalAdapter(teamId: string, payload: ExternalAdapterCreatePayload): Promise<ExternalAdapterConfig> {
  return apiRequest<ExternalAdapterConfig>(teamAdaptersBase(teamId), {
    method: 'POST',
    body: JSON.stringify({
      id: payload.id,
      providerType: payload.providerType,
      displayName: payload.displayName,
      configYaml: payload.configYaml,
      secretInput: payload.secretInput,
      activate: payload.activate,
      completion_mode: payload.completionMode,
      completion_timeout_seconds: payload.completionTimeoutSeconds,
      poll_interval_seconds: payload.pollIntervalSeconds,
      callback_api_key_id: payload.callbackApiKey ?? null,
    }),
  });
}

export function updateExternalAdapter(teamId: string, id: string, payload: ExternalAdapterUpdatePayload): Promise<ExternalAdapterConfig> {
  return apiRequest<ExternalAdapterConfig>(`${teamAdaptersBase(teamId)}/${encodeURIComponent(id)}`, {
    method: 'PUT',
    body: JSON.stringify({
      displayName: payload.displayName,
      configYaml: payload.configYaml,
      secretInput: payload.secretInput,
      status: payload.status,
      completion_mode: payload.completionMode,
      completion_timeout_seconds: payload.completionTimeoutSeconds,
      poll_interval_seconds: payload.pollIntervalSeconds,
      callback_api_key_id: payload.callbackApiKey ?? null,
    }),
  });
}

export function deleteExternalAdapter(teamId: string, id: string): Promise<void> {
  return apiRequest<void>(`${teamAdaptersBase(teamId)}/${encodeURIComponent(id)}`, {
    method: 'DELETE',
  });
}

export function testExternalAdapterConnection(teamId: string, id: string): Promise<TestConnectionResult> {
  return apiRequest<TestConnectionResult>(`${teamAdaptersBase(teamId)}/${encodeURIComponent(id)}/test-connection`, {
    method: 'POST',
  });
}
