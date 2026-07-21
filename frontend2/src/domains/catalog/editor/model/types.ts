/**
 * Типы редактора каталога (skills/subagents).
 * snake_case на границе api → camelCase в модели (как в listings/model/types.ts).
 *
 * Порт дословный из frontend/src/pages/{SkillEditor,SubagentEditor}.jsx:
 *   - SkillFile / SubagentDefinition — пакет файлов skill'а;
 *   - CatalogVersionEntry (editor) — элемент списка версий со всеми полями source;
 *   - SkillDraft / SubagentDraft — payload мутации /save (POST) c publish/release/version strategy;
 *   - SkillTemplate — ответ /skill-templates/<agent>.
 */

/** Lifecycle publications статусы (LOCKED_PUBLICATION_STATUSES source). */
export type PublicationStatus =
  | 'pending_approval'
  | 'approved'
  | 'publishing'
  | 'published'
  | 'failed'
  | 'rejected'
  | 'publish_failed'
  | 'draft'
  | (string & {});

/** Элемент списка версий (editor). Порт load{Skill,Subagent}Versions map. */
export interface CatalogVersionEntry {
  /** "1.2" (без префикса v). */
  value: string;
  /** 'published' | 'draft' | … */
  status: string;
  /** publication_status для subagents (subagent-only). */
  publicationStatus?: string;
  /** resource_version (optimistic concurrency). */
  resourceVersion: number;
  /** scope ('team' | 'organization'). Дефолт — 'organization'. */
  scope: string;
  /** canonical_name для skill (skill-only). */
  canonical?: string;
  /** skill_id/subagent_id. */
  skillId?: string;
}

/** Skill-файл (SKILL.md + ресурсы). Порт DEFAULT_SKILL_FILE + skill files content. */
export interface SkillFile {
  /** Путь ('SKILL.md' или 'references/x.md'). */
  path: string;
  /** Текстовое содержимое файла. */
  textContent: string;
  /** Флаг исполняемости (для shell-скриптов). */
  isExecutable: boolean;
}

/** Снапшот редактируемого скилла — POST /skills/<id>/save body. */
export interface SkillDraft {
  name: string;
  description: string;
  skillId: string;
  codingAgent: string;
  teamCode: string;
  scope: string;
  platformCode: string;
  tags: string[];
  skillKind: string;
  lifecycleStatus: string;
  forkedFrom?: string;
  files: SkillFile[];
  publish: boolean;
  release: boolean;
  baseVersion?: string;
  resourceVersion: number;
}

/** Снапшот редактируемого сабагента — POST /subagents/<id>/save body. */
export interface SubagentDraft {
  name: string;
  description: string;
  subagentId: string;
  codingAgent: string;
  teamCode: string;
  platformCode: string;
  tags: string[];
  scope: string;
  lifecycleStatus: string;
  forkedFrom: string | null;
  forkedBy: null;
  sourceRef: null;
  sourcePath: null;
  definitionContent: string;
  publish: boolean;
  release: boolean;
  baseVersion: string;
  resourceVersion: number;
}

/** Ответ /skills/<id>/save или /skills/<id>/versions/<v>. */
export interface SkillSnapshot {
  skillId: string;
  version: string;
  name: string;
  description: string;
  codingAgent: string;
  teamCode: string;
  scope: string;
  platformCode: string;
  tags: string[];
  skillKind: string;
  lifecycleStatus: string;
  publicationStatus: string;
  publicationStatusCode?: string;
  status: string;
  resourceVersion: number;
  forkedFrom: string;
  skillMarkdown: string;
}

/** Ответ /subagents/<id>/save или /subagents/<id>/versions/<v>. */
export interface SubagentSnapshot {
  subagentId: string;
  version: string;
  name: string;
  description: string;
  codingAgent: string;
  teamCode: string;
  scope: string;
  platformCode: string;
  tags: string[];
  lifecycleStatus: string;
  publicationStatus: string;
  status: string;
  resourceVersion: number;
  forkedFrom: string;
  publishedPrUrl: string;
  definitionContent: string;
}

/** Ответ /skill-templates/<agent> (frontmatterSummary + template text). */
export interface SkillTemplate {
  frontmatterSummary: string[];
  template: string;
}

/** Опция для <Select mode="tags">. */
export interface TagSelectOption {
  value: string;
  label: string;
}

/** Стратегия публикации: minor (publish) vs major (release/breaking). */
export type PublishVariant = 'minor' | 'major';
