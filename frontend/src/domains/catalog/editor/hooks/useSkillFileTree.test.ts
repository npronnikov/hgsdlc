import { act, renderHook } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { message } from '@shared/index';
import { i18n } from '@shared/i18n';
import { useSkillFileTree } from './useSkillFileTree';

vi.mock('@shared/index', () => ({ message: { error: vi.fn() } }));

describe('useSkillFileTree', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it('creates and edits a file next to SKILL.md without adding a folder', () => {
    const { result } = renderHook(() => useSkillFileTree(() => true));

    act(() => result.current.setEditorValue('# Skill\n'));
    act(() => { result.current.openCreateFileDialog(); });
    expect(result.current.newFilePath).toBe('new-file.md');

    act(() => result.current.confirmCreateFile(' README.md '));
    expect(result.current.createFileModalOpen).toBe(false);
    expect(result.current.selectedTreeKey).toBe('file:README.md');
    expect(result.current.folderPaths).toEqual([]);

    act(() => result.current.setEditorValue('# Usage\n'));
    act(() => result.current.handleSelectFile('SKILL.md'));
    expect(result.current.editorValue).toBe('# Skill\n');
    act(() => result.current.handleSelectFile('README.md'));
    expect(result.current.editorValue).toBe('# Usage\n');
    expect(result.current.packageFiles).toEqual(expect.arrayContaining([
      { path: 'SKILL.md', textContent: '# Skill\n', isExecutable: false },
      { path: 'README.md', textContent: '# Usage\n', isExecutable: false },
    ]));
    expect(message.error).not.toHaveBeenCalled();
  });

  it('still creates files within the selected folder', () => {
    const { result } = renderHook(() => useSkillFileTree(() => true));

    act(() => result.current.confirmCreateFolder('references'));
    act(() => { result.current.openCreateFileDialog(); });
    expect(result.current.newFilePath).toBe('references/new-file.md');

    act(() => result.current.confirmCreateFile('references/guide.md'));
    expect(result.current.selectedFilePath).toBe('references/guide.md');
    expect(result.current.folderPaths).toEqual(['references']);
    expect(message.error).not.toHaveBeenCalled();
  });

  it.each(['', '/README.md', '../README.md', 'references/../README.md', '.git/config', '.svn/entries'])(
    'rejects invalid file path %j',
    (path) => {
      const { result } = renderHook(() => useSkillFileTree(() => true));

      act(() => { result.current.openCreateFileDialog(); });
      act(() => result.current.confirmCreateFile(path));

      expect(result.current.packageFiles).toHaveLength(1);
      expect(result.current.createFileModalOpen).toBe(true);
      expect(message.error).toHaveBeenCalledWith(i18n.t('catalog.invalidFilePath'));
    },
  );

  it('rejects duplicate root files without overwriting their contents', () => {
    const { result } = renderHook(() => useSkillFileTree(() => true));

    act(() => result.current.confirmCreateFile('README.md'));
    act(() => result.current.setEditorValue('Keep this content'));
    act(() => result.current.confirmCreateFile('README.md'));

    expect(result.current.packageFiles.filter((file) => file.path === 'README.md')).toEqual([
      { path: 'README.md', textContent: 'Keep this content', isExecutable: false },
    ]);
    expect(message.error).toHaveBeenCalledWith(i18n.t('catalog.fileExists'));
  });

  it('rejects root files that conflict with a folder or SKILL.md', () => {
    const { result } = renderHook(() => useSkillFileTree(() => true));

    act(() => result.current.confirmCreateFolder('references'));
    act(() => result.current.confirmCreateFile('references'));
    expect(message.error).toHaveBeenLastCalledWith(i18n.t('catalog.fileFolderConflict'));

    act(() => result.current.confirmCreateFile('SKILL.md'));
    expect(message.error).toHaveBeenLastCalledWith(i18n.t('catalog.skillMdExists'));
    expect(result.current.packageFiles).toHaveLength(1);
  });

  it('rejects the reserved root metadata file before publication can overwrite it', () => {
    const { result } = renderHook(() => useSkillFileTree(() => true));

    act(() => { result.current.openCreateFileDialog(); });
    act(() => result.current.confirmCreateFile(' metadata.yaml '));

    expect(result.current.packageFiles).toHaveLength(1);
    expect(result.current.createFileModalOpen).toBe(true);
    expect(message.error).toHaveBeenCalledWith(i18n.t('catalog.skillMetadataReserved'));
  });
});
