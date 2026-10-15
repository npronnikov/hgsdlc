import { apiRequest } from './request';

export interface CodingAgentDescriptor {
  id: string;
  label: string;
  subagent_language: string;
  subagent_file_extension: string;
  subagent_template: string;
  settings_path: string;
  rules_template_supported: boolean;
  mcp_preview_supported: boolean;
}

export interface CodingAgentCatalog {
  default_coding_agent: string;
  agents: CodingAgentDescriptor[];
  reserved_repository_aliases: string[];
}

export function fetchCodingAgentCatalog(signal?: AbortSignal): Promise<CodingAgentCatalog> {
  return apiRequest<CodingAgentCatalog>('/settings/coding-agents', { signal });
}
