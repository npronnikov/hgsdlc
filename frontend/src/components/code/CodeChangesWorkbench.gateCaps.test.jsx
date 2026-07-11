import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, waitFor, fireEvent } from '@testing-library/react';
import CodeChangesWorkbench from './CodeChangesWorkbench.jsx';

// Мок DiffEditor "отражает" полученные onMount/options пропы в data-атрибуты, чтобы тест мог
// поймать регресс, при котором decorations/onContextMenu не доходят до diff-режима DiffViewer
// (см. CodeChangesWorkbench.gateCaps.test.jsx: "decorations/onContextMenu доходят до diff-режима").
// Мок НЕ реализует реальный Monaco getModifiedEditor()/deltaDecorations — настоящая отрисовка
// glyph'ов верифицируется в браузере, см. отчёт p4-diff-decorations-fix-report.md.
vi.mock('@monaco-editor/react', () => ({
  __esModule: true,
  default: ({ value, onChange, options }) => (
    <textarea data-testid="editor" data-readonly={String(!!options?.readOnly)}
      value={value ?? ''} onChange={(e) => onChange && onChange(e.target.value)} />
  ),
  DiffEditor: ({ onMount, options }) => {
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
    return (
      <div
        data-testid="diff-editor"
        data-has-decorations={String(hasGlyphMargin)}
      />
    );
  },
}));
vi.mock('../../theme/ThemeContext.jsx', () => ({ useThemeMode: () => ({ isDark: false }) }));
vi.mock('../../utils/monacoTheme.js', () => ({ configureMonacoThemes: () => {}, getMonacoThemeName: () => 'vs' }));

function makeDataSource() {
  return {
    fullTree: false,
    loadChanges: vi.fn().mockResolvedValue({
      changes: [
        { path: 'docs/spec.md', status: 'modified', added: 1, removed: 0, binary: false },
        { path: 'src/other.js', status: 'modified', added: 2, removed: 1, binary: false },
      ],
      files_changed: 2, added: 3, removed: 1, diff_base: 'HEAD', truncated: false,
    }),
    loadTree: vi.fn().mockResolvedValue({ nodes: [] }),
    loadDiff: vi.fn().mockResolvedValue({ patch: '', original_content: 'a', modified_content: 'b' }),
    loadFile: vi.fn().mockResolvedValue({ content: 'hello', language: 'markdown' }),
  };
}

describe('CodeChangesWorkbench gate capabilities', () => {
  let ds;
  beforeEach(() => { ds = makeDataSource(); });

  it('filterPaths ограничивает список только editable-путями', async () => {
    render(<CodeChangesWorkbench dataSource={ds} editMode="buffered" filterPaths={['docs/spec.md']} />);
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
    await waitFor(() => expect(screen.getByTestId('editor').getAttribute('data-readonly')).toBe('false'));
  });

  it('editablePaths: объявленный артефакт редактируем, а не-объявленный файл read-only', async () => {
    render(
      <CodeChangesWorkbench
        dataSource={ds}
        editMode="buffered"
        editPolicy="editable-only"
        editablePaths={['docs/spec.md']}
        actionPaths={['docs/spec.md']}
      />
    );
    // action-файл из editablePaths открывается в Source и редактируем
    fireEvent.click(await screen.findByText('docs/spec.md'));
    await waitFor(() => expect(screen.getByTestId('editor').getAttribute('data-readonly')).toBe('false'));

    // файл вне editablePaths — read-only (для ознакомления)
    fireEvent.click(await screen.findByText('src/other.js'));
    fireEvent.click(await screen.findByRole('radio', { name: /^source$/i }));
    await waitFor(() => expect(screen.getByTestId('editor').getAttribute('data-readonly')).toBe('true'));
  });

  it('editablePaths: optional editable visual artifact тоже открывается сразу в редактируемом Source', async () => {
    ds.loadChanges.mockResolvedValueOnce({
      changes: [
        { path: 'docs/demo/diagram.mmd', status: 'artifact', added: 0, removed: 0, binary: false, is_artifact: true },
      ],
      files_changed: 1, added: 0, removed: 0, diff_base: 'HEAD', truncated: false,
    });
    ds.loadFile.mockResolvedValueOnce({ content: 'sequenceDiagram\n', language: 'plaintext' });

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
      <CodeChangesWorkbench
        dataSource={ds}
        editMode="buffered"
        editPolicy="none"
      />
    );

    fireEvent.click(await screen.findByText('docs/spec.md'));
    fireEvent.click(await screen.findByRole('radio', { name: /^source$/i }));
    await waitFor(() => expect(screen.getByTestId('editor').getAttribute('data-readonly')).toBe('true'));
  });

  it('viewedTracking: onViewedChange зовётся при выборе файла', async () => {
    const onViewedChange = vi.fn();
    render(
      <CodeChangesWorkbench dataSource={ds} editMode="buffered" filterPaths={['docs/spec.md']}
        viewedTracking onViewedChange={onViewedChange} />,
    );
    fireEvent.click(await screen.findByText('docs/spec.md'));
    await waitFor(() => expect(onViewedChange).toHaveBeenCalled());
    const [viewedPaths, total] = onViewedChange.mock.calls.at(-1);
    expect(viewedPaths).toContain('docs/spec.md');
    expect(total).toBe(1);
  });

  it('onSelectPath уведомляет наружу о выбранном файле', async () => {
    const onSelectPath = vi.fn();
    render(<CodeChangesWorkbench dataSource={ds} editMode="buffered" onSelectPath={onSelectPath} />);
    fireEvent.click(await screen.findByText('docs/spec.md'));
    await waitFor(() => expect(onSelectPath).toHaveBeenCalledWith('docs/spec.md'));
  });

  it('decorations/contextMenu/forms прокидываются в FileEditorPane', async () => {
    // Реальная форма decorations (см. HumanGatePanel.reworkDecorations и DiffViewer.applyDecorations):
    // { startLineNumber, message } — без path/line, DiffViewer сам фильтрует декорации по активному файлу.
    const decorations = [{ startLineNumber: 1, message: 'rework' }];
    const contextMenu = vi.fn();
    render(
      <CodeChangesWorkbench
        dataSource={ds} editMode="buffered" decorations={decorations} contextMenu={contextMenu} forms
      />,
    );
    // Просто убеждаемся, что рендер не падает с новыми пропами и файл открывается штатно.
    fireEvent.click(await screen.findByText('docs/spec.md'));
    expect(await screen.findByTestId('diff-editor')).toBeInTheDocument();
  });

  it('decorations/onContextMenu доходят до diff-режима DiffViewer (регресс: было только в file-режиме)', async () => {
    // Task 5 fix: гейт открывает файлы через openDiff → viewMode='diff' → дефолтная вкладка Diff.
    // Мокаем DiffEditor так, чтобы он "отражал" полученные пропы в data-атрибуты — тест ловит
    // регресс, при котором decorations/onContextMenu не прокидывались в mode="diff" ветку.
    const decorations = [{ startLineNumber: 2, message: 'rework' }];
    const contextMenu = vi.fn();
    render(
      <CodeChangesWorkbench
        dataSource={ds} editMode="buffered" decorations={decorations} contextMenu={contextMenu}
      />,
    );
    // Клик по файлу со статусом изменения → openDiff → viewMode='diff' → дефолтная вкладка Diff.
    fireEvent.click(await screen.findByText('docs/spec.md'));
    const diffEditor = await screen.findByTestId('diff-editor');
    // glyphMargin:true в опциях DiffEditor — прокси того, что decorations реально долетели до
    // diff-режима (DiffViewer включает glyphMargin только когда есть gate-возможности).
    expect(diffEditor.getAttribute('data-has-decorations')).toBe('true');
    // Правый клик на diff-обёртке должен открыть попап "Request Rework" (реальный обработчик
    // FileEditorPane, а не просто наличие пропа) — доказывает, что right-click действительно
    // доходит до UI гейта на diff-вкладке. contextMenu(гейта) вызывается только по клику на кнопку
    // в попапе, поэтому здесь проверяем появление самого попапа.
    fireEvent.contextMenu(diffEditor.parentElement);
    const reworkButton = await screen.findByRole('button', { name: /request rework/i });
    fireEvent.click(reworkButton);
    expect(contextMenu).toHaveBeenCalled();
  });

  it('focusPath: авто-открывает файл на загрузке и засчитывает его просмотренным (viewedTracking)', async () => {
    const onViewedChange = vi.fn();
    render(
      <CodeChangesWorkbench
        dataSource={ds} editMode="buffered" viewedTracking onViewedChange={onViewedChange}
        focusPath="docs/spec.md"
      />,
    );
    // Без единого клика workbench уже загрузил дифф для focusPath.
    await waitFor(() => expect(ds.loadDiff).toHaveBeenCalledWith('docs/spec.md'));
    // onViewedChange вызывается и на маунте (с пустым списком, до авто-открытия), и повторно
    // после того, как auto-focus пометит focusPath просмотренным — ждём именно конечное
    // состояние по СОДЕРЖИМОМУ последнего вызова, а не просто «был вызван хоть раз» (иначе
    // ассерт может поймать промежуточный пустой вызов и упасть в гонке).
    await waitFor(() => {
      expect(onViewedChange).toHaveBeenCalled();
      const [viewedPaths] = onViewedChange.mock.calls.at(-1);
      expect(viewedPaths).toContain('docs/spec.md');
    });
  });

  it('focusPath: повторная загрузка changes (refreshKey) не перевыбирает файл поверх ручного выбора', async () => {
    const { rerender } = render(
      <CodeChangesWorkbench dataSource={ds} editMode="buffered" focusPath="docs/spec.md" refreshKey={0} />,
    );
    // Авто-фокус срабатывает один раз на первичной загрузке.
    await waitFor(() => expect(ds.loadDiff).toHaveBeenCalledWith('docs/spec.md'));
    // Пользователь затем сам выбирает другой файл.
    fireEvent.click(await screen.findByText('src/other.js'));
    await waitFor(() => expect(ds.loadDiff).toHaveBeenCalledWith('src/other.js'));
    ds.loadDiff.mockClear();
    // Гейт бампает refreshKey (например, после ручного Pull Diff) — changes перезагружаются,
    // но ручной выбор пользователя не должен быть перетёрт обратно на focusPath.
    rerender(<CodeChangesWorkbench dataSource={ds} editMode="buffered" focusPath="docs/spec.md" refreshKey={1} />);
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
    ds.loadChanges.mockResolvedValueOnce({
      changes: [
        { path: 'docs/new-spec.md', status: 'untracked', added: 12, removed: 0, binary: false },
        { path: 'src/other.js', status: 'modified', added: 2, removed: 1, binary: false },
      ],
      files_changed: 2, added: 14, removed: 1, diff_base: 'HEAD', truncated: false,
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
