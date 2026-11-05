/**
 * Типы контракта useSkillEditor (вынесены для соблюдения R1: ≤400 строк на файл).
 * См. useSkillEditor.ts.
 */

import type {
  CatalogVersionEntry,
  SkillFile,
  TagSelectOption,
} from '../model/types';
import type { ServerFeedback } from '@shared/index';

export interface SkillEditorState {
  selectedSkillId: string | null;
  editorValue: string;
  packageFiles: SkillFile[];
  folderPaths: string[];
  selectedFilePath: string;
  selectedTreeKey: string;
  resourceVersion: number;
  skillVersion: string;
  baseVersion: string;
  versionOptions: CatalogVersionEntry[];
  hasDraft: boolean;
  currentStatus: string;
  name: string;
  description: string;
  skillId: string;
  codingAgent: string;
  teamCode: string;
  scope: string;
  platformCode: string;
  tags: string[];
  tagOptions: TagSelectOption[];
  skillKind: string;
  lifecycleStatus: string;
  publicationStatus: string;
  forkedFrom: string;
  isNewSkill: boolean;
  isEditing: boolean;
  publishDialogOpen: boolean;
  publishVariant: 'minor' | 'major';
  frontmatterSummary: string[];
}

export interface SkillEditorApi extends SkillEditorState {
  canManageCatalog: boolean;
  latestPublishedVersion: string;
  nextDraftVersion: string;
  publishVersion: string;
  publishLabel: string;
  maxPublishedMajor: number | null;
  releaseVersion: string;
  releaseLabel: string;
  hasPublicationRequest: boolean;
  canEditCurrentDraft: boolean;
  canWithdrawPublication: boolean;
  withdrawPublication: () => Promise<void>;
  canDeleteDraft: boolean;
  setName: (v: string) => void;
  setDescription: (v: string) => void;
  setSkillId: (v: string) => void;
  setCodingAgentWithConfirm: (v: string) => Promise<void>;
  setTeamCode: (v: string) => void;
  setScope: (v: string) => void;
  setPlatformCode: (v: string) => void;
  setTags: (v: string[]) => void;
  setSkillKind: (v: string) => void;
  setEditorValue: (v: string) => void;
  setSelectedTreeKey: (key: string) => void;
  handleSelectFile: (path: string) => void;
  openCreateFolderDialog: () => { open: boolean; initialPath: string };
  confirmCreateFolder: (path: string) => void;
  cancelCreateFolder: () => void;
  openCreateFileDialog: () => { open: boolean; initialPath: string };
  confirmCreateFile: (path: string) => void;
  cancelCreateFile: () => void;
  removeSelectedNode: () => void;
  handleVersionSelect: (value: string) => Promise<void>;
  startDraftFromPublished: () => void;
  beginEditDraft: () => void;
  save: (args: { publish?: boolean; release?: boolean }) => Promise<boolean>;
  /** Персистентная диагностика save/publish/delete/withdraw (сводка + поля). */
  saveFeedback: ServerFeedback;
  deleteDraft: () => Promise<void>;
  openPublishDialog: () => void;
  closePublishDialog: () => void;
  setPublishVariant: (v: 'minor' | 'major') => void;
  confirmPublish: () => Promise<void>;
  descriptionMaxLength: number;
  createFolderModalOpen: boolean;
  newFolderPath: string;
  setNewFolderPath: (v: string) => void;
  createFileModalOpen: boolean;
  newFilePath: string;
  setNewFilePath: (v: string) => void;
}

export interface UseSkillEditorArgs {
  skillIdParam?: string;
  isCreateRoute: boolean;
}
