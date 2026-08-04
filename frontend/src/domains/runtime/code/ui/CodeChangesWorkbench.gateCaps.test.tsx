import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, waitFor, fireEvent } from '@testing-library/react';
import { CodeChangesWorkbench } from './CodeChangesWorkbench';
import type { DataSourceAdapter } from '../model/types';

// Мок DiffEditor "отражает" полученные onMount/options пропы в data-атрибуты, чтобы тест мог
// поймать регресс, при котором decorations/onContextMenu не доходят до diff-режима DiffViewer.
// Мок НЕ реализует реальный Monaco getModifiedEditor()/deltaDecorations — настоящая отрисовка
// glyph'ов верифицируется в браузере, см. отчёт p4-diff-decorations-fix-report.md.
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
  DiffEditor: ({
    onMount,
    options,
  }: {
    onMount?: (editor: {
      getModifiedEditor: () => {
        getModel: () => null;
        getSelection: () => null;
        deltaDecorations: (_old: unknown[], decos: unknown[]) => unknown[];
      };
    }) => void;
    options?: { glyphMargin?: boolean };
  }) => {
    const hasGlyphMargin = !!options?.glyphMargin;
    if (onMount) {
      // Мок-инстанс диффа: getModifiedEditor() отдаёт минимальный фейковый редактор, чтобы
      // производственный код мог применить декорации без падения (guard'ится наличием методов).
      onMount({
        getModifiedEditor: () => ({
          getModel: () => null,
          getSelection: () => null,
          deltaDecorations: (_old, decos) => decos,
        }),
      });
    }
    return <div data-testid="diff-editor" data-has-decorations={String(hasGlyphMargin)} />;
  },
}));

vi.mock('@shared/index', () => ({
  useThemeMode: () => ({ isDark: false }),
  configureMonacoThemes: () => {},
  getMonacoThemeName: () => 'vs',
}));

function makeDataSource(): DataSourceAdapter {
  return {
    fullTree: false,
    loadChanges: vi.fn().mockResolvedValue({
      changes: [
        { path: 'docs/spec.md', status: 'modified', added: 1, removed: 0, binary: false },
        { path: 'src/other.js', status: 'modified', added: 2, removed: 1, binary: false },
      ],
      files_changed: 2,
      added: 3,
      removed: 1,
      diff_base: 'HEAD',
      truncated: false,
    }),
    loadTree: vi.fn().mockResolvedValue({ nodes: [] }),
    loadDiff: vi.fn().mockResolvedValue({ patch: '', original_content: 'a', modified_content: 'b' }),
    loadFile: vi.fn().mockResolvedValue({ content: 'hello', language: 'markdown' }),
  } as DataSourceAdapter;
}

describe('CodeChangesWorkbench gate capabilities', () => {
  let ds: DataSourceAdapter;
  beforeEach(() => {
    ds = makeDataSource();
  });

  it('filterPaths ограничивает список только editable-путями', async () => {
    render(
      <CodeChangesWorkbench dataSource={ds} editMode="buffered" filterPaths={['docs/spec.md']} />,
    );
    expect(await screen.findByText('docs/spec.md')).toBeInTheDocument();
    expect(screen.queryByText('src/other.js')).not.toBeInTheDocument();
  });

  it('без filterPaths показывает все файлы (обратная совместимость вкладки Code)', async () => {
    render(<CodeChangesWorkbench dataSource={ds} />);
    expect(await screen.findByText('docs/spec.md')).toBeInTheDocument();
    expect(await screen.findByText('src/other.js')).toBeInTheDocument();
  });

  it('по умолчанию editPolicy=all: buffered-редактор остаётся редактируемым без editable-ограничений', async () => {
    render(<CodeChangesWorkbench dataSource={ds} editMode="buffered" />);
    fireEvent.click(await screen.findByText('src/other.js'));
    fireEvent.click(await screen.findByRole('radio', { name: /^source$/i }));
    await waitFor(() =>
      expect(screen.getByTestId('editor').getAttribute('data-readonly')).toBe('false'),
    );
  });

  it('editablePaths: объявленный артефакт редактируем, а не-объявленный файл read-only', async () => {
    render(
      <CodeChangesWorkbench
        dataSource={ds}
        editMode="buffered"
        editPolicy="editable-only"
        editablePaths={['docs/spec.md']}
        actionPaths={['docs/spec.md']}
      />,
    );
    // action-файл из editablePaths открывается в Source и редактируем
    fireEvent.click(await screen.findByText('docs/spec.md'));
    await waitFor(() =>
      expect(screen.getByTestId('editor').getAttribute('data-readonly')).toBe('false'),
    );

    // файл вне editablePaths — read-only (для ознакомления)
    fireEvent.click(await screen.findByText('src/other.js'));
    fireEvent.click(await screen.findByRole('radio', { name: /^source$/i }));
    await waitFor(() =>
      expect(screen.getByTestId('editor').getAttribute('data-readonly')).toBe('true'),
    );
  });

  it('editablePaths: optional editable visual artifact тоже открывается сразу в редактируемом Source', async () => {
    vi.mocked(ds.loadChanges).mockResolvedValueOnce({
      changes: [
        {
          path: 'docs/demo/diagram.mmd',
          status: 'artifact',
          added: 0,
          removed: 0,
          binary: false,
          is_artifact: true,
        },
      ],
      files_changed: 1,
      added: 0,
      removed: 0,
      diff_base: 'HEAD',
      truncated: false,
    });
    vi.mocked(ds.loadFile).mockResolvedValueOnce({ content: 'sequenceDiagram\n', language: 'plaintext' });

    render(
      <CodeChangesWorkbench
        dataSource={ds}
        editMode="buffered"
        editPolicy="editable-only"
        editableTab
        editablePaths={['docs/demo/diagram.mmd']}
        actionPaths={[]}
        resolveChangeOpenMode={({ panel }) => (panel === 'editable' ? 'file' : 'diff')}
      />,
    );

    fireEvent.click(await screen.findByText('docs/demo/diagram.mmd'));

    await waitFor(() => expect(ds.loadFile).toHaveBeenCalledWith('docs/demo/diagram.mmd'));
    expect(screen.getByTestId('editor').getAttribute('data-readonly')).toBe('false');
    expect(screen.queryByTestId('file-preview')).toBeNull();
  });

  it('editPolicy=none делает approval/source read-only даже в buffered-режиме', async () => {
    render(
      <CodeChangesWorkbench dataSource={ds} editMode="buffered" editPolicy="none" />,
    );

    fireEvent.click(await screen.findByText('docs/spec.md'));
    fireEvent.click(await screen.findByRole('radio', { name: /^source$/i }));
    await waitFor(() =>
      expect(screen.getByTestId('editor').getAttribute('data-readonly')).toBe('true'),
    );
  });

  it('viewedTracking: onViewedChange зовётся при выборе файла', async () => {
    const onViewedChange = vi.fn();
    render(
      <CodeChangesWorkbench
        dataSource={ds}
        editMode="buffered"
        filterPaths={['docs/spec.md']}
        viewedTracking
        onViewedChange={onViewedChange}
      />,
    );
    fireEvent.click(await screen.findByText('docs/spec.md'));
    await waitFor(() => expect(onViewedChange).toHaveBeenCalled());
    const lastCall = onViewedChange.mock.calls.at(-1);
    expect(lastCall).toBeDefined();
    const [viewedPaths, total] = lastCall!;
    expect(viewedPaths).toContain('docs/spec.md');
    expect(total).toBe(1);
  });

  it('onSelectPath уведомляет наружу о выбранном файле', async () => {
    const onSelectPath = vi.fn();
    render(
      <CodeChangesWorkbench dataSource={ds} editMode="buffered" onSelectPath={onSelectPath} />,
    );
    fireEvent.click(await screen.findByText('docs/spec.md'));
    await waitFor(() => expect(onSelectPath).toHaveBeenCalledWith('docs/spec.md'));
  });

  it('decorations/contextMenu/forms прокидываются в FileEditorPane', async () => {
    const decorations = [{ startLineNumber: 1, message: 'rework' }];
    const contextMenu = vi.fn();
    render(
      <CodeChangesWorkbench
        dataSource={ds}
        editMode="buffered"
        decorations={decorations}
        contextMenu={contextMenu}
        forms
      />,
    );
    fireEvent.click(await screen.findByText('docs/spec.md'));
    expect(await screen.findByTestId('diff-editor')).toBeInTheDocument();
  });

  it('decorations/onContextMenu доходят до diff-режима DiffViewer (регресс: было только в file-режиме)', async () => {
    const decorations = [{ startLineNumber: 2, message: 'rework' }];
    const contextMenu = vi.fn();
    render(
      <CodeChangesWorkbench
        dataSource={ds}
        editMode="buffered"
        decorations={decorations}
        contextMenu={contextMenu}
      />,
    );
    fireEvent.click(await screen.findByText('docs/spec.md'));
    const diffEditor = await screen.findByTestId('diff-editor');
    expect(diffEditor.getAttribute('data-has-decorations')).toBe('true');
    fireEvent.contextMenu(diffEditor.parentElement!);
    const reworkButton = await screen.findByRole('button', { name: /request rework/i });
    fireEvent.click(reworkButton);
    expect(contextMenu).toHaveBeenCalled();
  });

  it('focusPath: авто-открывает файл на загрузке и засчитывает его просмотренным (viewedTracking)', async () => {
    const onViewedChange = vi.fn();
    render(
      <CodeChangesWorkbench
        dataSource={ds}
        editMode="buffered"
        viewedTracking
        onViewedChange={onViewedChange}
        focusPath="docs/spec.md"
      />,
    );
    await waitFor(() => expect(ds.loadDiff).toHaveBeenCalledWith('docs/spec.md'));
    await waitFor(() => {
      expect(onViewedChange).toHaveBeenCalled();
      const lastCall = onViewedChange.mock.calls.at(-1);
      expect(lastCall).toBeDefined();
      const [viewedPaths] = lastCall!;
      expect(viewedPaths).toContain('docs/spec.md');
    });
  });

  it('focusPath: повторная загрузка changes (refreshKey) не перевыбирает файл поверх ручного выбора', async () => {
    const { rerender } = render(
      <CodeChangesWorkbench
        dataSource={ds}
        editMode="buffered"
        focusPath="docs/spec.md"
        refreshKey={0}
      />,
    );
    await waitFor(() => expect(ds.loadDiff).toHaveBeenCalledWith('docs/spec.md'));
    fireEvent.click(await screen.findByText('src/other.js'));
    await waitFor(() => expect(ds.loadDiff).toHaveBeenCalledWith('src/other.js'));
    vi.mocked(ds.loadDiff).mockClear();
    rerender(
      <CodeChangesWorkbench
        dataSource={ds}
        editMode="buffered"
        focusPath="docs/spec.md"
        refreshKey={1}
      />,
    );
    await waitFor(() => expect(ds.loadDiff).toHaveBeenCalledWith('src/other.js'));
    expect(ds.loadDiff).not.toHaveBeenCalledWith('docs/spec.md');
  });

  it('без focusPath (default undefined) поведение не меняется — ничего не открывается сама собой', async () => {
    render(<CodeChangesWorkbench dataSource={ds} />);
    await screen.findByText('docs/spec.md');
    expect(ds.loadDiff).not.toHaveBeenCalled();
    expect(ds.loadFile).not.toHaveBeenCalled();
  });

  it('human gates: untracked change opens Source, while modified keeps Diff', async () => {
    vi.mocked(ds.loadChanges).mockResolvedValueOnce({
      changes: [
        { path: 'docs/new-spec.md', status: 'untracked', added: 12, removed: 0, binary: false },
        { path: 'src/other.js', status: 'modified', added: 2, removed: 1, binary: false },
      ],
      files_changed: 2,
      added: 14,
      removed: 1,
      diff_base: 'HEAD',
      truncated: false,
    });
    render(
      <CodeChangesWorkbench
        dataSource={ds}
        editMode="buffered"
        resolveChangeOpenMode={({ change, panel }) => {
          if (panel === 'editable') return 'file';
          return change?.status === 'modified' ? 'diff' : 'file';
        }}
      />,
    );

    fireEvent.click(await screen.findByText('docs/new-spec.md'));
    await waitFor(() => expect(ds.loadFile).toHaveBeenCalledWith('docs/new-spec.md'));
    expect(ds.loadDiff).not.toHaveBeenCalledWith('docs/new-spec.md');

    fireEvent.click(await screen.findByText('src/other.js'));
    await waitFor(() => expect(ds.loadDiff).toHaveBeenCalledWith('src/other.js'));
  });

  it('human_input: Editable section opens Source immediately even for modified editable file', async () => {
    render(
      <CodeChangesWorkbench
        dataSource={ds}
        editMode="buffered"
        editableTab
        editablePaths={['docs/spec.md']}
        resolveChangeOpenMode={({ panel, change }) => {
          if (panel === 'editable') return 'file';
          return change?.status === 'modified' ? 'diff' : 'file';
        }}
      />,
    );

    fireEvent.click(await screen.findByText('docs/spec.md'));
    await waitFor(() => expect(ds.loadFile).toHaveBeenCalledWith('docs/spec.md'));
    expect(ds.loadDiff).not.toHaveBeenCalledWith('docs/spec.md');
  });
});
