/**
 * skillApi — все apiRequest для skill editor'а. UI/hooks не зовут apiRequest напрямую.
 *
 * Порт дословный из frontend/src/pages/SkillEditor.jsx (loadSkill, loadVersions,
 * handleVersionSelect, loadTemplate, saveSkill, deleteCurrentDraft, loadTags, loadPackageFiles).
 *
 * POST-мутации (saveSkill) используют idempotencyHeader() из shared (вместо uuidv4()).
 * Граница api: snake_case ответа → camelCase модели (SkillSnapshot / SkillTemplate / SkillFile).
 */

import {
  apiRequest,
  withIdempotencyKey,
} from '@shared/index';
import type {
  CatalogVersionEntry,
  SkillDraft,
  SkillFile,
  SkillSnapshot,
  SkillTemplate,
  TagSelectOption,
} from '../model/types';

const LOCKED_PUBLICATION_STATUSES = new Set(['pending_approval', 'approved', 'publishing', 'published']);

/** Сырой ответ /skills/<id>/versions (snake_case). */
interface RawVersion {
  version: string;
  status: string;
  canonical_name?: string;
  skill_id?: string;
  scope?: string;
  resource_version?: number;
}

/** Сырой ответ /skills/<id>/versions/<v>/files. */
interface RawFileMeta {
  path: string;
  is_executable?: boolean | null;
}

interface RawFileContent {
  text_content?: string;
}

/** Сырой ответ /skills/<id>/save и /skills/<id>/versions/<v>. */
interface RawSkillSnapshot {
  skill_id?: string;
  version?: string;
  name?: string;
  description?: string;
  coding_agent?: string;
  team_code?: string;
  scope?: string;
  platform_code?: string;
  tags?: string[];
  skill_kind?: string;
  lifecycle_status?: string;
  publication_status?: string;
  status?: string;
  resource_version?: number;
  forked_from?: string;
  skill_markdown?: string;
}

interface RawTemplate {
  frontmatterSummary?: string[];
  template?: string;
}

function toFiles(raw: RawFileMeta[], contents: Map<string, string>): SkillFile[] {
  return raw.map((meta) => ({
    path: meta.path,
    textContent: contents.get(meta.path) ?? '',
    isExecutable: Boolean(meta.is_executable),
  }));
}

function mapSkillSnapshot(raw: RawSkillSnapshot): SkillSnapshot {
  return {
    skillId: raw.skill_id ?? '',
    version: raw.version ?? '',
    name: raw.name ?? '',
    description: raw.description ?? '',
    codingAgent: raw.coding_agent ?? '',
    teamCode: raw.team_code ?? '',
    scope: raw.scope ?? 'organization',
    platformCode: raw.platform_code ?? 'FRONT',
    tags: raw.tags ?? [],
    skillKind: raw.skill_kind ?? '',
    lifecycleStatus: raw.lifecycle_status ?? 'active',
    publicationStatus: raw.publication_status ?? (raw.status === 'published' ? 'published' : ''),
    status: raw.status ?? '',
    resourceVersion: raw.resource_version ?? 0,
    forkedFrom: raw.forked_from ?? '',
    skillMarkdown: raw.skill_markdown ?? '',
  };
}

function mapVersions(raw: RawVersion[]): CatalogVersionEntry[] {
  return raw.map((item) => ({
    value: item.version,
    status: item.status,
    canonical: item.canonical_name,
    skillId: item.skill_id,
    scope: item.scope || 'organization',
    resourceVersion: item.resource_version ?? 0,
  }));
}

/** GET /skills/<id> — основная информация о текущей версии skill'а. */
export async function loadSkill(skillId: string): Promise<SkillSnapshot> {
  const raw = await apiRequest<RawSkillSnapshot>(`/skills/${skillId}`);
  return mapSkillSnapshot(raw);
}

/** GET /skills/<id>/versions — список версий (маппинг в CatalogVersionEntry). */
export async function listVersions(skillId: string): Promise<CatalogVersionEntry[]> {
  const raw = await apiRequest<RawVersion[]>(`/skills/${skillId}/versions`);
  return mapVersions(raw ?? []);
}

/** GET /skills/<id>/versions/<v> — конкретная версия. */
export async function fetchVersion(skillId: string, version: string): Promise<SkillSnapshot> {
  const raw = await apiRequest<RawSkillSnapshot>(`/skills/${skillId}/versions/${version}`);
  return mapSkillSnapshot(raw);
}

/** GET /skills/<id>/versions/<v>/files (+content) — пакет файлов skill'а. Порт loadPackageFiles. */
export async function fetchSkillFiles(skillId: string, version: string): Promise<SkillFile[]> {
  const meta = await apiRequest<RawFileMeta[]>(`/skills/${skillId}/versions/${version}/files`);
  const safe = Array.isArray(meta) ? meta : [];
  const contents = new Map<string, string>();
  await Promise.all(
    safe.map(async (item) => {
      const contentResponse = await apiRequest<RawFileContent>(
        `/skills/${skillId}/versions/${version}/files/content`,
        { method: 'POST', body: { path: item.path } },
      );
      contents.set(item.path, contentResponse?.text_content ?? '');
    }),
  );
  return toFiles(safe, contents);
}

/** GET /skills/tags — словарь тегов. */
export async function listSkillTags(): Promise<TagSelectOption[]> {
  const data = await apiRequest<string[]>('/skills/tags');
  return (data ?? []).map((tag) => ({ value: tag, label: tag }));
}

/** GET /skill-templates/<agent> — шаблон скилла для coding_agent. */
export async function fetchSkillTemplate(codingAgent: string): Promise<SkillTemplate> {
  const raw = await apiRequest<RawTemplate>(`/skill-templates/${codingAgent}`);
  return {
    frontmatterSummary: raw?.frontmatterSummary ?? [],
    template: raw?.template ?? '',
  };
}

/** Тело POST /skills/<id>/save (snake_case). */
interface SaveSkillRequestBody {
  name: string;
  description: string;
  skill_id: string;
  coding_agent: string;
  team_code: string;
  scope: string;
  platform_code: string;
  tags: string[];
  skill_kind: string;
  lifecycle_status: string;
  forked_from?: string;
  files: { path: string; text_content: string; is_executable: boolean }[];
  publish: boolean;
  release: boolean;
  base_version?: string;
  resource_version: number;
}

/**
 * POST /skills/<id>/save — создать/обновить skill.
 * Порт дословный saveSkill с заменой uuidv4() на idempotencyHeader().
 */
export async function saveSkill(skillId: string, draft: SkillDraft): Promise<SkillSnapshot> {
  const body: SaveSkillRequestBody = {
    name: draft.name.trim(),
    description: draft.description.trim(),
    skill_id: skillId,
    coding_agent: draft.codingAgent,
    team_code: draft.teamCode.trim(),
    scope: draft.scope,
    platform_code: draft.platformCode,
    tags: draft.tags,
    skill_kind: draft.skillKind,
    lifecycle_status: draft.lifecycleStatus,
    ...(draft.forkedFrom ? { forked_from: draft.forkedFrom } : {}),
    files: draft.files.map((item) => ({
      path: item.path,
      text_content: item.textContent ?? '',
      is_executable: !!item.isExecutable,
    })),
    publish: draft.publish,
    release: draft.release,
    ...(draft.baseVersion ? { base_version: draft.baseVersion } : {}),
    resource_version: draft.resourceVersion,
  };
  const raw = await apiRequest<RawSkillSnapshot>(`/skills/${skillId}/save`, {
    method: 'POST',
    headers: withIdempotencyKey(),
    body: body as unknown as Record<string, unknown>,
  });
  return mapSkillSnapshot(raw);
}

/** DELETE /skills/<id>/versions/<v>/draft — удалить draft. */
export async function deleteSkillDraft(skillId: string, version: string): Promise<void> {
  await apiRequest(`/skills/${skillId}/versions/${version}/draft`, { method: 'DELETE' });
}

/** Отзыв заявки на публикацию автором: PENDING_APPROVAL → DRAFT, черновик снова редактируем. */
export async function withdrawSkillPublication(skillId: string, version: string): Promise<void> {
  await apiRequest(`/publications/skills/${skillId}/versions/${version}/withdraw`, { method: 'POST' });
}

export { LOCKED_PUBLICATION_STATUSES };
