/**
 * useSkillFileTree — state и ops для дерева файлов skill-редактора (SKILL.md + ресурсы).
 *
 * Извлечено из useSkillEditor (R1: ≤400 строк на файл). Чисто skill-specific: пакет файлов,
 * дерево (create folder/file, remove, select), sync редактора с выбранным файлом.
 *
 * Контракт: возвращает набор полей/actions, которые useSkillEditor проксирует в SkillEditorApi.
 * Чистый state-движок — без apiRequest.
 */

import { useCallback, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { message } from '@shared/index';
import type { SkillFile } from '../model/types';
import {
  collectFoldersFromFiles,
  getBaseName,
  getParentPath,
  isValidPath,
  normalizePath,
} from '../model/skillPaths';

export interface SkillFileTreeApi {
  editorValue: string;
  packageFiles: SkillFile[];
  folderPaths: string[];
  selectedFilePath: string;
  selectedTreeKey: string;
  setEditorValue: (value?: string) => void;
  setSelectedTreeKey: (key: string) => void;
  handleSelectFile: (path: string) => void;
  openCreateFolderDialog: () => { open: boolean; initialPath: string };
  confirmCreateFolder: (path: string) => void;
  cancelCreateFolder: () => void;
  openCreateFileDialog: () => { open: boolean; initialPath: string };
  confirmCreateFile: (path: string) => void;
  cancelCreateFile: () => void;
  removeSelectedNode: () => void;
  createFolderModalOpen: boolean;
  newFolderPath: string;
  setNewFolderPath: (v: string) => void;
  createFileModalOpen: boolean;
  newFilePath: string;
  setNewFilePath: (v: string) => void;
  /** sync editor с выбранным файлом (используется при load / template-load). */
  syncEditorWithSelectedFile: (files: SkillFile[], preferredPath?: string | null) => void;
  /** Прямой setter для packageFiles (используется loadPackageFiles). */
  setPackageFilesDirect: (files: SkillFile[]) => void;
  /** Прямой setter для folderPaths. */
  setFolderPathsDirect: (folders: string[]) => void;
  /** setter для editorValue. */
  setEditorValueDirect: (value: string) => void;
}

/** Начальное состояние (новый skill). */
export const DEFAULT_SKILL_FILE: SkillFile = { path: 'SKILL.md', textContent: '', isExecutable: false };

export function useSkillFileTree(isEditingRef: () => boolean): SkillFileTreeApi {
  const { t } = useTranslation();
  const [editorValue, setEditorValueState] = useState<string>('');
  const [packageFiles, setPackageFiles] = useState<SkillFile[]>([DEFAULT_SKILL_FILE]);
  const [folderPaths, setFolderPaths] = useState<string[]>([]);
  const [selectedFilePath, setSelectedFilePath] = useState<string>('SKILL.md');
  const [selectedTreeKey, setSelectedTreeKey] = useState<string>('file:SKILL.md');
  const [createFolderModalOpen, setCreateFolderModalOpen] = useState<boolean>(false);
  const [newFolderPath, setNewFolderPath] = useState<string>('');
  const [createFileModalOpen, setCreateFileModalOpen] = useState<boolean>(false);
  const [newFilePath, setNewFilePath] = useState<string>('');

  const packageFilesRef = useRef<SkillFile[]>(packageFiles);
  packageFilesRef.current = packageFiles;
  const editorValueRef = useRef<string>(editorValue);
  editorValueRef.current = editorValue;
  const selectedFilePathRef = useRef<string>(selectedFilePath);
  selectedFilePathRef.current = selectedFilePath;
  const selectedTreeKeyRef = useRef<string>(selectedTreeKey);
  selectedTreeKeyRef.current = selectedTreeKey;
  const folderPathsRef = useRef<string[]>(folderPaths);
  folderPathsRef.current = folderPaths;

  const syncEditorWithSelectedFile = useCallback(
    (files: SkillFile[], preferredPath: string | null = null): void => {
      const sorted = [...files].sort((a, b) => a.path.localeCompare(b.path));
      const selected = preferredPath
        || sorted.find((item) => item.path === 'SKILL.md')?.path
        || sorted[0]?.path
        || 'SKILL.md';
      const selectedFile = sorted.find((item) => item.path === selected);
      setPackageFiles(sorted);
      setSelectedFilePath(selected);
      setSelectedTreeKey(`file:${selected}`);
      setEditorValueState(selectedFile?.textContent ?? '');
    },
    [],
  );

  const updateSelectedFileContent = useCallback((value?: string): void => {
    const nextText = value ?? '';
    setEditorValueState(nextText);
    const currentSelected = selectedFilePathRef.current;
    setPackageFiles((prev) => prev.map((item) => (
      item.path === currentSelected ? { ...item, textContent: nextText } : item
    )));
  }, []);

  const handleSelectFile = useCallback((path: string): void => {
    const file = packageFilesRef.current.find((item) => item.path === path);
    setSelectedFilePath(path);
    setSelectedTreeKey(`file:${path}`);
    setEditorValueState(file?.textContent ?? '');
  }, []);

  const resolveSelectedBaseFolder = useCallback((): string => {
    const treeKey = selectedTreeKeyRef.current;
    if (treeKey.startsWith('folder:')) return treeKey.slice('folder:'.length);
    return getParentPath(selectedFilePathRef.current);
  }, []);

  const openCreateFolderDialog = useCallback((): { open: boolean; initialPath: string } => {
    if (!isEditingRef()) return { open: false, initialPath: '' };
    const baseFolder = resolveSelectedBaseFolder();
    const initial = baseFolder ? `${baseFolder}/new-folder` : 'new-folder';
    setNewFolderPath(initial);
    setCreateFolderModalOpen(true);
    return { open: true, initialPath: initial };
  }, [isEditingRef, resolveSelectedBaseFolder]);

  const cancelCreateFolder = useCallback((): void => {
    setCreateFolderModalOpen(false);
    setNewFolderPath('');
  }, []);

  const confirmCreateFolder = useCallback((path: string): void => {
    const folderPath = normalizePath(path);
    if (!isValidPath(folderPath) || folderPath === 'SKILL.md') {
      message.error(t('catalog.invalidFolderPath'));
      return;
    }
    if (packageFilesRef.current.some((item) => item.path === folderPath)) {
      message.error(t('catalog.folderConflict'));
      return;
    }
    setFolderPaths((prev) => {
      const next = new Set(prev);
      let current = folderPath;
      while (current) {
        next.add(current);
        current = getParentPath(current);
      }
      return Array.from(next).sort((a, b) => a.localeCompare(b));
    });
    setSelectedTreeKey(`folder:${folderPath}`);
    setCreateFolderModalOpen(false);
    setNewFolderPath('');
  }, [t]);

  const openCreateFileDialog = useCallback((): { open: boolean; initialPath: string } => {
    if (!isEditingRef()) return { open: false, initialPath: '' };
    const baseFolder = resolveSelectedBaseFolder();
    const suggestion = baseFolder ? `${baseFolder}/new-file.md` : 'new-file.md';
    setNewFilePath(suggestion);
    setCreateFileModalOpen(true);
    return { open: true, initialPath: suggestion };
  }, [isEditingRef, resolveSelectedBaseFolder]);

  const cancelCreateFile = useCallback((): void => {
    setCreateFileModalOpen(false);
    setNewFilePath('');
  }, []);

  const confirmCreateFile = useCallback((path: string): void => {
    const normalized = normalizePath(path);
    if (!isValidPath(normalized)) {
      message.error(t('catalog.invalidFilePath'));
      return;
    }
    if (normalized === 'SKILL.md') {
      message.error(t('catalog.skillMdExists'));
      return;
    }
    if (normalized === 'metadata.yaml') {
      message.error(t('catalog.skillMetadataReserved'));
      return;
    }
    if (packageFilesRef.current.some((item) => item.path === normalized)) {
      message.error(t('catalog.fileExists'));
      return;
    }
    if (folderPathsRef.current.includes(normalized)) {
      message.error(t('catalog.fileFolderConflict'));
      return;
    }
    const parent = getParentPath(normalized);
    if (parent) {
      setFolderPaths((prev) => {
        const nextFolders = new Set(prev);
        let current = parent;
        while (current) {
          nextFolders.add(current);
          current = getParentPath(current);
        }
        return Array.from(nextFolders).sort((a, b) => a.localeCompare(b));
      });
    }
    const nextFile: SkillFile = { path: normalized, textContent: '', isExecutable: false };
    syncEditorWithSelectedFile([...packageFilesRef.current, nextFile], normalized);
    setCreateFileModalOpen(false);
    setNewFilePath('');
  }, [syncEditorWithSelectedFile, t]);

  const removeSelectedNode = useCallback((): void => {
    if (!isEditingRef() || !selectedTreeKeyRef.current) return;
    const treeKey = selectedTreeKeyRef.current;
    if (treeKey.startsWith('file:')) {
      const filePath = treeKey.slice('file:'.length);
      if (filePath === 'SKILL.md') {
        message.error(t('catalog.skillMdCannotDelete'));
        return;
      }
      const nextFiles = packageFilesRef.current.filter((item) => item.path !== filePath);
      setFolderPaths((prev) => {
        const merged = new Set([...prev, ...collectFoldersFromFiles(nextFiles)]);
        return Array.from(merged).sort((a, b) => a.localeCompare(b));
      });
      syncEditorWithSelectedFile(nextFiles, 'SKILL.md');
      return;
    }
    if (treeKey.startsWith('folder:')) {
      const folderPath = treeKey.slice('folder:'.length);
      const prefix = `${folderPath}/`;
      const nextFiles = packageFilesRef.current.filter((item) => !item.path.startsWith(prefix));
      const nextFolders = folderPathsRef.current.filter((item) => item !== folderPath && !item.startsWith(prefix));
      setFolderPaths(nextFolders);
      syncEditorWithSelectedFile(nextFiles, 'SKILL.md');
    }
  }, [isEditingRef, syncEditorWithSelectedFile, t]);

  return {
    editorValue,
    packageFiles,
    folderPaths,
    selectedFilePath,
    selectedTreeKey,
    setEditorValue: updateSelectedFileContent,
    setSelectedTreeKey,
    handleSelectFile,
    openCreateFolderDialog,
    confirmCreateFolder,
    cancelCreateFolder,
    openCreateFileDialog,
    confirmCreateFile,
    cancelCreateFile,
    removeSelectedNode,
    createFolderModalOpen,
    newFolderPath,
    setNewFolderPath,
    createFileModalOpen,
    newFilePath,
    setNewFilePath,
    syncEditorWithSelectedFile,
    setPackageFilesDirect: setPackageFiles,
    setFolderPathsDirect: setFolderPaths,
    setEditorValueDirect: setEditorValueState,
  };
}

// getBaseName экспортируется для SkillContentEditor через useSkillEditor re-export
export { getBaseName, getParentPath };
