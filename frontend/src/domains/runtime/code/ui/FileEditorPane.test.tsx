import { describe, it, expect, vi } from 'vitest';
import { render, screen, fireEvent } from '@testing-library/react';
import type { DiffResult, FileData } from '../model/types';
import FileEditorPane from './FileEditorPane';
import type { DataSourceAdapter } from '../model/types';
import { selectionContext } from '../../gate/testing/commentFixtures';

vi.mock('@monaco-editor/react', () => ({
  __esModule: true,
  default: ({
    value,
    onChange,
    options,
  }: {
    value?: string;
    onChange?: (v: string) => void;
    options?: { readOnly?: boolean };
  }) => (
    <textarea
      data-testid="editor"
      data-readonly={String(!!options?.readOnly)}
      value={value ?? ''}
      onChange={(e) => onChange && onChange(e.target.value)}
    />
  ),
  DiffEditor: ({ original, modified }: { original?: string; modified?: string }) => (
    <div
      data-testid="diff-editor"
      data-original={original ?? ''}
      data-modified={modified ?? ''}
    />
  ),
}));

vi.mock('@shared/index', () => ({
  useThemeMode: () => ({ isDark: false }),
  configureMonacoThemes: () => {},
  getMonacoThemeName: () => 'vs',
}));

vi.mock('./FilePreview', () => ({
  __esModule: true,
  default: ({ path }: { path: string }) => (
    <div data-testid="file-preview">preview:{path}</div>
  ),
  previewKindForPath: (path: string | null | undefined) => {
    if (!path) return null;
    if (path.endsWith('.md')) return 'markdown';
    if (path.endsWith('.mmd')) return 'mermaid';
    if (path.endsWith('.dbml')) return 'dbml';
    if (/\.(png|jpe?g|gif|webp|svg)$/.test(path)) return 'image';
    return null;
  },
}));

vi.mock('./FormArtifactEditor', () => ({
  __esModule: true,
  default: ({
    content,
    onChange,
    readOnly,
  }: {
    content?: string;
    onChange?: (v: string) => void;
    readOnly?: boolean;
  }) => (
    <div data-testid="form-artifact-editor" data-readonly={String(!!readOnly)}>
      <textarea
        data-testid="form-buffer"
        value={content ?? ''}
        onChange={(e) => onChange && onChange(e.target.value)}
      />
    </div>
  ),
}));

const base = {
  selectedPath: 'README.md',
  viewMode: 'file' as const,
  viewData: { content: 'hello', language: 'markdown', hash: 'H1' } as DiffResult & FileData,
  diffMode: 'side-by-side' as const,
  onDiffModeChange: () => {},
  editMode: 'direct-save' as const,
  editedContent: 'hello',
  isDirty: false,
  onEdit: vi.fn(),
  onSave: vi.fn(),
  onRevert: vi.fn(),
  saving: false,
  saveError: '',
  dataSource: {} as DataSourceAdapter,
  hasChanges: true,
};

describe('FileEditorPane', () => {
  it.each(['src/a.mmd', 'src/a.md'])('opens a discussion in Diff instead of Preview for %s', (filePath) => {
    const props = { ...base, selectedPath: `backend/${filePath}`, viewMode: 'diff' as const,
      viewData: { repository_alias: 'backend', file_path: filePath, base_sha: 'a'.repeat(40), head_sha: 'b'.repeat(40),
        original_content: 'old', modified_content: 'new', patch: 'diff' } };
    const { rerender } = render(<FileEditorPane {...props} />);
    fireEvent.click(screen.getByRole('radio', { name: 'Preview' }));
    rerender(<FileEditorPane {...props} jumpTo={{ ...selectionContext, filePath }} />);
    expect(screen.getByRole('radio', { name: 'Diff' })).toBeChecked();
  });

  it('shows loading instead of the empty-diff message while content is pending', () => {
    render(
      <FileEditorPane
        {...base}
        viewMode="diff"
        viewData={null}
        viewLoading
      />,
    );

    expect(screen.getByText(/loading/i)).toBeInTheDocument();
    expect(screen.queryByText(/no changes in this file/i)).toBeNull();
  });

  it('shows a load error instead of the empty-diff message', () => {
    render(
      <FileEditorPane
        {...base}
        viewMode="diff"
        viewData={null}
        viewError="network down"
      />,
    );

    expect(screen.getByText('network down')).toBeInTheDocument();
    expect(screen.queryByText(/no changes in this file/i)).toBeNull();
  });

  it('keeps the empty-diff message after a successful empty response', () => {
    render(
      <FileEditorPane
        {...base}
        viewMode="diff"
        viewData={{ patch: '', original_content: '', modified_content: '' }}
      />,
    );

    expect(screen.getByText(/no changes in this file/i)).toBeInTheDocument();
  });

  it('Save задизейблен когда нет правок', () => {
    render(<FileEditorPane {...base} />);
    expect(screen.getByRole('button', { name: /save/i })).toBeDisabled();
  });

  it('Save активен и зовёт onSave когда dirty', () => {
    const onSave = vi.fn();
    render(<FileEditorPane {...base} isDirty editedContent="hello EDITED" onSave={onSave} />);
    const btn = screen.getByRole('button', { name: /save/i });
    expect(btn).toBeEnabled();
    fireEvent.click(btn);
    expect(onSave).toHaveBeenCalled();
  });

  it('в buffered-режиме нет кнопки Save (правки уходят на Submit input), Revert доступен', () => {
    render(
      <FileEditorPane {...base} editMode="buffered" isDirty editedContent="hello EDITED" />,
    );
    expect(screen.queryByRole('button', { name: /save/i })).toBeNull();
    expect(screen.getByRole('button', { name: /revert/i })).toBeInTheDocument();
  });

  it('в buffered-режиме при наличии правок показывает подсказку про Submit input', () => {
    render(
      <FileEditorPane {...base} editMode="buffered" isDirty editedContent="hello EDITED" />,
    );
    expect(screen.getByText(/submit input/i)).toBeInTheDocument();
  });

  it('fileEditable=false делает файл read-only даже в buffered-режиме (нет Save/Revert)', () => {
    render(
      <FileEditorPane
        {...base}
        editMode="buffered"
        fileEditable={false}
        isDirty
        editedContent="x"
      />,
    );
    expect(screen.getByTestId('editor').getAttribute('data-readonly')).toBe('true');
    expect(screen.queryByRole('button', { name: /save/i })).toBeNull();
    expect(screen.queryByRole('button', { name: /revert/i })).toBeNull();
  });

  it('в readonly-режиме нет кнопки Save и редактор read-only', () => {
    render(<FileEditorPane {...base} editMode="readonly" />);
    expect(screen.queryByRole('button', { name: /save/i })).toBeNull();
    expect(screen.getByTestId('editor').getAttribute('data-readonly')).toBe('true');
  });

  it('показывает таб Preview для preview-форматов и рендерит FilePreview при выборе', () => {
    render(<FileEditorPane {...base} selectedPath="README.md" dataSource={base.dataSource} />);
    const previewTab = screen.getByRole('radio', { name: /preview/i });
    expect(previewTab).toBeInTheDocument();
    fireEvent.click(previewTab);
    expect(screen.getByTestId('file-preview')).toHaveTextContent('preview:README.md');
  });

  it('визуальные форматы (mmd/dbml/svg/jpeg) открываются сразу в Preview, даже при наличии диффа', () => {
    for (const p of ['docs/demo/diagram.mmd', 'docs/demo/schema.dbml', 'docs/demo/logo.svg', 'img/photo.jpeg']) {
      const { unmount } = render(
        <FileEditorPane
          {...base}
          selectedPath={p}
          viewMode="diff"
          hasChanges
          viewData={{ original_content: 'a', modified_content: 'b' }}
        />,
      );
      expect(screen.getByTestId('file-preview')).toHaveTextContent(`preview:${p}`);
      unmount();
    }
  });

  it('editable action-файл открывается сразу в Source (редактируемым), а не в Preview', () => {
    render(
      <FileEditorPane
        {...base}
        editMode="buffered"
        selectedPath="docs/demo/diagram.mmd"
        isActionFile
        viewMode="diff"
        hasChanges
        viewData={{ original_content: 'a', modified_content: 'seq' }}
      />,
    );
    expect(screen.getByTestId('editor')).toBeInTheDocument();
    expect(screen.getByTestId('editor').getAttribute('data-readonly')).toBe('false');
    expect(screen.queryByTestId('file-preview')).toBeNull();
  });

  it('markdown НЕ открывается в Preview по умолчанию (остаётся diff/source)', () => {
    render(
      <FileEditorPane
        {...base}
        selectedPath="README.md"
        viewMode="diff"
        hasChanges
        viewData={{ original_content: 'a', modified_content: 'b' }}
      />,
    );
    expect(screen.queryByTestId('file-preview')).toBeNull();
    expect(screen.getByTestId('diff-editor')).toBeInTheDocument();
  });

  it('не показывает таб Preview для файлов без поддержки preview', () => {
    render(<FileEditorPane {...base} selectedPath="App.java" dataSource={base.dataSource} />);
    expect(screen.queryByRole('radio', { name: /preview/i })).toBeNull();
  });

  it('не показывает таб Diff когда у файла нет изменений', () => {
    render(<FileEditorPane {...base} selectedPath="README.md" dataSource={base.dataSource} hasChanges={false} />);
    expect(screen.queryByRole('radio', { name: /^diff$/i })).toBeNull();
  });

  it('рендерит DiffViewer (не форму) когда forms=false, даже если isForm=true', () => {
    render(<FileEditorPane {...base} forms={false} viewData={{ ...base.viewData, isForm: true }} />);
    expect(screen.queryByTestId('form-artifact-editor')).toBeNull();
    expect(screen.getByTestId('editor')).toBeInTheDocument();
  });

  it('рендерит FormArtifactEditor когда forms=true и viewData.isForm=true', () => {
    render(
      <FileEditorPane
        {...base}
        forms
        viewData={{ ...base.viewData, isForm: true, content: '{"kind":"human-form","fields":[]}' }}
      />,
    );
    expect(screen.getByTestId('form-artifact-editor')).toBeInTheDocument();
    expect(screen.queryByTestId('editor')).toBeNull();
  });

  it('форма прокидывает editedContent/onEdit через тот же dirty-буфер', () => {
    const onEdit = vi.fn();
    render(
      <FileEditorPane
        {...base}
        forms
        viewData={{
          ...base.viewData,
          isForm: true,
          content: '{"kind":"human-form","fields":[]}',
        }}
        editedContent='{"kind":"human-form","fields":[{"id":"q1","value":"x"}]}'
        isDirty
        onEdit={onEdit}
      />,
    );
    const buffer = screen.getByTestId('form-buffer') as HTMLTextAreaElement;
    expect(buffer.value).toBe('{"kind":"human-form","fields":[{"id":"q1","value":"x"}]}');
    fireEvent.change(buffer, { target: { value: '{"kind":"human-form","fields":[]}' } });
    expect(onEdit).toHaveBeenCalledWith('{"kind":"human-form","fields":[]}');
  });

  it('Save-панель над формой ведёт себя как обычно (disabled без dirty)', () => {
    render(<FileEditorPane {...base} forms viewData={{ ...base.viewData, isForm: true }} />);
    expect(screen.getByRole('button', { name: /save/i })).toBeDisabled();
  });

  it('FF1: activeTab следует за viewMode при неизменном selectedPath', () => {
    const diffProps = {
      ...base,
      viewData: { ...base.viewData, original_content: 'old', modified_content: 'new' },
    };
    const { rerender } = render(<FileEditorPane {...diffProps} viewMode="file" />);
    expect(screen.getByTestId('editor')).toBeInTheDocument();
    rerender(<FileEditorPane {...diffProps} viewMode="diff" />);
    expect(screen.queryByTestId('editor')).toBeNull();
    expect(screen.getByTestId('diff-editor')).toBeInTheDocument();
  });

  it('FF1: ручной выбор Preview не сбрасывается на несвязанном ре-рендере с тем же selectedPath/viewMode', () => {
    const { rerender } = render(<FileEditorPane {...base} saveError="" />);
    const previewTab = screen.getByRole('radio', { name: /preview/i });
    fireEvent.click(previewTab);
    expect(screen.getByTestId('file-preview')).toBeInTheDocument();
    // Несвязанный ре-рендер: тот же selectedPath и viewMode, поменялось что-то постороннее (saving).
    rerender(<FileEditorPane {...base} saveError="" saving />);
    expect(screen.getByTestId('file-preview')).toBeInTheDocument();
  });

  it('FF1: viewMode="diff" стабильно — ручной выбор Preview не затирается при изменении canDiff (напр. поллинг changes)', () => {
    const diffProps = {
      ...base,
      selectedPath: 'README.md',
      viewMode: 'diff' as const,
      hasChanges: true,
      viewData: { ...base.viewData, original_content: 'old', modified_content: 'new' },
    };
    const { rerender } = render(<FileEditorPane {...diffProps} />);
    expect(screen.getByTestId('diff-editor')).toBeInTheDocument();

    const previewTab = screen.getByRole('radio', { name: /preview/i });
    fireEvent.click(previewTab);
    expect(screen.getByTestId('file-preview')).toBeInTheDocument();

    rerender(<FileEditorPane {...diffProps} hasChanges={false} />);
    rerender(<FileEditorPane {...diffProps} hasChanges />);
    expect(screen.getByTestId('file-preview')).toBeInTheDocument();
    expect(screen.queryByTestId('diff-editor')).toBeNull();
  });

  it('БАГ 1: Source-таб в readonly-режиме показывает modified_content, когда content отсутствует (файл открыт через openDiff)', () => {
    render(
      <FileEditorPane
        {...base}
        editMode="readonly"
        editedContent=""
        viewData={{
          patch: '',
          original_content: 'a',
          modified_content: 'hello MODIFIED',
          language: 'markdown',
        }}
      />,
    );
    expect(screen.getByTestId('editor')).toHaveValue('hello MODIFIED');
  });

  it('БАГ: Diff-таб показывает отредактированный буфер как modified (diff = base vs правки), а не серверный modified_content', () => {
    render(
      <FileEditorPane
        {...base}
        editMode="buffered"
        selectedPath="src/demo/Sample.java"
        viewMode="diff"
        hasChanges
        isDirty
        editedContent="return a * b + 2;"
        viewData={{
          patch: 'stale',
          original_content: 'return a * b;',
          modified_content: 'return a * b;',
        }}
      />,
    );
    const diff = screen.getByTestId('diff-editor');
    expect(diff.getAttribute('data-modified')).toBe('return a * b + 2;');
    expect(diff.getAttribute('data-original')).toBe('return a * b;');
  });

  it('Diff-таб в readonly показывает серверный modified_content (правок нет)', () => {
    render(
      <FileEditorPane
        {...base}
        editMode="readonly"
        selectedPath="src/demo/Sample.java"
        viewMode="diff"
        hasChanges
        isDirty={false}
        viewData={{ patch: 'p', original_content: 'old', modified_content: 'new' }}
      />,
    );
    const diff = screen.getByTestId('diff-editor');
    expect(diff.getAttribute('data-modified')).toBe('new');
    expect(diff.getAttribute('data-original')).toBe('old');
  });

  it('FF1: при реальном переходе viewMode на "diff" таб всё же следует за ним', () => {
    const diffProps = {
      ...base,
      selectedPath: 'README.md',
      hasChanges: true,
      viewData: { ...base.viewData, original_content: 'old', modified_content: 'new' },
    };
    const { rerender } = render(<FileEditorPane {...diffProps} viewMode="file" />);
    expect(screen.getByTestId('editor')).toBeInTheDocument();

    rerender(<FileEditorPane {...diffProps} viewMode="diff" />);
    expect(screen.getByTestId('diff-editor')).toBeInTheDocument();
    expect(screen.queryByTestId('editor')).toBeNull();
  });
});
