/**
 * useSubagentEditor — обёртка над generic useCatalogEditor для subagent.
 *
 * Сохраняет исходный контракт SubagentEditorApi (consumers не править). Добавляет над generic
 * core'ом resource-specific state/actions:
 *   - definitionContent (формат и шаблон из справочника backend);
 *   - publishedPrUrl (ссылка на PR для organization scope);
 *   - applyAgentTemplate (смена coding_agent с reset на дефолт-шаблон);
 *   - saving флаг (subagent показывает loading-состояние);
 *   - editorLanguage ('toml' | 'markdown') и versionSelectOptions (с publication_status).
 *
 * Сетевые вызовы — через существующие api/subagentApi.ts (R5: apiRequest только там).
 */

import { useCallback, useEffect, useRef, useState } from 'react';
import { Modal } from 'antd';
import { useTranslation } from 'react-i18next';
import { useCodingAgents } from '@shared/hooks/useCodingAgents';
import { message, toRussianError } from '@shared/index';
import { hasPublishedOrganizationConflict } from '../../lib/catalogPublishGuard';
import {
  fetchSubagentVersion,
  fetchSubagentRuntimeCodingAgent,
  listSubagentTags,
  listSubagentVersions,
  loadSubagent,
  saveSubagent,
  withdrawSubagentPublication,
} from '../api/subagentApi';
import type {
  CatalogVersionEntry,
  SubagentSnapshot,
  TagSelectOption,
} from '../model/types';
import { useCatalogEditor } from './useCatalogEditor';
import type { CatalogEditorStrategy } from './catalogEditorTypes';

const LOCKED_PUBLICATION_STATUSES = new Set(['pending_approval', 'approved', 'publishing', 'published']);

export interface SubagentEditorState {
  selectedSubagentId: string | null;
  resourceVersion: number;
  subagentVersion: string;
  baseVersion: string;
  versionOptions: CatalogVersionEntry[];
  currentStatus: string;
  name: string;
  description: string;
  subagentId: string;
  codingAgent: string;
  teamCode: string;
  scope: string;
  platformCode: string;
  tags: string[];
  tagOptions: TagSelectOption[];
  lifecycleStatus: string;
  publicationStatus: string;
  publishedPrUrl: string;
  forkedFrom: string;
  definitionContent: string;
  isNewSubagent: boolean;
  isEditing: boolean;
  saving: boolean;
  publishDialogOpen: boolean;
  publishVariant: 'minor' | 'major';
}

export interface SubagentEditorApi extends SubagentEditorState {
  canManageCatalog: boolean;
  isReadOnly: boolean;
  editorLanguage: string;
  definitionFileExtension: string;
  versionSelectOptions: { value: string; label: string }[];
  latestPublishedVersion: string;
  nextDraftVersion: string;
  publishVersion: string;
  maxPublishedMajor: number | null;
  releaseVersion: string;
  hasPublicationRequest: boolean;
  canEditCurrentDraft: boolean;
  canWithdrawPublication: boolean;
  withdrawPublication: () => Promise<void>;
  setName: (v: string) => void;
  setDescription: (v: string) => void;
  setSubagentId: (v: string) => void;
  applyAgentTemplate: (v: string) => void;
  setTeamCode: (v: string) => void;
  setScope: (v: string) => void;
  setPlatformCode: (v: string) => void;
  setTags: (v: string[]) => void;
  setDefinitionContent: (v: string) => void;
  loadVersion: (version: string) => Promise<void>;
  beginEditDraft: () => void;
  startDraftFromPublished: () => void;
  startCreate: () => void;
  save: (args?: { publish?: boolean; release?: boolean }) => Promise<boolean>;
  openPublishDialog: () => void;
  closePublishDialog: () => void;
  setPublishVariant: (v: 'minor' | 'major') => void;
  reloadCurrent: () => Promise<void>;
}

export interface UseSubagentEditorArgs {
  subagentIdParam?: string;
  isCreateRoute: boolean;
}

// === Контейнер зеркал core-state ============================================
// Стратегия (валидация/save) читает текущие значения через refs.
class SubagentEditorMirror {
  name = '';
  description = '';
  resourceId = '';
  codingAgent = '';
  teamCode = '';
  scope = 'team';
  platformCode = 'FRONT';
  tags: string[] = [];
  lifecycleStatus = 'active';
  forkedFrom = '';
  resourceVersion = 0;
  versionNumber = '';
  baseVersion = '';
  latestPublishedVersion = '';
  selectedResourceId: string | null = null;
}

export function useSubagentEditor(args: UseSubagentEditorArgs): SubagentEditorApi {
  const { subagentIdParam, isCreateRoute } = args;
  const { t } = useTranslation();
  const { agents } = useCodingAgents();
  const defaultDefinition = useCallback((agent: string): string =>
    agents.find((item) => item.id === agent)?.subagent_template || '', [agents]);

  // resource-specific state
  const [definitionContent, setDefinitionContent] = useState<string>('');
  const [defaultCodingAgent, setDefaultCodingAgent] = useState<string>('');
  const [publishedPrUrl, setPublishedPrUrl] = useState<string>('');
  const [saving, setSaving] = useState<boolean>(false);

  // refs для strategy callbacks
  const definitionContentRef = useRef(definitionContent);
  definitionContentRef.current = definitionContent;
  const mirrorRef = useRef<SubagentEditorMirror>(new SubagentEditorMirror());

  // === Стратегия =============================================================
  const strategy: CatalogEditorStrategy<SubagentSnapshot> = {
    kind: 'subagent',
    loadResource: (id) => loadSubagent(id),
    loadVersions: (id) => listSubagentVersions(id),
    fetchVersion: (id, version) => fetchSubagentVersion(id, version),
    loadTags: () => listSubagentTags(),
    loadErrorMessage: t('catalog.loadSubagentFailed'),
    versionErrorMessage: t('catalog.loadVersionFailed'),
    defaultCodingAgent,
    defaultScope: 'team',
    defaultPlatformCode: 'FRONT',
    defaultLifecycleStatus: 'active',
    toLoadedFields: (data) => ({
      resourceId: data.subagentId,
      version: data.version,
      name: data.name,
      description: data.description,
      codingAgent: data.codingAgent,
      teamCode: data.teamCode,
      scope: data.scope,
      platformCode: data.platformCode,
      tags: data.tags,
      lifecycleStatus: data.lifecycleStatus,
      forkedFrom: data.forkedFrom,
      resourceVersion: data.resourceVersion,
      status: data.status,
      publicationStatus: data.publicationStatus,
    }),
    onApplySnapshot: (data) => {
      setDefinitionContent(data.definitionContent || defaultDefinition(data.codingAgent || defaultCodingAgent));
      setPublishedPrUrl(data.publishedPrUrl);
    },
    resetResourceState: () => {
      setDefinitionContent(defaultCodingAgent ? defaultDefinition(defaultCodingAgent) : '');
      setPublishedPrUrl('');
    },
    validateBeforeSave: () => {
      const m = mirrorRef.current;
      if (!m.name.trim()) {
        message.error(t('catalog.nameRequired'));
        return false;
      }
      if (!m.description.trim()) {
        message.error(t('catalog.descriptionRequired'));
        return false;
      }
      if (!m.resourceId.trim()) {
        message.error(t('catalog.subagentIdRequired'));
        return false;
      }
      if (!m.codingAgent) {
        message.error(t('catalog.codingAgentIdRequired'));
        return false;
      }
      if (!m.teamCode.trim()) {
        message.error(t('catalog.teamCodeIdRequired'));
        return false;
      }
      if (!definitionContentRef.current.trim()) {
        message.error(t('catalog.definitionContentRequired'));
        return false;
      }
      return true;
    },
    saveResource: async (subagentIdValue, saveArgs) => {
      const m = mirrorRef.current;
      setSaving(true);
      try {
        return await saveSubagent(subagentIdValue, {
          name: m.name,
          description: m.description,
          subagentId: subagentIdValue,
          codingAgent: m.codingAgent,
          teamCode: m.teamCode,
          platformCode: m.platformCode,
          tags: m.tags,
          scope: m.scope,
          lifecycleStatus: m.lifecycleStatus,
          forkedFrom: m.forkedFrom || null,
          forkedBy: null,
          sourceRef: null,
          sourcePath: null,
          definitionContent: definitionContentRef.current,
          publish: saveArgs.publish,
          release: saveArgs.release,
          baseVersion: saveArgs.baseVersion,
          resourceVersion: saveArgs.resourceVersion,
        });
      } finally {
        setSaving(false);
      }
    },
    publishSuccessMessage: () => t('catalog.publicationRequestCreated'),
    saveSuccessMessage: t('catalog.subagentSaved'),
    // Порт SubagentEditor.jsx:322-324: errorFrom показывает причину с бэкенда +
    // разный fallback для publish/save (skill использует toRussianError — там saveErrorRussianTitle).
    onSaveError: (err, publish) => message.errorFrom(
      err,
      publish ? t('catalog.publishSubagentFailed') : t('catalog.saveSubagentFailed'),
    ),
    confirmOrganizationReplace: (subagentIdValue, versionOptions) => (
      new Promise<boolean>((resolve) => {
        if (!hasPublishedOrganizationConflict(versionOptions)) {
          resolve(true);
          return;
        }
        Modal.confirm({
          title: t('catalog.replaceOrgSubagentTitle'),
          content: t('catalog.replaceOrgSubagentContent', { id: subagentIdValue }),
          okText: t('catalog.replace'),
          cancelText: t('common.cancel'),
          onOk: () => resolve(true),
          onCancel: () => resolve(false),
        });
      })
    ),
  };

  const core = useCatalogEditor<SubagentSnapshot>({
    strategy,
    resourceIdParam: subagentIdParam,
    isCreateRoute,
  });

  // === Sync mirror after each render =========================================
  const m = mirrorRef.current;
  m.name = core.name;
  m.description = core.description;
  m.resourceId = core.resourceId;
  m.codingAgent = core.codingAgent;
  m.teamCode = core.teamCode;
  m.scope = core.scope;
  m.platformCode = core.platformCode;
  m.tags = core.tags;
  m.lifecycleStatus = core.lifecycleStatus;
  m.forkedFrom = core.forkedFrom;
  m.resourceVersion = core.resourceVersion;
  m.versionNumber = core.versionNumber;
  m.baseVersion = core.baseVersion;
  m.latestPublishedVersion = core.latestPublishedVersion;
  m.selectedResourceId = core.selectedResourceId;

  // === applyAgentTemplate (смена coding_agent + reset на дефолт-шаблон) =====
  const applyAgentTemplate = useCallback((nextAgent: string): void => {
    const currentAgent = mirrorRef.current.codingAgent;
    core.setCodingAgent(nextAgent);
    const currentDefinition = definitionContentRef.current;
    if (!currentDefinition.trim() || currentDefinition === defaultDefinition(currentAgent)) {
      setDefinitionContent(defaultDefinition(nextAgent));
    }
  }, [core, defaultDefinition]);

  useEffect(() => {
    let active = true;
    void fetchSubagentRuntimeCodingAgent()
      .then((agent) => { if (active) setDefaultCodingAgent(agent); })
      .catch((err) => { if (active) message.errorFrom(err, t('catalog.loadSubagentFailed')); });
    return () => { active = false; };
  }, [t]);

  useEffect(() => {
    if (core.isNew && !core.codingAgent && defaultCodingAgent) {
      applyAgentTemplate(defaultCodingAgent);
    }
  }, [core.isNew, core.codingAgent, defaultCodingAgent, applyAgentTemplate]);

  const isReadOnly = !core.isEditing || !core.canManageCatalog;
  const selectedDescriptor = agents.find((agent) => agent.id === core.codingAgent);
  const editorLanguage = selectedDescriptor?.subagent_language || 'plaintext';
  const definitionFileExtension = selectedDescriptor?.subagent_file_extension || '';
  useEffect(() => {
    if (selectedDescriptor) {
      setDefinitionContent((current) => current.trim() ? current : selectedDescriptor.subagent_template);
    }
  }, [selectedDescriptor]);
  const versionSelectOptions = core.versionOptions.map((item) => ({
    value: item.value,
    label: `${item.value} · ${item.status}${item.publicationStatus ? ` · ${item.publicationStatus}` : ''}`,
  }));

  const reloadCurrent = useCallback(async (): Promise<void> => {
    if (core.selectedResourceId) {
      // Повторно грузим через reload — loadResourceData встроенный в core приватный,
      // используем loadVersion с текущей версией или applySnapshot через публичный API.
      try {
        const snapshot = await loadSubagent(core.selectedResourceId);
        core.applySnapshot(snapshot);
      } catch (err) {
        message.errorFrom(err, t('catalog.loadSubagentFailed'));
      }
    }
  }, [core, t]);

  // LOCKED_PUBLICATION_STATUSES экспортируется из hook-файла для сохранения контракта
  // (потребители subagent отдельные, но единый источник определений здесь).
  void LOCKED_PUBLICATION_STATUSES;

  // === withdrawPublication (T1: автор отзывает собственную заявку) ==========
  const withdrawPublication = useCallback(async (): Promise<void> => {
    const targetId = core.selectedResourceId;
    const version = core.versionNumber;
    if (!targetId || !version) return;
    Modal.confirm({
      title: t('catalog.withdrawPublicationTitle'),
      content: t('catalog.withdrawPublicationContent', { id: targetId, version }),
      okText: t('catalog.withdrawPublication'), cancelText: t('common.cancel'),
      onOk: async () => {
        try {
          await withdrawSubagentPublication(targetId, version);
          message.success(t('catalog.publicationWithdrawn'));
          core.applySnapshot(await loadSubagent(targetId));
        } catch (err) {
          message.error(toRussianError((err as Error)?.message, t('catalog.withdrawPublicationFailed')));
        }
      },
    });
  }, [core, t]);

  return {
    selectedSubagentId: core.selectedResourceId,
    resourceVersion: core.resourceVersion,
    subagentVersion: core.versionNumber,
    baseVersion: core.baseVersion,
    versionOptions: core.versionOptions,
    currentStatus: core.currentStatus,
    name: core.name,
    description: core.description,
    subagentId: core.resourceId,
    codingAgent: core.codingAgent,
    teamCode: core.teamCode,
    scope: core.scope,
    platformCode: core.platformCode,
    tags: core.tags,
    tagOptions: core.tagOptions,
    lifecycleStatus: core.lifecycleStatus,
    publicationStatus: core.publicationStatus,
    publishedPrUrl,
    forkedFrom: core.forkedFrom,
    definitionContent,
    isNewSubagent: core.isNew,
    isEditing: core.isEditing,
    saving,
    publishDialogOpen: core.publishDialogOpen,
    publishVariant: core.publishVariant,
    canManageCatalog: core.canManageCatalog,
    isReadOnly,
    editorLanguage,
    definitionFileExtension,
    versionSelectOptions,
    latestPublishedVersion: core.latestPublishedVersion,
    nextDraftVersion: core.nextDraftVersion,
    publishVersion: core.publishVersion,
    maxPublishedMajor: core.maxPublishedMajor,
    releaseVersion: core.releaseVersion,
    hasPublicationRequest: core.hasPublicationRequest,
    canEditCurrentDraft: core.canEditCurrentDraft,
    canWithdrawPublication: core.canWithdrawPublication,
    withdrawPublication,
    setName: core.setName,
    setDescription: core.setDescription,
    setSubagentId: core.setResourceId,
    applyAgentTemplate,
    setTeamCode: core.setTeamCode,
    setScope: core.setScope,
    setPlatformCode: core.setPlatformCode,
    setTags: core.setTags,
    setDefinitionContent,
    loadVersion: core.loadVersion,
    beginEditDraft: core.beginEditDraft,
    startDraftFromPublished: core.startDraftFromPublished,
    startCreate: core.startCreate,
    save: core.save,
    openPublishDialog: core.openPublishDialog,
    closePublishDialog: core.closePublishDialog,
    setPublishVariant: core.setPublishVariant,
    reloadCurrent,
  };
}

// LOCKED_PUBLICATION_STATUSES экспортируется для совместимости с контрактом source.
export { LOCKED_PUBLICATION_STATUSES };
