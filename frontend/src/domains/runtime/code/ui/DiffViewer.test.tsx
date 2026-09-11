import { afterEach, describe, it, expect, vi } from 'vitest';
import { render, screen, fireEvent } from '@testing-library/react';
import { useEffect, useRef } from 'react';
import DiffViewer from './DiffViewer';

let fileScrollTop = 0;
const fileEditorInstance = {
  saveViewState: vi.fn(() => ({ scrollTop: fileScrollTop })),
  restoreViewState: vi.fn((state: { scrollTop: number }) => {
    fileScrollTop = state.scrollTop;
  }),
  getScrollTop: () => fileScrollTop,
  setScrollTop: (value: number) => {
    fileScrollTop = value;
  },
};
let diffScrollTop = 0;
const diffEditorInstance = {
  saveViewState: vi.fn(() => ({ modified: { scrollTop: diffScrollTop } })),
  restoreViewState: vi.fn((state: { modified?: { scrollTop: number } }) => {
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
      onMountRef.current?.(fileEditorInstance);
    }, []);
    useEffect(() => {
      if (firstValueEffectRef.current) {
        firstValueEffectRef.current = false;
        return;
      }
      if (options?.readOnly) {
        fileEditorInstance.setScrollTop(0);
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
      onMountRef.current?.(diffEditorInstance);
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
vi.mock('@shared/index', () => ({
  useThemeMode: () => ({ isDark: false }),
  configureMonacoThemes: () => {},
  getMonacoThemeName: () => 'vs',
}));

afterEach(() => {
  vi.restoreAllMocks();
  fileScrollTop = 0;
  diffScrollTop = 0;
  fileEditorInstance.saveViewState.mockClear();
  fileEditorInstance.restoreViewState.mockClear();
  diffEditorInstance.saveViewState.mockClear();
  diffEditorInstance.restoreViewState.mockClear();
});

describe('DiffViewer file mode editing', () => {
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
