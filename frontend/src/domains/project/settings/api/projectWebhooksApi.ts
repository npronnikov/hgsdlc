import { apiRequest } from '@shared/index';
import type {
  OutboundHookFormValues,
  ProjectOutboundWebhook,
  ProjectWebhookSettings,
} from '../model/projectWebhooks';

function basePath(projectId: string): string {
  return `/projects/${encodeURIComponent(projectId)}/webhooks`;
}

export function getProjectWebhookSettings(projectId: string): Promise<ProjectWebhookSettings> {
  return apiRequest<ProjectWebhookSettings>(`${basePath(projectId)}/settings`);
}

export function updateProjectWebhookSettings(
  projectId: string,
  payload: ProjectWebhookSettings,
): Promise<ProjectWebhookSettings> {
  return apiRequest<ProjectWebhookSettings>(`${basePath(projectId)}/settings`, {
    method: 'PUT',
    body: JSON.stringify(payload),
  });
}

export async function listProjectOutboundWebhooks(projectId: string): Promise<ProjectOutboundWebhook[]> {
  const data = await apiRequest<ProjectOutboundWebhook[]>(`${basePath(projectId)}/outbound`);
  return Array.isArray(data) ? data : [];
}

export function saveProjectOutboundWebhook(
  projectId: string,
  payload: OutboundHookFormValues,
  id: string | null,
): Promise<ProjectOutboundWebhook> {
  return apiRequest<ProjectOutboundWebhook>(
    id ? `${basePath(projectId)}/outbound/${encodeURIComponent(id)}` : `${basePath(projectId)}/outbound`,
    {
      method: id ? 'PUT' : 'POST',
      body: JSON.stringify({ ...payload, header_name: payload.header_name?.trim() || undefined }),
    },
  );
}

export function deleteProjectOutboundWebhook(projectId: string, id: string): Promise<void> {
  return apiRequest<void>(`${basePath(projectId)}/outbound/${encodeURIComponent(id)}`, {
    method: 'DELETE',
  });
}

export function resumeProjectOutboundWebhook(projectId: string, id: string): Promise<{ resumed_count: number }> {
  return apiRequest<{ resumed_count: number }>(`${basePath(projectId)}/outbound/${encodeURIComponent(id)}/resume`, {
    method: 'POST',
  });
}
