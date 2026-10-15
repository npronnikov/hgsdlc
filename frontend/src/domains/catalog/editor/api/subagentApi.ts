/**
 * subagentApi — все apiRequest для subagent editor'а.
 *
 * Порт дословный из frontend/src/pages/SubagentEditor.jsx (loadSubagent, loadVersions,
 * loadVersion, saveSubagent, loadTags). SubagentEditor использует только definition_content
 * (один markdown/toml), а не пакет файлов.
 *
 * POST-мутации используют idempotencyHeader() из shared (вместо uuidv4()).
 * Граница api: snake_case ответа → camelCase модели.
 */

import {
  apiRequest,
  withIdempotencyKey,
} from '@shared/index';
import { fetchRuntimeSettings } from '@shared/api/lookups';
import type {
  CatalogVersionEntry,
  SubagentDraft,
  SubagentSnapshot,
  TagSelectOption,
} from '../model/types';

interface RawVersion {
  version: string;
  status: string;
  publication_status?: string;
  resource_version?: number;
  scope?: string;
}

interface RawSubagentSnapshot {
  subagent_id?: string;
  version?: string;
  name?: string;
  description?: string;
  coding_agent?: string;
  team_code?: string;
  scope?: string;
  platform_code?: string;
  tags?: string[];
  lifecycle_status?: string;
  publication_status?: string;
  status?: string;
  resource_version?: number;
  forked_from?: string;
  published_pr_url?: string;
  definition_content?: string;
}

function mapSnapshot(raw: RawSubagentSnapshot): SubagentSnapshot {
  return {
    subagentId: raw.subagent_id ?? '',
    version: raw.version ?? '',
    name: raw.name ?? '',
    description: raw.description ?? '',
    codingAgent: raw.coding_agent ?? '',
    teamCode: raw.team_code ?? '',
    scope: raw.scope ?? 'team',
    platformCode: raw.platform_code ?? 'FRONT',
    tags: raw.tags ?? [],
    lifecycleStatus: raw.lifecycle_status ?? 'active',
    publicationStatus: raw.publication_status ?? (raw.status === 'published' ? 'published' : ''),
    status: raw.status ?? '',
    resourceVersion: raw.resource_version ?? 0,
    forkedFrom: raw.forked_from ?? '',
    publishedPrUrl: raw.published_pr_url ?? '',
    definitionContent: raw.definition_content ?? '',
  };
}

export async function fetchSubagentRuntimeCodingAgent(): Promise<string> {
  const settings = await fetchRuntimeSettings();
  return settings.coding_agent?.trim().toLowerCase() || '';
}

function mapVersions(raw: RawVersion[]): CatalogVersionEntry[] {
  return raw.map((item) => ({
    value: item.version,
    status: item.status,
    publicationStatus: item.publication_status,
    resourceVersion: item.resource_version ?? 0,
    scope: item.scope || 'organization',
  }));
}

/** GET /subagents/<id>. */
export async function loadSubagent(subagentId: string): Promise<SubagentSnapshot> {
  const raw = await apiRequest<RawSubagentSnapshot>(`/subagents/${subagentId}`);
  return mapSnapshot(raw);
}

/** GET /subagents/<id>/versions. */
export async function listSubagentVersions(subagentId: string): Promise<CatalogVersionEntry[]> {
  const raw = await apiRequest<RawVersion[]>(`/subagents/${subagentId}/versions`);
  return mapVersions(raw ?? []);
}

/** GET /subagents/<id>/versions/<v>. */
export async function fetchSubagentVersion(subagentId: string, version: string): Promise<SubagentSnapshot> {
  const raw = await apiRequest<RawSubagentSnapshot>(`/subagents/${subagentId}/versions/${version}`);
  return mapSnapshot(raw);
}

/** GET /subagents/tags. */
export async function listSubagentTags(): Promise<TagSelectOption[]> {
  const data = await apiRequest<string[]>('/subagents/tags');
  return (data ?? []).map((tag) => ({ value: tag, label: tag }));
}

/** Тело POST /subagents/<id>/save (snake_case). */
interface SaveSubagentRequestBody {
  name: string;
  description: string;
  subagent_id: string;
  coding_agent: string;
  team_code: string;
  platform_code: string;
  tags: string[];
  scope: string;
  lifecycle_status: string;
  forked_from: string | null;
  forked_by: null;
  source_ref: null;
  source_path: null;
  definition_content: string;
  publish: boolean;
  release: boolean;
  base_version: string;
  resource_version: number;
}

/** POST /subagents/<id>/save. Порт saveSubagent (заменяем uuidv4 на idempotencyHeader). */
export async function saveSubagent(subagentId: string, draft: SubagentDraft): Promise<SubagentSnapshot> {
  const body: SaveSubagentRequestBody = {
    name: draft.name.trim(),
    description: draft.description.trim(),
    subagent_id: subagentId,
    coding_agent: draft.codingAgent,
    team_code: draft.teamCode.trim(),
    platform_code: draft.platformCode,
    tags: draft.tags,
    scope: draft.scope,
    lifecycle_status: draft.lifecycleStatus,
    forked_from: draft.forkedFrom || null,
    forked_by: null,
    source_ref: null,
    source_path: null,
    definition_content: draft.definitionContent,
    publish: draft.publish,
    release: draft.release,
    base_version: draft.baseVersion,
    resource_version: draft.resourceVersion,
  };
  const raw = await apiRequest<RawSubagentSnapshot>(`/subagents/${subagentId}/save`, {
    method: 'POST',
    headers: withIdempotencyKey(),
    body: body as unknown as Record<string, unknown>,
  });
  return mapSnapshot(raw);
}

/** Отзыв заявки на публикацию автором: PENDING_APPROVAL → DRAFT, черновик снова редактируем. */
export async function withdrawSubagentPublication(subagentId: string, version: string): Promise<void> {
  await apiRequest(`/publications/subagents/${subagentId}/versions/${version}/withdraw`, { method: 'POST' });
}
