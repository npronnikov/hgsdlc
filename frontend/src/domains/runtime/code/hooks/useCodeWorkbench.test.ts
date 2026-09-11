import { describe, it, expect, vi, beforeEach } from 'vitest';
import { renderHook, act } from '@testing-library/react';
import { useCodeWorkbench } from './useCodeWorkbench';
import type { DataSourceAdapter } from '../model/types';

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
