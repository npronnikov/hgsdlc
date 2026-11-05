/**
 * Типы generic catalog editor'а. См. useCatalogEditor.ts.
 *
 * Вынесены отдельно, чтобы сам хук-файл оставался ≤400 строк (R1) и чтобы стратегии/обёртки
 * могли импортировать интерфейсы без циклических зависимостей.
 */

import type {
  CatalogVersionEntry,
  PublishVariant,
  TagSelectOption,
} from '../model/types';
import type { ServerFeedback } from '@shared/index';

/** Kind ресурса каталога. */
export type CatalogResourceKind = 'skill' | 'subagent';

/** Общее состояние ресурса, читаемое из snapshot'а api. */
export interface CatalogLoadedFields {
  resourceId: string;
  version: string;
  name: string;
  description: string;
  codingAgent: string;
  teamCode: string;
  scope: string;
  platformCode: string;
  tags: string[];
  lifecycleStatus: string;
  forkedFrom: string;
  resourceVersion: number;
  status: string;
  publicationStatus: string;
}

/** Payload save (generic часть). Стратегия мапит это на свой api-тип. */
export interface CatalogSaveArgs {
  publish: boolean;
  release: boolean;
  baseVersion: string;
  resourceVersion: number;
}

/** Set-коллекция состояний (передаётся стратегией для записи в generic state). */
export interface CatalogStateSetters {
  setResourceVersion: (v: number) => void;
  setVersionNumber: (v: string) => void;
  setBaseVersion: (v: string) => void;
  setCurrentStatus: (v: string) => void;
  setPublicationStatus: (v: string) => void;
  setScope: (v: string) => void;
  setForkedFrom: (v: string) => void;
  setResourceId: (v: string) => void;
  setCodingAgent: (v: string) => void;
  setIsNew: (v: boolean) => void;
  setIsEditing: (v: boolean) => void;
  setVersionOptions: (v: CatalogVersionEntry[]) => void;
  setSelectedResourceId: (v: string | null) => void;
}

/**
 * Стратегия: resource-specific операции.
 * Делегирует в существующие api-модули (apiRequest НЕ дублируется — R5).
 */
export interface CatalogEditorStrategy<Snapshot> {
  kind: CatalogResourceKind;
  /** GET /<resource>/<id>. */
  loadResource: (id: string) => Promise<Snapshot>;
  /** GET /<resource>/<id>/versions. */
  loadVersions: (id: string) => Promise<CatalogVersionEntry[]>;
  /** GET /<resource>/<id>/versions/<v>. */
  fetchVersion: (id: string, version: string) => Promise<Snapshot>;
  /** GET /<resource>/tags. */
  loadTags: () => Promise<TagSelectOption[]>;
  /** Извлечение общего состояния из snapshot. */
  toLoadedFields: (snapshot: Snapshot) => CatalogLoadedFields;
  /** Сообщение об ошибке при load. */
  loadErrorMessage: string;
  versionErrorMessage: string;
  /**
   * Фрагент сообщения бэкенда о «not found» (например 'Skill not found:'). Если при
   * load ошибка содержит этот фрагмент, вызывается onLoadNotFound(resourceId) — открыть
   * предзаполненную форму создания для запрошенного id (порт SkillEditor.jsx:266-274).
   */
  notFoundMessageFragment?: string;
  onLoadNotFound?: (resourceId: string) => void;
  /** Дефолты для нового ресурса. */
  defaultCodingAgent: string;
  defaultScope: string;
  defaultPlatformCode: string;
  defaultLifecycleStatus: string;
  /**
   * Применить snapshot к resource-specific стейту обёртки (вызывается ДО applyLoadedFields).
   * Используется для setPackageFiles/setFrontmatterSummary (skill) или
   * setDefinitionContent/setPublishedPrUrl (subagent).
   */
  onApplySnapshot?: (snapshot: Snapshot) => void;
  /** Сбросить resource-specific стейт в дефолт (для startCreate). */
  resetResourceState?: () => void;
  /** Валидация перед save (false = сообщение уже показано стратегией). */
  validateBeforeSave: (ctx: { scope: string }) => boolean;
  /** POST /<resource>/<id>/save (оборачивает существующий api-метод). */
  saveResource: (resourceId: string, args: CatalogSaveArgs) => Promise<Snapshot>;
  /** Применить ответ save к resource-specific стейту (например, обновить packageFiles). */
  onSaveSuccess?: (snapshot: Snapshot, args: CatalogSaveArgs) => void;
  /** Сообщения success. */
  publishSuccessMessage: (scope: string) => string;
  saveSuccessMessage: string;
  /** Заголовок save-error (если задан — оборачивается в toRussianError). */
  saveErrorRussianTitle?: string;
  /**
   * Кастомная обработка ошибки save. Если задано — вызывается вместо стандартного
   * toRussianError/плейн-текста (порт SubagentEditor.jsx:322-324: errorFrom + вариант publish).
   */
  onSaveError?: (err: unknown, publish: boolean) => void;
  /**
   * Scope, при котором publish требует confirm organization-replacement.
   * v1: skill — 'team' (командный скилл затеняет org-версию), subagent — 'organization'.
   * По умолчанию 'organization' (поведение subagent, как было в v2 до этого порта).
   */
  organizationConflictScope?: 'team' | 'organization';
  /** Дополнительный confirm перед publish organization (replace). */
  confirmOrganizationReplace?: (
    resourceId: string,
    versionOptions: CatalogVersionEntry[],
  ) => Promise<boolean>;
}

/** Опции generic hook'а. */
export interface UseCatalogEditorOptions<Snapshot> {
  strategy: CatalogEditorStrategy<Snapshot>;
  resourceIdParam?: string;
  isCreateRoute: boolean;
}

/** Generic state-интерфейс (общая часть; обёртки расширяют своими полями). */
export interface CatalogEditorCoreApi<Snapshot> {
  canManageCatalog: boolean;
  selectedResourceId: string | null;
  resourceVersion: number;
  versionNumber: string;
  baseVersion: string;
  versionOptions: CatalogVersionEntry[];
  currentStatus: string;
  name: string;
  description: string;
  resourceId: string;
  codingAgent: string;
  teamCode: string;
  scope: string;
  platformCode: string;
  tags: string[];
  tagOptions: TagSelectOption[];
  lifecycleStatus: string;
  publicationStatus: string;
  forkedFrom: string;
  isNew: boolean;
  isEditing: boolean;
  latestPublishedVersion: string;
  nextDraftVersion: string;
  publishVersion: string;
  maxPublishedMajor: number | null;
  releaseVersion: string;
  hasPublicationRequest: boolean;
  canEditCurrentDraft: boolean;
  canWithdrawPublication: boolean;
  publishDialogOpen: boolean;
  publishVariant: PublishVariant;
  setName: (v: string) => void;
  setDescription: (v: string) => void;
  setResourceId: (v: string) => void;
  setCodingAgent: (v: string) => void;
  setTeamCode: (v: string) => void;
  setScope: (v: string) => void;
  setPlatformCode: (v: string) => void;
  setTags: (v: string[]) => void;
  setLifecycleStatus: (v: string) => void;
  applySnapshot: (snapshot: Snapshot) => void;
  loadVersion: (version: string) => Promise<void>;
  beginEditDraft: () => void;
  startDraftFromPublished: () => void;
  startCreate: () => void;
  save: (args?: { publish?: boolean; release?: boolean }) => Promise<boolean>;
  openPublishDialog: () => void;
  closePublishDialog: () => void;
  setPublishVariant: (v: PublishVariant) => void;
  confirmPublish: () => Promise<void>;
  /** Персистентная диагностика save/publish (сводка + field map). */
  saveFeedback: ServerFeedback;
}
