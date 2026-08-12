/**
 * useSkillEditor — обёртка над generic useCatalogEditor для skill.
 *
 * Сохраняет исходный контракт SkillEditorApi (consumers не править). Добавляет над generic
 * core'ом resource-specific state/actions: packageFiles + file-tree ops (useSkillFileTree),
 * frontmatterSummary (skill-template по coding_agent), skillKind, deleteDraft Modal-флоу.
 * Сетевые вызовы — через существующие api/skillApi.ts (R5: apiRequest только там).
 */

import { useCallback, useRef, useState } from 'react';
import { Modal } from 'antd';
import { message, toRussianError } from '@shared/index';
import { DEFAULT_VERSION, parseMajorMinor } from '../../lib/versionMath';
import { hasPublishedOrganizationConflict } from '../../lib/catalogPublishGuard';
import {
  LOCKED_PUBLICATION_STATUSES as SKILL_LOCKED_STATUSES,
  deleteSkillDraft,
  fetchSkillFiles,
  fetchSkillTemplate,
  fetchVersion,
  listSkillTags,
  listVersions,
  loadSkill,
  saveSkill,
} from '../api/skillApi';
import type {
  CatalogVersionEntry,
  SkillSnapshot,
  SkillTemplate,
} from '../model/types';
import {
  collectFoldersFromFiles,
  getBaseName,
  getParentPath,
  isValidPath,
  normalizePath,
} from '../model/skillPaths';
import { useCatalogEditor } from './useCatalogEditor';
import { useSkillFileTree, DEFAULT_SKILL_FILE } from './useSkillFileTree';
import type { CatalogEditorStrategy } from './catalogEditorTypes';
import type { SkillEditorApi, UseSkillEditorArgs } from './useSkillEditorTypes';

// Re-export path helpers (для SkillContentEditor — исходный импорт из useSkillEditor)
export {
  normalizePath,
  getParentPath,
  getBaseName,
  isValidPath,
  collectFoldersFromFiles,
};

// Re-export типы контракта (consumers импортируют их из useSkillEditor)
export type {
  SkillEditorState,
  SkillEditorApi,
  UseSkillEditorArgs,
} from './useSkillEditorTypes';

const DESCRIPTION_MAX_LENGTH = 1024;

// === Контейнер зеркал core-state для strategy callbacks =====================
class SkillEditorMirror {
  name = ''; description = ''; resourceId = ''; codingAgent = ''; teamCode = '';
  scope = 'team'; platformCode = 'FRONT'; tags: string[] = [];
  lifecycleStatus = 'active'; forkedFrom = '';
  resourceVersion = 0; versionNumber = ''; baseVersion = '';
  currentStatus = ''; publicationStatus = '';
  selectedResourceId: string | null = null;
  versionOptions: CatalogVersionEntry[] = [];
  isEditing = false; canManageCatalog = false;
  hasPublicationRequest = false; skillKind = '';
}

// === Hook ====================================================================

export function useSkillEditor(args: UseSkillEditorArgs): SkillEditorApi {
  const { skillIdParam, isCreateRoute } = args;

  // resource-specific state
  const [skillKind, setSkillKind] = useState<string>('');
  const [frontmatterSummary, setFrontmatterSummary] = useState<string[]>([]);

  // refs для async callbacks
  const isNewSkillRef = useRef<boolean>(true);
  const frontmatterSummaryRef = useRef<SkillTemplate | null>(null);
  const mirrorRef = useRef<SkillEditorMirror>(new SkillEditorMirror());
  // Делегат для onLoadNotFound (заполняется после создания core — startCreate/setResourceId).
  const notFoundRef = useRef<((id: string) => void) | null>(null);

  // === File tree (вынесено в отдельный hook) =================================
  const isEditingRef = useCallback((): boolean => mirrorRef.current.isEditing, []);
  const tree = useSkillFileTree(isEditingRef);

  const loadPackageFiles = useCallback(
    async (skillIdValue: string, versionValue: string, fallbackMarkdown = ''): Promise<void> => {
      try {
        const files = await fetchSkillFiles(skillIdValue, versionValue);
        if (files.length > 0) {
          tree.setFolderPathsDirect(collectFoldersFromFiles(files));
          tree.syncEditorWithSelectedFile(files);
          return;
        }
      } catch {
        // fallback ниже
      }
      tree.setFolderPathsDirect([]);
      tree.syncEditorWithSelectedFile([
        { path: 'SKILL.md', textContent: fallbackMarkdown, isExecutable: false },
      ]);
    },
    [tree],
  );

  const loadTemplate = useCallback(
    async (codingAgentValue: string, opts: { replaceMarkdown: boolean }): Promise<void> => {
      if (!codingAgentValue) {
        setFrontmatterSummary([]);
        return;
      }
      try {
        const template = await fetchSkillTemplate(codingAgentValue);
        frontmatterSummaryRef.current = template;
        setFrontmatterSummary(template.frontmatterSummary);
        if (opts.replaceMarkdown) {
          const templateText = template.template ?? '';
          const currentFiles = tree.packageFiles;
          const nextFiles = currentFiles.some((item) => item.path === 'SKILL.md')
            ? currentFiles.map((item) => (item.path === 'SKILL.md' ? { ...item, textContent: templateText } : item))
            : [{ path: 'SKILL.md', textContent: templateText, isExecutable: false }, ...currentFiles];
          tree.syncEditorWithSelectedFile(nextFiles, 'SKILL.md');
        }
      } catch (err) {
        message.errorFrom(err, 'Failed to load Skill template');
        setFrontmatterSummary([]);
      }
    },
    [tree],
  );

  // === Стратегия (читает mirror) =============================================
  const strategy: CatalogEditorStrategy<SkillSnapshot> = {
    kind: 'skill',
    loadResource: (id) => loadSkill(id),
    // Порт SkillEditor.jsx loadVersions: отдельный try/catch с тостом
    // 'Failed to load Skill versions' — не сливать ошибку версий в общий
    // 'Failed to load Skill', когда сам скилл загрузился успешно (v1 subagent
    // такого разделения не имеет, поэтому обёртка только в skill-стратегии).
    loadVersions: (id) => listVersions(id).catch((err) => {
      message.errorFrom(err, 'Failed to load Skill versions');
      return [];
    }),
    fetchVersion: (id, version) => fetchVersion(id, version),
    loadTags: () => listSkillTags(),
    loadErrorMessage: 'Failed to load Skill',
    versionErrorMessage: 'Failed to load selected version',
    // Порт SkillEditor.jsx:266-274: 'Skill not found:' → предзаполненная форма создания.
    notFoundMessageFragment: 'Skill not found:',
    onLoadNotFound: (id) => notFoundRef.current?.(id),
    // v1: confirm org-replacement только для team-scope skill (затеняет org-версию).
    organizationConflictScope: 'team',
    defaultCodingAgent: '',
    defaultScope: 'team',
    defaultPlatformCode: 'FRONT',
    defaultLifecycleStatus: 'active',
    toLoadedFields: (data) => ({
      resourceId: data.skillId, version: data.version, name: data.name, description: data.description,
      codingAgent: data.codingAgent, teamCode: data.teamCode, scope: data.scope || 'organization',
      platformCode: data.platformCode, tags: data.tags, lifecycleStatus: data.lifecycleStatus,
      forkedFrom: data.forkedFrom, resourceVersion: data.resourceVersion, status: data.status,
      publicationStatus: data.publicationStatus,
    }),
    onApplySnapshot: (data) => {
      setSkillKind(data.skillKind);
      mirrorRef.current.skillKind = data.skillKind;
      void loadPackageFiles(data.skillId, data.version, data.skillMarkdown);
      void (async (): Promise<void> => {
        if (data.codingAgent) {
          await loadTemplate(data.codingAgent, { replaceMarkdown: false });
        } else {
          setFrontmatterSummary([]);
        }
      })();
    },
    resetResourceState: () => {
      tree.setEditorValueDirect('');
      tree.setPackageFilesDirect([{ ...DEFAULT_SKILL_FILE }]);
      tree.setFolderPathsDirect([]);
      tree.syncEditorWithSelectedFile([{ ...DEFAULT_SKILL_FILE }], 'SKILL.md');
      setSkillKind('');
      setFrontmatterSummary([]);
    },
    validateBeforeSave: () => {
      const m = mirrorRef.current;
      // Порт SkillEditor.jsx saveSkill #1: defensive RBAC-гард (UI уже gated, но
      // проверка+сообщение из v1 сохранены дословно).
      if (!m.canManageCatalog) {
        message.error('Only ADMIN and FLOW_CONFIGURATOR can edit skills');
        return false;
      }
      const publication = (m.publicationStatus || '').toLowerCase();
      if (SKILL_LOCKED_STATUSES.has(publication)) {
        if (m.selectedResourceId) {
          message.error('Editing is locked after publication request');
          return false;
        }
      }
      if (!m.resourceId) { message.error('Skill ID is required'); return false; }
      if (!m.name.trim()) { message.error('Name is required'); return false; }
      if (!m.description.trim()) { message.error('Description is required'); return false; }
      if (!m.codingAgent) { message.error('Coding agent is required'); return false; }
      if (!m.teamCode.trim()) { message.error('Team code is required'); return false; }
      if (!m.platformCode) { message.error('Platform is required'); return false; }
      if (!m.skillKind) { message.error('Skill kind is required'); return false; }
      if (!tree.packageFiles.some((item) => item.path === 'SKILL.md')) {
        message.error('SKILL.md is required'); return false;
      }
      return true;
    },
    saveResource: async (skillIdValue, saveArgs) => {
      const m = mirrorRef.current;
      const normalizedSkillId = skillIdValue.trim();
      const normalizedSelectedId = (m.selectedResourceId ?? '').trim();
      let effectiveVersion = normalizedSkillId === normalizedSelectedId
        ? (m.resourceVersion ?? 0) : 0;
      const canLookupExistingDraft = !!normalizedSelectedId && normalizedSkillId === normalizedSelectedId;
      if (effectiveVersion === 0 && normalizedSkillId && canLookupExistingDraft) {
        try {
          const versions = await listVersions(normalizedSkillId);
          const baseMajor = parseMajorMinor(m.baseVersion || m.versionNumber || DEFAULT_VERSION).major;
          const matchingDraft = versions.find((item) => {
            if (item.status !== 'draft') return false;
            const parsed = parseMajorMinor(item.value);
            return parsed.valid && parsed.major === baseMajor;
          });
          if (matchingDraft) effectiveVersion = matchingDraft.resourceVersion ?? 0;
        } catch {
          // skill ещё не существует — оставляем resource_version=0.
        }
      }
      return saveSkill(normalizedSkillId, {
        name: m.name, description: m.description, skillId: normalizedSkillId,
        codingAgent: m.codingAgent, teamCode: m.teamCode, scope: m.scope,
        platformCode: m.platformCode, tags: m.tags, skillKind: m.skillKind,
        lifecycleStatus: m.lifecycleStatus, forkedFrom: m.forkedFrom || undefined,
        files: tree.packageFiles, publish: saveArgs.publish, release: saveArgs.release,
        baseVersion: m.baseVersion || undefined, resourceVersion: effectiveVersion,
      });
    },
    onSaveSuccess: (response) => {
      void loadPackageFiles(
        response.skillId,
        response.version || mirrorRef.current.versionNumber,
        response.skillMarkdown || tree.editorValue,
      );
    },
    publishSuccessMessage: (scope) => (scope === 'team' ? 'Published' : 'Publication requested'),
    saveSuccessMessage: 'Draft saved',
    saveErrorRussianTitle: 'Failed to save Skill',
    confirmOrganizationReplace: async (skillIdValue) => {
      try {
        const versions = await listVersions(skillIdValue);
        if (!hasPublishedOrganizationConflict(versions)) return true;
      } catch {
        return true;
      }
      return new Promise<boolean>((resolve) => {
        Modal.confirm({
          title: 'Replace organization skill?',
          content: `A published organization skill with ID "${skillIdValue}" already exists. Publishing the team skill with the same ID may replace it as the current catalog version. Continue?`,
          okText: 'Replace', cancelText: 'Cancel',
          onOk: () => resolve(true), onCancel: () => resolve(false),
        });
      });
    },
  };

  const core = useCatalogEditor<SkillSnapshot>({
    strategy, resourceIdParam: skillIdParam, isCreateRoute,
  });

  // «Skill not found» → открыть предзаполненную форму создания для запрошенного id.
  notFoundRef.current = (id: string): void => {
    core.startCreate();
    core.setResourceId(id);
  };

  // === Sync mirror после каждого render'а ===================================
  const m = mirrorRef.current;
  m.name = core.name; m.description = core.description; m.resourceId = core.resourceId;
  m.codingAgent = core.codingAgent; m.teamCode = core.teamCode; m.scope = core.scope;
  m.platformCode = core.platformCode; m.tags = core.tags;
  m.lifecycleStatus = core.lifecycleStatus; m.forkedFrom = core.forkedFrom;
  m.resourceVersion = core.resourceVersion; m.versionNumber = core.versionNumber;
  m.baseVersion = core.baseVersion; m.currentStatus = core.currentStatus;
  m.publicationStatus = core.publicationStatus; m.selectedResourceId = core.selectedResourceId;
  m.versionOptions = core.versionOptions; m.isEditing = core.isEditing;
  m.canManageCatalog = core.canManageCatalog;
  m.hasPublicationRequest = core.hasPublicationRequest;
  m.skillKind = skillKind;
  isNewSkillRef.current = core.isNew;

  const hasDraft = core.versionOptions.some((item) => item.status === 'draft');

  // === handleVersionSelect (с refetch файлов/template) =======================
  // Порт SkillEditor.jsx handleVersionSelect: выбранная версия несёт свой skillId
  // (canonical/fork сценарий — skill_id версии может отличаться от текущего
  // selectedResourceId). Fetch файлов/версии идёт по option.skillId; applySnapshot
  // переключает selectedResourceId на канонический id из ответа бэкенда.
  const handleVersionSelect = useCallback(async (value: string): Promise<void> => {
    const fallbackId = core.selectedResourceId;
    if (!fallbackId) return;
    const selected = core.versionOptions.find((option) => option.value === value);
    const versionSkillId = selected?.skillId ?? fallbackId;
    try {
      const data = await fetchVersion(versionSkillId, value);
      await loadPackageFiles(versionSkillId, value, data.skillMarkdown);
      if (data.codingAgent) {
        await loadTemplate(data.codingAgent, { replaceMarkdown: false });
      } else {
        setFrontmatterSummary([]);
      }
      core.applySnapshot(data);
    } catch (err) {
      message.errorFrom(err, 'Failed to load selected version');
    }
  }, [core, loadPackageFiles, loadTemplate]);

  const setCodingAgentWithConfirm = useCallback(async (nextAgent: string): Promise<void> => {
    const hasContent = tree.editorValue.trim().length > 0;
    const currentAgent = mirrorRef.current.codingAgent;
    const isChange = !!currentAgent && currentAgent !== nextAgent;
    const applyChange = async (replaceMarkdown: boolean): Promise<void> => {
      core.setCodingAgent(nextAgent);
      await loadTemplate(nextAgent, { replaceMarkdown });
    };
    if (hasContent && isChange) {
      Modal.confirm({
        title: 'Change coding agent?',
        content: 'Template and frontmatter requirements will change. Replace markdown with a new template?',
        okText: 'Replace template', cancelText: 'Keep current',
        onOk: () => applyChange(true), onCancel: () => applyChange(false),
      });
      return;
    }
    await applyChange(isNewSkillRef.current || !hasContent);
  }, [core, loadTemplate, tree.editorValue]);

  // === deleteDraft (Modal-флоу) =============================================
  const reloadSkillData = useCallback(async (targetId: string): Promise<void> => {
    try {
      const data = await loadSkill(targetId);
      core.applySnapshot(data);
    } catch {
      // caller handles fallback
    }
  }, [core]);

  const deleteDraft = useCallback(async (): Promise<void> => {
    const targetId = core.selectedResourceId;
    const version = core.versionNumber;
    if (!targetId || !version) return;
    Modal.confirm({
      title: 'Delete draft skill?',
      content: `Skill ${targetId}@${version} will be removed.`,
      okText: 'Delete', okButtonProps: { danger: true }, cancelText: 'Cancel',
      onOk: async () => {
        try {
          await deleteSkillDraft(targetId, version);
          message.success('Draft deleted');
          try {
            await reloadSkillData(targetId);
          } catch {
            core.startCreate();
            core.setResourceId(targetId);
          }
        } catch (err) {
          message.error(toRussianError((err as Error)?.message, 'Failed to delete Skill draft'));
        }
      },
    });
  }, [core, reloadSkillData]);

  // === Skill-specific derived ===============================================
  const publishLabel = `Publish version -> ${core.publishVersion}`;
  const releaseLabel = `Breaking update (major) -> ${core.releaseVersion}`;
  const canDeleteDraft = core.canManageCatalog
    && !!core.selectedResourceId
    && !!core.versionNumber
    && core.currentStatus === 'draft'
    && !core.hasPublicationRequest;

  return {
    selectedSkillId: core.selectedResourceId, editorValue: tree.editorValue,
    packageFiles: tree.packageFiles, folderPaths: tree.folderPaths,
    selectedFilePath: tree.selectedFilePath, selectedTreeKey: tree.selectedTreeKey,
    resourceVersion: core.resourceVersion, skillVersion: core.versionNumber,
    baseVersion: core.baseVersion, versionOptions: core.versionOptions,
    hasDraft, currentStatus: core.currentStatus, name: core.name, description: core.description,
    skillId: core.resourceId, codingAgent: core.codingAgent, teamCode: core.teamCode,
    scope: core.scope, platformCode: core.platformCode, tags: core.tags,
    tagOptions: core.tagOptions, skillKind, lifecycleStatus: core.lifecycleStatus,
    publicationStatus: core.publicationStatus, forkedFrom: core.forkedFrom,
    isNewSkill: core.isNew, isEditing: core.isEditing,
    publishDialogOpen: core.publishDialogOpen, publishVariant: core.publishVariant,
    frontmatterSummary,
    canManageCatalog: core.canManageCatalog, latestPublishedVersion: core.latestPublishedVersion,
    nextDraftVersion: core.nextDraftVersion, publishVersion: core.publishVersion,
    publishLabel, maxPublishedMajor: core.maxPublishedMajor,
    releaseVersion: core.releaseVersion, releaseLabel,
    hasPublicationRequest: core.hasPublicationRequest,
    canEditCurrentDraft: core.canEditCurrentDraft, canDeleteDraft,
    setName: core.setName, setDescription: core.setDescription,
    setSkillId: core.setResourceId, setCodingAgentWithConfirm,
    setTeamCode: core.setTeamCode, setScope: core.setScope,
    setPlatformCode: core.setPlatformCode, setTags: core.setTags, setSkillKind,
    setEditorValue: tree.setEditorValue, setSelectedTreeKey: tree.setSelectedTreeKey,
    handleSelectFile: tree.handleSelectFile,
    openCreateFolderDialog: tree.openCreateFolderDialog,
    confirmCreateFolder: tree.confirmCreateFolder, cancelCreateFolder: tree.cancelCreateFolder,
    openCreateFileDialog: tree.openCreateFileDialog,
    confirmCreateFile: tree.confirmCreateFile, cancelCreateFile: tree.cancelCreateFile,
    removeSelectedNode: tree.removeSelectedNode, handleVersionSelect,
    startDraftFromPublished: core.startDraftFromPublished, beginEditDraft: core.beginEditDraft,
    save: (a) => core.save(a), deleteDraft,
    openPublishDialog: core.openPublishDialog, closePublishDialog: core.closePublishDialog,
    setPublishVariant: core.setPublishVariant, confirmPublish: core.confirmPublish,
    descriptionMaxLength: DESCRIPTION_MAX_LENGTH,
    createFolderModalOpen: tree.createFolderModalOpen, newFolderPath: tree.newFolderPath,
    setNewFolderPath: tree.setNewFolderPath, createFileModalOpen: tree.createFileModalOpen,
    newFilePath: tree.newFilePath, setNewFilePath: tree.setNewFilePath,
  };
}
