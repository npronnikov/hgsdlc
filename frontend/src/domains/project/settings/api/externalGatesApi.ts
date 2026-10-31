import { apiRequest } from '@shared/index';

export interface ExternalAdapterConfig {
  id: string;
  project_id: string;
  provider_type: string;
  display_name: string;
  config_yaml: string;
  secret_configured: boolean;
  status: string;
  completion_mode: 'polling' | 'callback';
  completion_timeout_seconds: number;
  poll_interval_seconds: number;
  callback_token_configured: boolean;
  callback_token_issued_at: string | null;
  created_at: string;
  updated_at: string;
}

export interface AdapterMutation extends ExternalAdapterConfig {
  callback_token?: string;
}

export interface AdapterPayload {
  providerType: string;
  displayName: string;
  configYaml: string;
  secretInput?: string;
  activate?: boolean;
  completionMode: 'POLLING' | 'CALLBACK';
  completionTimeoutSeconds: number;
  pollIntervalSeconds: number;
  status?: string;
}

const base = (projectId: string) => `/projects/${encodeURIComponent(projectId)}/external-gates/adapters`;

export const listExternalAdapters = (projectId: string) =>
  apiRequest<ExternalAdapterConfig[]>(base(projectId));
export const getCallbackInfo = (projectId: string) =>
  apiRequest<{ public_base_url: string }>(`${base(projectId)}/callback-info`);
export const createExternalAdapter = (projectId: string, payload: AdapterPayload) =>
  apiRequest<AdapterMutation>(base(projectId), {
    method: 'POST',
    body: JSON.stringify({
      providerType: payload.providerType,
      displayName: payload.displayName,
      configYaml: payload.configYaml,
      secretInput: payload.secretInput,
      activate: payload.activate,
      completion_mode: payload.completionMode,
      completion_timeout_seconds: payload.completionTimeoutSeconds,
      poll_interval_seconds: payload.pollIntervalSeconds,
    }),
  });
export const updateExternalAdapter = (projectId: string, id: string, payload: Partial<AdapterPayload>) =>
  apiRequest<AdapterMutation>(`${base(projectId)}/${encodeURIComponent(id)}`, {
    method: 'PUT',
    body: JSON.stringify({
      displayName: payload.displayName,
      configYaml: payload.configYaml,
      secretInput: payload.secretInput,
      status: payload.status,
      completion_mode: payload.completionMode,
      completion_timeout_seconds: payload.completionTimeoutSeconds,
      poll_interval_seconds: payload.pollIntervalSeconds,
    }),
  });
export const rotateExternalAdapterToken = (projectId: string, id: string) =>
  apiRequest<AdapterMutation>(`${base(projectId)}/${encodeURIComponent(id)}/callback-token/rotate`, { method: 'POST' });
export const deleteExternalAdapter = (projectId: string, id: string) =>
  apiRequest<void>(`${base(projectId)}/${encodeURIComponent(id)}`, { method: 'DELETE' });
export const testExternalAdapterConnection = (projectId: string, id: string) =>
  apiRequest<{ ok: boolean; code: string; message: string; jobInfo: string | null }>(
    `${base(projectId)}/${encodeURIComponent(id)}/test-connection`, { method: 'POST' });
