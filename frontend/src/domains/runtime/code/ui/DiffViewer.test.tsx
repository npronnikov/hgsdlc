import { afterEach, describe, it, expect, vi } from 'vitest';
import { render, screen, fireEvent, act, waitFor } from '@testing-library/react';
import { useEffect, useRef } from 'react';
import DiffViewer from './DiffViewer';
import { CodeChangesWorkbench } from './CodeChangesWorkbench';
import type { DataSourceAdapter } from '../model/types';

let fileScrollTop = 0;
let selection = { startLineNumber: 1, startColumn: 1, endLineNumber: 1, endColumn: 1 };
let fileDisposed = false;
let mounts = 0;
const fileEditorInstance = {
  saveViewState: vi.fn(() => {
    if (fileDisposed) throw new Error('disposed');
    return { scrollTop: fileScrollTop, selection };
  }),
  restoreViewState: vi.fn((state: { scrollTop: number; selection: typeof selection }) => {
    if (fileDisposed) throw new Error('disposed');
    fileScrollTop = state.scrollTop;
    selection = state.selection;
  }),
  getScrollTop: () => fileScrollTop,
  setScrollTop: (value: number) => {
    fileScrollTop = value;
  },
};
let diffScrollTop = 0;
let diffDisposed = false;
const diffEditorInstance = {
  saveViewState: vi.fn(() => {
    if (diffDisposed) throw new Error('disposed diff');
    return { modified: { scrollTop: diffScrollTop } };
  }),
  restoreViewState: vi.fn((state: { modified?: { scrollTop: number } }) => {
    if (diffDisposed) throw new Error('disposed diff');
    if (state.modified) diffScrollTop = state.modified.scrollTop;
  }),
  getScrollTop: () => diffScrollTop,
  setScrollTop: (value: number) => {
    diffScrollTop = value;
  },
  getModifiedEditor: vi.fn(() => ({
    getModel: vi.fn(() => null),
    deltaDecorations: vi.fn(() => []),
  })),
};

// Contract fake повторяет важный для этой регрессии порядок @monaco-editor/react@4.7:
// onMount и controlled value обрабатываются в passive effects; setValue в readonly-режиме
// сбрасывает viewport. Тест ниже проверяет итоговый scrollTop, а не только вызов spy.
vi.mock('@monaco-editor/react', () => ({
  __esModule: true,
  default: function MockEditor({
    value,
    onChange,
    onMount,
    options,
  }: {
    value?: string;
    onChange?: (v: string) => void;
    onMount?: (editor: typeof fileEditorInstance) => void;
    options?: { readOnly?: boolean };
  }) {
    const onMountRef = useRef(onMount);
    const firstValueEffectRef = useRef(true);
    useEffect(() => {
      fileDisposed = false;
      mounts += 1;
      onMountRef.current?.(fileEditorInstance);
      return () => { fileDisposed = true; };
    }, []);
    useEffect(() => {
      if (firstValueEffectRef.current) {
        firstValueEffectRef.current = false;
        return;
      }
      if (options?.readOnly) {
        fileEditorInstance.setScrollTop(0);
        selection = { startLineNumber: 1, startColumn: 1, endLineNumber: 1, endColumn: 1 };
      }
    }, [options?.readOnly, value]);
    return (
      <textarea
        data-testid="editor"
        data-readonly={String(!!options?.readOnly)}
        value={value ?? ''}
        onChange={(e) => onChange && onChange(e.target.value)}
      />
    );
  },
  DiffEditor: function MockDiffEditor({
    original,
    modified,
    options,
    onMount,
    keepCurrentOriginalModel,
    keepCurrentModifiedModel,
  }: {
    original?: string;
    modified?: string;
    options?: Record<string, unknown>;
    onMount?: (editor: typeof diffEditorInstance) => void;
    keepCurrentOriginalModel?: boolean;
    keepCurrentModifiedModel?: boolean;
  }) {
    const onMountRef = useRef(onMount);
    const firstValueEffectRef = useRef(true);
    useEffect(() => {
      diffDisposed = false;
      onMountRef.current?.(diffEditorInstance);
      return () => { diffDisposed = true; };
    }, []);
    useEffect(() => {
      if (firstValueEffectRef.current) {
        firstValueEffectRef.current = false;
        return;
      }
      diffEditorInstance.setScrollTop(0);
    }, [modified, original]);
    return (
      <div
        data-testid="diff-editor"
        data-options={JSON.stringify(options ?? {})}
        data-keep-original={String(!!keepCurrentOriginalModel)}
        data-keep-modified={String(!!keepCurrentModifiedModel)}
      />
    );
  },
}));

// В v2 useThemeMode/configureMonacoThemes/getMonacoThemeName приходят из @shared/index.
vi.mock('@shared/index', async (importOriginal) => ({
  ...await importOriginal<typeof import('@shared/index')>(),
  useThemeMode: () => ({ isDark: false }),
  configureMonacoThemes: () => {},
  getMonacoThemeName: () => 'vs',
}));

afterEach(() => {
  vi.restoreAllMocks();
  fileScrollTop = 0;
  mounts = 0;
  diffScrollTop = 0;
  fileEditorInstance.saveViewState.mockClear();
  fileEditorInstance.restoreViewState.mockClear();
  diffEditorInstance.saveViewState.mockClear();
  diffEditorInstance.restoreViewState.mockClear();
});

describe('DiffViewer file mode editing', () => {
  it.each(['binary', 'tooLarge', 'deleted'] as const)('does not restore a disposed editor on %s', (flag) => {
    const { rerender } = render(<DiffViewer mode="file" content="before" viewVersion={0} />);
    expect(() => rerender(<DiffViewer mode="file" content="after" viewVersion={1} {...{ [flag]: true }} />))
      .not.toThrow();
    expect(screen.queryByTestId('editor')).toBeNull();
    expect(fileEditorInstance.restoreViewState).not.toHaveBeenCalled();
  });

  it('keeps the editor instance, cursor, selection and scroll through the complete workbench', async () => {
    const source = {
      loadChanges: vi.fn().mockResolvedValue({ changes: [] }),
      loadFile: vi.fn().mockResolvedValue({ content: 'before', hash: 'H1' }),
      loadDiff: vi.fn().mockResolvedValue({}),
    } as unknown as DataSourceAdapter;
    const { rerender } = render(<CodeChangesWorkbench dataSource={source} refreshKey={0}
      focusPath="main.ts" showFullTree={false} />);
    const node = await screen.findByTestId('editor');
    await waitFor(() => expect(mounts).toBe(1));
    const initialMounts = mounts;
    for (const selected of [
      { startLineNumber: 2, startColumn: 3, endLineNumber: 2, endColumn: 3 },
      { startLineNumber: 2, startColumn: 3, endLineNumber: 4, endColumn: 7 },
    ]) {
      selection = selected;
      fileScrollTop = 420;
      vi.mocked(source.loadFile).mockResolvedValueOnce({ content: JSON.stringify(selected), hash: 'H2' });
      await act(async () => rerender(<CodeChangesWorkbench dataSource={source}
        refreshKey={selected.endLineNumber} focusPath="main.ts" showFullTree={false} />));
      expect(screen.getByTestId('editor')).toBe(node);
      expect(mounts).toBe(initialMounts);
      expect(selection).toEqual(selected);
      expect(fileScrollTop).toBe(420);
    }
  });

  it('keeps an existing draft visible when the workbench becomes readonly', async () => {
    const source = {
      fullTree: false,
      loadChanges: vi.fn().mockResolvedValue({ changes: [] }),
      loadFile: vi.fn().mockResolvedValue({ content: 'before', hash: 'H1' }),
      loadDiff: vi.fn().mockResolvedValue({}),
    } as unknown as DataSourceAdapter;
    const { rerender } = render(
      <CodeChangesWorkbench
        dataSource={source}
        focusPath="main.ts"
        showFullTree={false}
        editMode="direct-save"
        backgroundRefreshEnabled={false}
      />,
    );
    const editor = await screen.findByTestId('editor');
    fireEvent.change(editor, { target: { value: 'unsaved draft' } });

    rerender(
      <CodeChangesWorkbench
        dataSource={source}
        focusPath="main.ts"
        showFullTree={false}
        editMode="readonly"
        backgroundRefreshEnabled={false}
      />,
    );

    expect(screen.getByTestId('editor')).toHaveValue('unsaved draft');
    expect(screen.getByTestId('editor')).toHaveAttribute('data-readonly', 'true');
  });

  it('редактируемый когда readOnly=false и зовёт onChange', () => {
    const onChange = vi.fn();
    render(<DiffViewer mode="file" content="hello" readOnly={false} onChange={onChange} />);
    const editor = screen.getByTestId('editor');
    expect(editor.getAttribute('data-readonly')).toBe('false');
    fireEvent.change(editor, { target: { value: 'hello world' } });
    expect(onChange).toHaveBeenCalledWith('hello world');
  });

  it('по умолчанию read-only', () => {
    render(<DiffViewer mode="file" content="hello" />);
    expect(screen.getByTestId('editor').getAttribute('data-readonly')).toBe('true');
  });

  it('сохраняет фактический scrollTop после passive setValue в readonly Monaco', () => {
    const { rerender } = render(
      <DiffViewer mode="file" viewKey="README.md" viewVersion={1} content="before" />,
    );
    fileEditorInstance.setScrollTop(420);

    rerender(<DiffViewer mode="file" viewKey="README.md" viewVersion={2} content="after" />);

    expect(fileEditorInstance.getScrollTop()).toBe(420);
  });

  it('не восстанавливает view state на controlled-изменении от локального ввода', () => {
    const { rerender } = render(
      <DiffViewer mode="file" viewKey="README.md" viewVersion={1} content="before" readOnly={false} />,
    );

    rerender(<DiffViewer mode="file" viewKey="README.md" viewVersion={1} content="typed" readOnly={false} />);

    expect(fileEditorInstance.saveViewState).not.toHaveBeenCalled();
    expect(fileEditorInstance.restoreViewState).not.toHaveBeenCalled();
  });
});

describe('DiffViewer diff mode whitespace handling', () => {
  it.each(['binary', 'tooLarge', 'deleted', 'empty'] as const)('does not restore a disposed diff on %s', (flag) => {
    const { rerender } = render(<DiffViewer mode="diff" originalContent="a" modifiedContent="b" viewVersion={0} />);
    expect(() => rerender(<DiffViewer mode="diff" originalContent="a"
      modifiedContent={flag === 'empty' ? 'a' : 'b'} viewVersion={1}
      {...(flag === 'empty' ? {} : { [flag]: true })} />)).not.toThrow();
    expect(screen.queryByTestId('diff-editor')).toBeNull();
    expect(diffEditorInstance.restoreViewState).not.toHaveBeenCalled();
  });
  it('БАГ 2: передаёт ignoreTrimWhitespace=false в DiffEditor, чтобы пробельные изменения подсвечивались', () => {
    render(
      <DiffViewer mode="diff" diffMode="side-by-side" originalContent="a" modifiedContent="a " />,
    );
    const diffEditor = screen.getByTestId('diff-editor');
    const options = JSON.parse(diffEditor.getAttribute('data-options') ?? '{}');
    expect(options.ignoreTrimWhitespace).toBe(false);
  });

  it('держит модели за собой (keepCurrentModel), чтобы обойти dispose-order баг @monaco-editor/react при размонтировании DiffEditor', () => {
    render(
      <DiffViewer mode="diff" diffMode="side-by-side" originalContent="a" modifiedContent="b" />,
    );
    const diffEditor = screen.getByTestId('diff-editor');
    expect(diffEditor.getAttribute('data-keep-original')).toBe('true');
    expect(diffEditor.getAttribute('data-keep-modified')).toBe('true');
  });

  it('сохраняет фактический scrollTop после passive setValue в Monaco DiffEditor', () => {
    const { rerender } = render(
      <DiffViewer mode="diff" viewKey="README.md" viewVersion={1} originalContent="a" modifiedContent="b" />,
    );
    diffEditorInstance.setScrollTop(840);

    rerender(
      <DiffViewer mode="diff" viewKey="README.md" viewVersion={2} originalContent="a" modifiedContent="c" />,
    );

    expect(diffEditorInstance.getScrollTop()).toBe(840);
  });
});
