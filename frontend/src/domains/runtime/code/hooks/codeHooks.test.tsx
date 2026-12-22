// Слитный сьют: 2 исходных файлов (рецепт merge-suites v2 + канонический мок-харнесс).

import { act, renderHook } from '@testing-library/react';
import { beforeEach, expect, it, vi, describe } from 'vitest';
import { apiRequest } from '@shared/api/request';
import { createGateCodeDataSource } from '../api/gateCodeDataSource';
import { createRunCodeDataSource } from '../api/runCodeDataSource';
import { useCodeWorkbench } from './useCodeWorkbench';
import type { CodeChangesData, DataSourceAdapter, DiffResult, FileData, SaveFileResult } from '../model/types';

vi.mock('@shared/api/request', () => ({ apiRequest: vi.fn() }));

describe('useCodeWorkbench.sourceIdentity.test', () => {
beforeEach(() => { vi.mocked(apiRequest).mockReset(); });

it.each(['gate', 'run'] as const)('keeps the last successful %s data when its recreated adapter fails', async (kind) => {
  const createSource = (id: string) => kind === 'gate'
    ? createGateCodeDataSource(id, { artifacts: [] })
    : createRunCodeDataSource(id);
  const changes = [{ path: 'readme.md', status: 'modified' }];
  vi.mocked(apiRequest).mockResolvedValueOnce({
    changes, git_changes: changes, files_changed: 1, git_summary: { files_changed: 1 },
  });
  const { result, rerender } = renderHook(({ source }) => useCodeWorkbench({
    dataSource: source, backgroundRefreshEnabled: false,
  }), { initialProps: { source: createSource('first') } });
  await act(async () => {});
  const previous = result.current.changes;
  const summary = result.current.summary;
  expect(previous).toHaveLength(1);
  vi.mocked(apiRequest).mockRejectedValue(new Error('offline'));
  await act(async () => rerender({ source: createSource('first') }));
  expect(result.current.changes).toBe(previous);
  expect(result.current.summary).toBe(summary);
  // A genuinely different run/gate must not inherit those retained results.
  await act(async () => rerender({ source: createSource('second') }));
  expect(result.current.changes).toEqual([]);
  expect(result.current.summary.filesChanged).toBe(0);
});
});

describe('useCodeWorkbench.test', () => {
function makeDataSource(overrides: Partial<DataSourceAdapter> = {}): DataSourceAdapter {
  return {
    fullTree: true,
    loadChanges: vi.fn().mockResolvedValue({
      changes: [{ path: 'README.md', status: 'modified', added: 1, removed: 0, binary: false }],
      diff_base: 'HEAD',
      files_changed: 1,
      added: 1,
      removed: 0,
      truncated: false,
    }),
    loadTree: vi.fn().mockResolvedValue({ nodes: [] }),
    loadDiff: vi.fn().mockResolvedValue({ patch: '', original_content: 'a', modified_content: 'b' }),
    loadFile: vi.fn().mockResolvedValue({ content: 'hello', language: 'markdown', hash: 'H1' }),
    saveFile: vi
      .fn()
      .mockResolvedValue({ hash: 'H2', change: { path: 'README.md', status: 'modified' } }),
    ...overrides,
  } as DataSourceAdapter;
}

describe('useCodeWorkbench', () => {
  it('reloads the selected Source explicitly and rejects failed reloads while retaining drafts', async () => {
    const source = makeDataSource();
    const { result } = renderHook(() => useCodeWorkbench({ dataSource: source, editMode: 'buffered', backgroundRefreshEnabled: false }));
    await act(async () => { await result.current.openFile('README.md'); });
    act(() => result.current.onEdit('retained draft'));
    let resolve!: (data: FileData) => void;
    vi.mocked(source.loadFile).mockImplementationOnce(() => new Promise<FileData>(done => { resolve = done; }));
    let reload!: Promise<unknown>;
    act(() => { reload = result.current.reloadSource(); });
    expect(result.current.viewLoading).toBe(true);
    await act(async () => { resolve({ content: 'fresh Source' }); await reload; });
    expect(result.current.viewData?.content).toBe('fresh Source');
    expect(result.current.editedByPath).toEqual({ 'README.md': 'retained draft' });
    vi.mocked(source.loadFile).mockRejectedValueOnce(new Error('Source unavailable'));
    await act(async () => { await expect(result.current.reloadSource()).rejects.toThrow('Source unavailable'); });
    expect(result.current.viewError).toBe('Source unavailable');
    expect(result.current.viewData).toBeNull();
    expect(result.current.editedByPath).toEqual({ 'README.md': 'retained draft' });
  });
  it('keeps the changes loaded after Save when the older initial request fails', async () => {
    let failInitial!: (error: Error) => void;
    const source = makeDataSource({
      loadChanges: vi.fn()
        .mockImplementationOnce(() => new Promise<CodeChangesData>((_, reject) => { failInitial = reject; }))
        .mockResolvedValue({ changes: [{ path: 'README.md', status: 'modified' }] }),
    });
    const { result } = renderHook(() => useCodeWorkbench({
      dataSource: source, editMode: 'direct-save', backgroundRefreshEnabled: false,
    }));
    await act(async () => { await result.current.openFile('README.md'); });
    act(() => result.current.onEdit('saved draft'));
    await act(async () => { expect(await result.current.save()).toBe(true); });
    expect(result.current.changes).toEqual([{ path: 'README.md', status: 'modified' }]);
    await act(async () => failInitial(new Error('initial request failed')));
    expect(result.current.changes).toEqual([{ path: 'README.md', status: 'modified' }]);
  });
  it('ignores captured navigation and Save callbacks belonging to another source', async () => {
    const first = makeDataSource({ sourceKey: 'run:first' });
    const second = makeDataSource({ sourceKey: 'run:second' });
    const { result, rerender } = renderHook(({ source }) => useCodeWorkbench({
      dataSource: source, editMode: 'direct-save', backgroundRefreshEnabled: false,
    }), { initialProps: { source: first } });
    await act(async () => { await result.current.openFile('README.md'); });
    act(() => result.current.onEdit('draft'));
    const previous = result.current;
    await act(async () => rerender({ source: second }));
    await act(async () => {
      await previous.openFile('other.md');
      previous.openDiff('other.md');
      expect(await previous.save()).toBe(false);
    });
    expect(result.current.selectedPath).toBeNull();
    expect(first.loadFile).toHaveBeenCalledTimes(1);
    expect(first.loadDiff).not.toHaveBeenCalled();
    expect(first.saveFile).not.toHaveBeenCalled();
  });
  it('does not authorize save-on-switch navigation after the source changes', async () => {
    const first = makeDataSource({ sourceKey: 'run:first' });
    const second = makeDataSource({ sourceKey: 'run:second' });
    let finish!: (value: SaveFileResult) => void;
    vi.mocked(first.saveFile!).mockImplementationOnce(() => new Promise(done => { finish = done; }));
    const { result, rerender } = renderHook(({ source }) => useCodeWorkbench({
      dataSource: source, editMode: 'direct-save', backgroundRefreshEnabled: false,
    }), { initialProps: { source: first } });
    await act(async () => { await result.current.openFile('README.md'); });
    act(() => result.current.onEdit('draft'));
    let saving!: Promise<boolean>;
    const oldOpen = result.current.openFile;
    act(() => { saving = result.current.save().then(async ok => {
      if (ok) await oldOpen('other.md');
      return ok;
    }); });
    await act(async () => rerender({ source: second }));
    await act(async () => { finish({ hash: 'H2' }); expect(await saving).toBe(false); });
    expect(result.current.selectedPath).toBeNull();
    expect(first.loadFile).toHaveBeenCalledTimes(1);
  });
  it.each(['file', 'diff'] as const)('does not change viewVersion for identical %s responses', async (mode) => {
    const source = makeDataSource();
    const { result, rerender } = renderHook(({ tick }) => useCodeWorkbench({ dataSource: source, refreshKey: tick }),
      { initialProps: { tick: 0 } });
    await act(async () => {
      if (mode === 'file') await result.current.openFile('README.md');
      else result.current.openDiff('README.md');
    });
    const version = result.current.viewVersion;
    await act(async () => rerender({ tick: 1 }));
    expect(result.current.viewVersion).toBe(version);
    vi.mocked(mode === 'file' ? source.loadFile : source.loadDiff)
      .mockResolvedValueOnce({ content: 'changed', modified_content: 'changed' });
    await act(async () => rerender({ tick: 2 }));
    expect(result.current.viewVersion).toBe(version + 1);
  });
  it.each(['before', 'after'] as const)('reloads the complete diff when navigation resolves %s Save', async (order) => {
    const source = makeDataSource();
    const { result } = renderHook(() => useCodeWorkbench({
      dataSource: source, editMode: 'direct-save', backgroundRefreshEnabled: false,
    }));
    await act(async () => { await result.current.openFile('README.md'); });
    act(() => result.current.onEdit('saved content'));
    let finishSave!: (value: SaveFileResult) => void;
    let finishOldDiff!: (value: DiffResult) => void;
    let finishFreshDiff!: (value: DiffResult) => void;
    vi.mocked(source.saveFile!).mockImplementationOnce(() => new Promise(done => { finishSave = done; }));
    vi.mocked(source.loadDiff)
      .mockImplementationOnce(() => new Promise(done => { finishOldDiff = done; }))
      .mockImplementationOnce(() => new Promise(done => { finishFreshDiff = done; }));
    let saving!: Promise<boolean>;
    act(() => { saving = result.current.save(); });
    act(() => result.current.openDiff('README.md'));
    if (order === 'before') {
      await act(async () => { finishOldDiff({ original_content: 'git base', modified_content: 'hello' }); });
    }
    await act(async () => { finishSave({ hash: 'H2' }); expect(await saving).toBe(true); });
    expect(result.current.viewMode).toBe('diff');
    expect(result.current.viewLoading).toBe(true);
    expect(result.current.isDirty).toBe(false);
    await act(async () => {
      finishFreshDiff({ original_content: 'git base', modified_content: 'saved content', patch: 'fresh patch' });
    });
    if (order === 'after') {
      await act(async () => { finishOldDiff({ original_content: 'git base', modified_content: 'hello', patch: 'old patch' }); });
    }
    expect(result.current.viewLoading).toBe(false);
    expect(result.current.viewData).toEqual({ original_content: 'git base', modified_content: 'saved content', patch: 'fresh patch' });
    expect(result.current.editedContent).toBe('saved content');
  });

  it.each(['before', 'after'] as const)('keeps saved content when reopening finishes %s Save', async (order) => {
    const source = makeDataSource();
    const { result } = renderHook(() => useCodeWorkbench({
      dataSource: source, editMode: 'direct-save', backgroundRefreshEnabled: false,
    }));
    await act(async () => { await result.current.openFile('README.md'); });
    act(() => result.current.onEdit('saved content'));
    let finishSave!: (value: SaveFileResult) => void;
    let finishOpen!: (value: FileData) => void;
    vi.mocked(source.saveFile!).mockImplementationOnce(() => new Promise(done => { finishSave = done; }));
    vi.mocked(source.loadFile).mockImplementationOnce(() => new Promise(done => { finishOpen = done; }));
    let saving!: Promise<boolean>;
    let opening!: Promise<void>;
    act(() => { saving = result.current.save(); });
    act(() => { opening = result.current.openFile('README.md'); });
    if (order === 'before') {
      await act(async () => { finishOpen({ content: 'hello', hash: 'H1' }); await opening; });
    }
    await act(async () => { finishSave({ hash: 'H2' }); expect(await saving).toBe(true); });
    expect(result.current.editedContent).toBe('saved content');
    expect(result.current.viewData?.hash).toBe('H2');
    expect(result.current.isDirty).toBe(false);
    expect(result.current.viewLoading).toBe(false);
    if (order === 'after') {
      await act(async () => { finishOpen({ content: 'hello', hash: 'H1' }); await opening; });
      expect(result.current.editedContent).toBe('saved content');
      expect(result.current.viewData?.hash).toBe('H2');
    }
  });

  it('does not replace another selected file when Save completes', async () => {
    const source = makeDataSource();
    const { result } = renderHook(() => useCodeWorkbench({ dataSource: source, editMode: 'direct-save' }));
    await act(async () => { await result.current.openFile('README.md'); });
    act(() => result.current.onEdit('saved content'));
    let finishSave!: (value: SaveFileResult) => void;
    vi.mocked(source.saveFile!).mockImplementationOnce(() => new Promise(done => { finishSave = done; }));
    let saving!: Promise<boolean>;
    act(() => { saving = result.current.save(); });
    vi.mocked(source.loadFile).mockResolvedValueOnce({ content: 'other file', hash: 'OTHER' });
    await act(async () => { await result.current.openFile('other.md'); });
    await act(async () => { finishSave({ hash: 'H2' }); await saving; });
    expect(result.current.selectedPath).toBe('other.md');
    expect(result.current.editedContent).toBe('other file');
    expect(result.current.viewData?.hash).toBe('OTHER');
    expect(result.current.editedByPath).toEqual({});
  });

  it('preserves a newer edit while the file write is pending', async () => {
    const source = makeDataSource();
    const { result } = renderHook(() => useCodeWorkbench({ dataSource: source, editMode: 'direct-save' }));
    await act(async () => { await result.current.openFile('README.md'); });
    act(() => result.current.onEdit('submitted'));
    let resolve!: (value: SaveFileResult) => void;
    vi.mocked(source.saveFile!).mockImplementationOnce(() => new Promise(done => { resolve = done; }));
    let saving!: Promise<boolean>;
    act(() => { saving = result.current.save(); });
    act(() => result.current.onEdit('newer edit'));
    await act(async () => { resolve({ hash: 'H2' }); await saving; });
    expect(result.current.editedContent).toBe('newer edit');
    expect(result.current.isDirty).toBe(true);
    await act(async () => { await result.current.save(); });
    expect(source.saveFile).toHaveBeenLastCalledWith('README.md', { content: 'newer edit', baseHash: 'H2' });
  });

  it('captures a new base after reverting a previous draft', async () => {
    const source = makeDataSource();
    const { result } = renderHook(() => useCodeWorkbench({ dataSource: source, editMode: 'direct-save' }));
    await act(async () => { await result.current.openFile('README.md'); });
    act(() => result.current.onEdit('discarded'));
    act(() => result.current.revert());
    vi.mocked(source.loadFile).mockResolvedValueOnce({ content: 'updated', hash: 'H2' });
    await act(async () => { await result.current.openFile('README.md'); });
    act(() => result.current.onEdit('new draft'));
    await act(async () => { await result.current.save(); });
    expect(source.saveFile).toHaveBeenCalledWith('README.md', { content: 'new draft', baseHash: 'H2' });
  });
  it.each(['file', 'diff'] as const)('keeps the original draft base when reopening the same %s', async (mode) => {
    const source = makeDataSource();
    const { result } = renderHook(() => useCodeWorkbench({ dataSource: source, editMode: 'direct-save' }));
    const open = async () => {
      if (mode === 'file') await result.current.openFile('README.md');
      else result.current.openDiff('README.md');
    };
    await act(open);
    act(() => result.current.onEdit('draft from H1'));
    vi.mocked(source.loadFile).mockResolvedValue({ content: 'external H2', hash: 'H2' });
    vi.mocked(source.loadDiff).mockResolvedValue({ modified_content: 'external H2' });
    await act(open);
    await act(async () => { await result.current.save(); });
    if (mode === 'file') {
      expect(source.saveFile).toHaveBeenCalledWith('README.md', { content: 'draft from H1', baseHash: 'H1' });
    } else {
      expect(source.saveFile).not.toHaveBeenCalled();
      expect(result.current.editedContent).toBe('draft from H1');
    }
  });

  it('keeps edits typed during save and uses the saved hash for the next save', async () => {
    const source = makeDataSource();
    const { result } = renderHook(() => useCodeWorkbench({ dataSource: source, editMode: 'direct-save' }));
    await act(async () => result.current.openDiff('README.md'));
    act(() => result.current.onEdit('draft 1'));
    let resolve!: (value: FileData) => void;
    vi.mocked(source.loadFile).mockImplementationOnce(() => new Promise(done => { resolve = done; }));
    let saving!: Promise<boolean>;
    act(() => { saving = result.current.save(); });
    act(() => result.current.onEdit('draft 2'));
    await act(async () => { resolve({ content: 'b', hash: 'H1' }); await saving; });
    expect(result.current.editedContent).toBe('draft 2');
    expect(result.current.isDirty).toBe(true);
    await act(async () => { await result.current.save(); });
    expect(source.saveFile).toHaveBeenLastCalledWith('README.md', { content: 'draft 2', baseHash: 'H2' });
    expect(source.loadFile).toHaveBeenCalledTimes(1);
    expect(result.current.isDirty).toBe(false);
  });
  it('does not restart initial changes loading when polling stops', async () => {
    const source = makeDataSource();
    let resolve!: (value: CodeChangesData) => void;
    vi.mocked(source.loadChanges).mockImplementationOnce(() => new Promise(done => { resolve = done; }));
    const { result, rerender } = renderHook(({ enabled }) => useCodeWorkbench({
      dataSource: source, backgroundRefreshEnabled: enabled,
    }), { initialProps: { enabled: true } });
    act(() => rerender({ enabled: false }));
    expect(source.loadChanges).toHaveBeenCalledTimes(1);
    await act(async () => resolve({ changes: [{ path: 'initial.ts' }] }));
    expect(result.current.changes[0]?.path).toBe('initial.ts');
  });

  it('loads a new source even when polling is disabled', async () => {
    const first = makeDataSource();
    const second = makeDataSource({
      loadChanges: vi.fn().mockResolvedValue({ changes: [{ path: 'second.ts' }] }),
    });
    const { result, rerender } = renderHook(({ source }) => useCodeWorkbench({
      dataSource: source, backgroundRefreshEnabled: false,
    }), { initialProps: { source: first } });
    await act(async () => {});
    await act(async () => rerender({ source: second }));
    expect(second.loadChanges).toHaveBeenCalledTimes(1);
    expect(result.current.changes[0]?.path).toBe('second.ts');
  });

  it('clears source-scoped view and drafts when sourceKey changes', async () => {
    const first = makeDataSource({ sourceKey: 'run:first' });
    const second = makeDataSource({
      sourceKey: 'run:second',
      loadChanges: vi.fn().mockResolvedValue({ changes: [{ path: 'second.ts' }] }),
    });
    const { result, rerender } = renderHook(({ source }) => useCodeWorkbench({
      dataSource: source,
      editMode: 'direct-save',
      backgroundRefreshEnabled: false,
    }), { initialProps: { source: first } });
    await act(async () => { await result.current.openFile('README.md'); });
    act(() => result.current.onEdit('draft from first run'));

    await act(async () => rerender({ source: second }));

    expect(result.current.selectedPath).toBeNull();
    expect(result.current.viewData).toBeNull();
    expect(result.current.editedByPath).toEqual({});
    expect(result.current.isDirty).toBe(false);
  });

  it('ignores a foreground view response from the previous sourceKey', async () => {
    let resolveFirst!: (value: FileData) => void;
    const first = makeDataSource({
      sourceKey: 'run:first',
      loadFile: vi.fn().mockImplementation(() => new Promise(done => { resolveFirst = done; })),
    });
    const second = makeDataSource({ sourceKey: 'run:second' });
    const { result, rerender } = renderHook(({ source }) => useCodeWorkbench({
      dataSource: source,
      backgroundRefreshEnabled: false,
    }), { initialProps: { source: first } });
    act(() => { void result.current.openFile('README.md'); });

    act(() => rerender({ source: second }));
    await act(async () => resolveFirst({ content: 'first run content', hash: 'FIRST' }));

    expect(result.current.selectedPath).toBeNull();
    expect(result.current.viewData).toBeNull();
    expect(result.current.viewLoading).toBe(false);
  });

  it('preserves source-scoped state when an adapter is recreated with the same sourceKey', async () => {
    const firstAdapter = makeDataSource({ sourceKey: 'run:first' });
    const recreatedAdapter = makeDataSource({ sourceKey: 'run:first' });
    const { result, rerender } = renderHook(({ source }) => useCodeWorkbench({
      dataSource: source,
      editMode: 'direct-save',
      backgroundRefreshEnabled: false,
    }), { initialProps: { source: firstAdapter } });
    await act(async () => { await result.current.openFile('README.md'); });
    act(() => result.current.onEdit('same run draft'));

    await act(async () => rerender({ source: recreatedAdapter }));

    expect(result.current.selectedPath).toBe('README.md');
    expect(result.current.editedContent).toBe('same run draft');
    expect(result.current.isDirty).toBe(true);
  });

  it('clears the previous source lists and summary when the new source fails to load', async () => {
    const first = makeDataSource({
      loadChanges: vi.fn().mockResolvedValue({
        changes: [{ path: 'previous.ts' }],
        repositories: [{ alias: 'previous', changes: [{ path: 'previous.ts' }] }],
        run_changes: [{ path: 'previous-artifact.md' }],
        diff_base: 'previous-base', files_changed: 1, added: 2, removed: 3, truncated: true,
      }),
    });
    const second = makeDataSource({ loadChanges: vi.fn().mockRejectedValue(new Error('offline')) });
    const { result, rerender } = renderHook(({ source }) => useCodeWorkbench({
      dataSource: source, backgroundRefreshEnabled: false,
    }), { initialProps: { source: first } });
    await act(async () => {});
    expect(result.current.changes).toEqual([{ path: 'previous.ts' }]);
    await act(async () => rerender({ source: second }));
    expect(result.current.changes).toEqual([]);
    expect(result.current.repositoryGroups).toEqual([]);
    expect(result.current.runChanges).toEqual([]);
    expect(result.current.summary).toEqual({ diffBase: '', filesChanged: 0, added: 0, removed: 0, truncated: false });
  });

  it('coalesces pending explicit refreshes and reloads both diff and changes afterward', async () => {
    const source = makeDataSource();
    const { result, rerender } = renderHook(({ tick }) =>
      useCodeWorkbench({ dataSource: source, refreshKey: tick }), { initialProps: { tick: 0 } });
    await act(async () => result.current.openDiff('README.md'));
    let diff!: (value: DiffResult) => void;
    let changes!: (value: CodeChangesData) => void;
    vi.mocked(source.loadDiff)
      .mockImplementationOnce(() => new Promise(done => { diff = done; }))
      .mockResolvedValueOnce({ modified_content: 'after action' });
    vi.mocked(source.loadChanges)
      .mockImplementationOnce(() => new Promise(done => { changes = done; }))
      .mockResolvedValueOnce({ changes: [{ path: 'after.ts' }] });
    act(() => rerender({ tick: 1 }));
    act(() => rerender({ tick: 2 }));
    act(() => rerender({ tick: 3 }));
    expect(source.loadDiff).toHaveBeenCalledTimes(2);
    await act(async () => {
      diff({ modified_content: 'before action' });
      changes({ changes: [{ path: 'before.ts' }] });
    });
    expect(source.loadDiff).toHaveBeenCalledTimes(3);
    expect(source.loadChanges).toHaveBeenCalledTimes(3);
    expect(result.current.viewData?.modified_content).toBe('after action');
    expect(result.current.changes[0]?.path).toBe('after.ts');
  });

  it('rejects a diff draft if the current file no longer matches its base content', async () => {
    const source = makeDataSource();
    const { result } = renderHook(() =>
      useCodeWorkbench({ dataSource: source, editMode: 'direct-save' }));
    await act(async () => result.current.openDiff('README.md'));
    act(() => result.current.onEdit('draft from b'));
    vi.mocked(source.loadFile).mockResolvedValueOnce({ content: 'external change', hash: 'H2' });
    await act(async () => { expect(await result.current.save()).toBe(false); });
    expect(source.saveFile).not.toHaveBeenCalled();
    expect(result.current.editedContent).toBe('draft from b');
    expect(result.current.saveError).toMatch(/conflict/i);
  });
  it.each(['file', 'diff'] as const)('ignores %s refresh if editing started while it was pending', async (mode) => {
    const source = makeDataSource();
    const { result, rerender } = renderHook(({ tick }) =>
      useCodeWorkbench({ dataSource: source, refreshKey: tick, editMode: 'direct-save' }),
    { initialProps: { tick: 0 } });
    await act(async () => {
      if (mode === 'file') await result.current.openFile('README.md');
      else result.current.openDiff('README.md');
    });
    const before = result.current.viewData;
    let resolve!: (data: FileData & DiffResult) => void;
    vi.mocked(mode === 'file' ? source.loadFile : source.loadDiff)
      .mockImplementationOnce(() => new Promise<FileData & DiffResult>((done) => { resolve = done; }));
    act(() => rerender({ tick: 1 }));
    act(() => result.current.onEdit('local draft'));
    await act(async () => resolve({ content: 'remote', modified_content: 'remote', hash: 'H2' }));
    expect(result.current.viewData).toBe(before);
    expect(result.current.editedContent).toBe('local draft');
    if (mode === 'file') {
      await act(async () => { await result.current.save(); });
      expect(source.saveFile).toHaveBeenCalledWith('README.md', { content: 'local draft', baseHash: 'H1' });
    }
  });

  it('lets a slow background response finish across several ticks', async () => {
    const source = makeDataSource();
    const { result, rerender } = renderHook(({ tick }) =>
      useCodeWorkbench({ dataSource: source, refreshKey: tick }), { initialProps: { tick: 0 } });
    await act(async () => { await result.current.openFile('README.md'); });
    let resolve!: (data: FileData) => void;
    vi.mocked(source.loadFile)
      .mockImplementationOnce(() => new Promise(done => { resolve = done; }))
      .mockImplementationOnce(() => new Promise(() => {}));
    act(() => rerender({ tick: 1 }));
    act(() => rerender({ tick: 2 }));
    act(() => rerender({ tick: 3 }));
    expect(source.loadFile).toHaveBeenCalledTimes(2);
    await act(async () => resolve({ content: 'slow result', hash: 'H2' }));
    expect(result.current.viewData?.content).toBe('slow result');
  });

  it('ignores pending file and changes responses after polling is disabled', async () => {
    const source = makeDataSource();
    const { result, rerender } = renderHook(({ tick, enabled }) =>
      useCodeWorkbench({ dataSource: source, refreshKey: tick, backgroundRefreshEnabled: enabled }),
    { initialProps: { tick: 0, enabled: true } });
    await act(async () => { await result.current.openFile('README.md'); });
    const before = result.current.changes;
    let file!: (data: FileData) => void;
    let changes!: (data: CodeChangesData) => void;
    vi.mocked(source.loadFile).mockImplementationOnce(() => new Promise(done => { file = done; }));
    vi.mocked(source.loadChanges).mockImplementationOnce(() => new Promise(done => { changes = done; }));
    act(() => rerender({ tick: 1, enabled: true }));
    act(() => rerender({ tick: 1, enabled: false }));
    await act(async () => { file({ content: 'late' }); changes({ changes: [] }); });
    expect(result.current.viewData?.content).toBe('hello');
    expect(result.current.changes).toBe(before);
  });

  it('keeps the last changes list on a refresh error', async () => {
    const source = makeDataSource();
    const { result, rerender } = renderHook(({ tick }) =>
      useCodeWorkbench({ dataSource: source, refreshKey: tick }), { initialProps: { tick: 0 } });
    await act(async () => {});
    const before = result.current.changes;
    vi.mocked(source.loadChanges).mockRejectedValueOnce(new Error('offline'));
    const summaryBefore = result.current.summary;
    const repositoriesBefore = result.current.repositoryGroups;
    const runChangesBefore = result.current.runChanges;
    await act(async () => rerender({ tick: 1 }));
    expect(result.current.changes).toBe(before);
    expect(result.current.changes).toHaveLength(1);
    expect(result.current.summary).toBe(summaryBefore);
    expect(result.current.repositoryGroups).toBe(repositoriesBefore);
    expect(result.current.runChanges).toBe(runChangesBefore);
  });
  let ds: DataSourceAdapter;
  beforeEach(() => {
    ds = makeDataSource();
  });

  it('открывает файл и отдаёт содержимое', async () => {
    const { result } = renderHook(() =>
      useCodeWorkbench({ dataSource: ds, refreshKey: 0, editMode: 'direct-save' }),
    );
    await act(async () => {
      await result.current.openFile('README.md');
    });
    expect(result.current.editedContent).toBe('hello');
    expect(result.current.isDirty).toBe(false);
  });

  it('правка помечает dirty; save шлёт baseHash и очищает dirty', async () => {
    const { result } = renderHook(() =>
      useCodeWorkbench({ dataSource: ds, refreshKey: 0, editMode: 'direct-save' }),
    );
    await act(async () => {
      await result.current.openFile('README.md');
    });
    act(() => {
      result.current.onEdit('hello EDITED');
    });
    expect(result.current.isDirty).toBe(true);
    expect(result.current.editedContent).toBe('hello EDITED');
    await act(async () => {
      await result.current.save();
    });
    expect(ds.saveFile).toHaveBeenCalledWith('README.md', { content: 'hello EDITED', baseHash: 'H1' });
    expect(result.current.isDirty).toBe(false);
  });

  it('БАГ: save для diff-открытого файла (без hash) дочитывает hash через loadFile, а не шлёт null', async () => {
    const { result } = renderHook(() =>
      useCodeWorkbench({ dataSource: ds, refreshKey: 0, editMode: 'direct-save' }),
    );
    // Изменённый файл открывается как ДИФФ — ответ diff'а не содержит hash.
    await act(async () => {
      result.current.openDiff('README.md');
    });
    act(() => {
      result.current.onEdit('EDITED');
    });
    vi.mocked(ds.loadFile).mockClear();
    vi.mocked(ds.loadFile).mockResolvedValueOnce({ content: 'b', hash: 'H1' });
    await act(async () => {
      await result.current.save();
    });
    expect(ds.loadFile).toHaveBeenCalledWith('README.md');
    expect(ds.saveFile).toHaveBeenCalledWith('README.md', { content: 'EDITED', baseHash: 'H1' });
    expect(result.current.isDirty).toBe(false);
  });

  it('save-ошибка (stale) сохраняет буфер и выставляет saveError', async () => {
    vi.mocked(ds.saveFile!).mockRejectedValueOnce(new Error('conflict: stale'));
    const { result } = renderHook(() =>
      useCodeWorkbench({ dataSource: ds, refreshKey: 0, editMode: 'direct-save' }),
    );
    await act(async () => {
      await result.current.openFile('README.md');
    });
    act(() => {
      result.current.onEdit('hello EDITED');
    });
    await act(async () => {
      await result.current.save();
    });
    expect(result.current.saveError).toMatch(/stale/);
    expect(result.current.isDirty).toBe(true);
  });

  it('compares a resumed Run to the draft base without replacing the unsaved file', async () => {
    const source = makeDataSource();
    const { result, rerender } = renderHook((version: number) => useCodeWorkbench({
      dataSource: source, refreshKey: version, reconcileKey: version,
      editMode: version ? 'readonly' : 'direct-save',
    }), { initialProps: 0 });
    await act(async () => result.current.openFile('README.md'));
    act(() => result.current.onEdit('local draft'));
    vi.mocked(source.loadFile).mockResolvedValueOnce({ content: 'changed upstream', hash: 'H2' });
    await act(async () => rerender(1));
    expect(result.current.draftOutdated).toBe(true);
    expect(result.current.editedContent).toBe('local draft');
    expect(source.loadFile).toHaveBeenCalledTimes(2);
  });

  it('keeps a draft visible and skips diff polling after edit mode becomes readonly', async () => {
    const { result, rerender } = renderHook(
      ({ rk, editMode }: { rk: number; editMode: 'direct-save' | 'readonly' }) =>
        useCodeWorkbench({ dataSource: ds, refreshKey: rk, editMode }),
      { initialProps: { rk: 0, editMode: 'direct-save' as 'direct-save' | 'readonly' } },
    );
    await act(async () => { result.current.openDiff('README.md'); });
    act(() => result.current.onEdit('UNSAVED DIFF'));
    vi.mocked(ds.loadDiff).mockClear();

    act(() => rerender({ rk: 1, editMode: 'readonly' }));

    expect(result.current.editedContent).toBe('UNSAVED DIFF');
    expect(result.current.isDirty).toBe(true);
    expect(ds.loadDiff).not.toHaveBeenCalled();
  });

  it('поллинг (refreshKey++) не затирает открытый dirty-файл', async () => {
    const { result, rerender } = renderHook(
      ({ rk }: { rk: number }) =>
        useCodeWorkbench({ dataSource: ds, refreshKey: rk, editMode: 'direct-save' }),
      { initialProps: { rk: 0 } },
    );
    await act(async () => {
      await result.current.openFile('README.md');
    });
    act(() => {
      result.current.onEdit('DIRTY');
    });
    vi.mocked(ds.loadFile).mockClear();
    await act(async () => {
      rerender({ rk: 1 });
    });
    // содержимое файла с правкой не перезагружалось
    expect(ds.loadFile).not.toHaveBeenCalled();
    expect(result.current.editedContent).toBe('DIRTY');
  });

  it('фоновый refreshKey сохраняет открытый файл на экране до ответа', async () => {
    const { result, rerender } = renderHook(
      ({ rk }: { rk: number }) =>
        useCodeWorkbench({ dataSource: ds, refreshKey: rk, editMode: 'readonly' }),
      { initialProps: { rk: 0 } },
    );
    await act(async () => {
      await result.current.openFile('README.md');
    });

    let resolveRefresh!: (value: { content: string; language: string; hash: string }) => void;
    vi.mocked(ds.loadFile).mockImplementationOnce(
      () => new Promise((resolve) => { resolveRefresh = resolve; }),
    );

    act(() => {
      rerender({ rk: 1 });
    });

    expect(result.current.viewLoading).toBe(false);
    expect(result.current.viewData?.content).toBe('hello');

    await act(async () => {
      resolveRefresh({ content: 'hello refreshed', language: 'markdown', hash: 'H2' });
    });
    expect(result.current.viewData?.content).toBe('hello refreshed');
  });

  it('фоновый refreshKey сохраняет открытый diff на экране до ответа', async () => {
    const { result, rerender } = renderHook(
      ({ rk }: { rk: number }) =>
        useCodeWorkbench({ dataSource: ds, refreshKey: rk, editMode: 'readonly' }),
      { initialProps: { rk: 0 } },
    );
    await act(async () => {
      result.current.openDiff('README.md');
    });

    let resolveRefresh!: (value: {
      patch: string;
      original_content: string;
      modified_content: string;
    }) => void;
    vi.mocked(ds.loadDiff).mockImplementationOnce(
      () => new Promise((resolve) => { resolveRefresh = resolve; }),
    );

    act(() => {
      rerender({ rk: 1 });
    });

    expect(result.current.viewLoading).toBe(false);
    expect(result.current.viewData?.modified_content).toBe('b');

    await act(async () => {
      resolveRefresh({ patch: '@@ refreshed', original_content: 'a', modified_content: 'c' });
    });
    expect(result.current.viewData?.modified_content).toBe('c');
  });

  it('refreshKey не прерывает незавершённое открытие файла пользователем', async () => {
    const { result, rerender } = renderHook(
      ({ rk }: { rk: number }) =>
        useCodeWorkbench({ dataSource: ds, refreshKey: rk, editMode: 'readonly' }),
      { initialProps: { rk: 0 } },
    );
    await act(async () => {
      await result.current.openFile('README.md');
    });

    let resolveForeground!: (value: { content: string; language: string; hash: string }) => void;
    vi.mocked(ds.loadFile)
      .mockImplementationOnce(() => new Promise((resolve) => { resolveForeground = resolve; }));

    let foregroundRequest!: Promise<void>;
    act(() => {
      foregroundRequest = result.current.openFile('src/App.tsx');
    });
    act(() => {
      rerender({ rk: 1 });
    });

    await act(async () => {
      resolveForeground({ content: 'export const App = 1;', language: 'typescript', hash: 'APP1' });
      await foregroundRequest;
    });

    expect(result.current.selectedPath).toBe('src/App.tsx');
    expect(result.current.viewLoading).toBe(false);
    expect(result.current.viewData?.content).toBe('export const App = 1;');
    expect(result.current.viewError).toBe('');
    expect(ds.loadFile).toHaveBeenCalledTimes(2);
  });

  it('ошибка background refresh не убирает загруженный файл', async () => {
    const { result, rerender } = renderHook(
      ({ rk }: { rk: number }) =>
        useCodeWorkbench({ dataSource: ds, refreshKey: rk, editMode: 'readonly' }),
      { initialProps: { rk: 0 } },
    );
    await act(async () => {
      await result.current.openFile('README.md');
    });
    vi.mocked(ds.loadFile).mockRejectedValueOnce(new Error('polling failed'));

    await act(async () => {
      rerender({ rk: 1 });
      await Promise.resolve();
    });

    expect(result.current.viewData?.content).toBe('hello');
    expect(result.current.viewError).toBe('');
  });

  it('в readonly режиме onEdit не помечает dirty и save — no-op', async () => {
    const { result } = renderHook(() =>
      useCodeWorkbench({ dataSource: ds, refreshKey: 0, editMode: 'readonly' }),
    );
    await act(async () => {
      await result.current.openFile('README.md');
    });
    act(() => {
      result.current.onEdit('hello EDITED');
    });
    expect(result.current.isDirty).toBe(false);
    await act(async () => {
      await result.current.save();
    });
    expect(ds.saveFile).not.toHaveBeenCalled();
  });

  it('БАГ 1: openDiff без content в ответе — editedContent берётся из modified_content (Source tab не пустой)', async () => {
    vi.mocked(ds.loadDiff).mockResolvedValueOnce({
      patch: '',
      original_content: 'a',
      modified_content: 'hello MODIFIED',
      isForm: false,
    });
    const { result } = renderHook(() =>
      useCodeWorkbench({ dataSource: ds, refreshKey: 0, editMode: 'buffered' }),
    );
    await act(async () => {
      result.current.openDiff('README.md');
    });
    expect(result.current.editedContent).toBe('hello MODIFIED');
    expect(result.current.isDirty).toBe(false);
  });

  it('marks a selected diff as loading until the current request resolves', async () => {
    let resolveDiff!: (value: {
      patch: string;
      original_content: string;
      modified_content: string;
    }) => void;
    vi.mocked(ds.loadDiff).mockImplementationOnce(
      () => new Promise((resolve) => { resolveDiff = resolve; }),
    );
    const { result } = renderHook(() => useCodeWorkbench({ dataSource: ds }));

    act(() => result.current.openDiff('README.md'));

    expect(result.current.viewLoading).toBe(true);
    expect(result.current.viewData).toBeNull();

    await act(async () => {
      resolveDiff({ patch: '@@', original_content: 'old', modified_content: 'new' });
    });
    expect(result.current.viewLoading).toBe(false);
    expect(result.current.viewData?.patch).toBe('@@');
  });

  it('exposes a load error separately from an empty diff', async () => {
    vi.mocked(ds.loadDiff).mockRejectedValueOnce(new Error('network down'));
    const { result } = renderHook(() => useCodeWorkbench({ dataSource: ds }));

    await act(async () => {
      result.current.openDiff('README.md');
      await Promise.resolve();
    });

    expect(result.current.viewLoading).toBe(false);
    expect(result.current.viewData).toBeNull();
    expect(result.current.viewError).toBe('network down');
  });
});
});
