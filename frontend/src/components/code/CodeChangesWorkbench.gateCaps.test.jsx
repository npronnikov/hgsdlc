import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, waitFor, fireEvent } from '@testing-library/react';
import CodeChangesWorkbench from './CodeChangesWorkbench.jsx';

vi.mock('@monaco-editor/react', () => ({
  __esModule: true,
  default: ({ value, onChange, options }) => (
    <textarea data-testid="editor" data-readonly={String(!!options?.readOnly)}
      value={value ?? ''} onChange={(e) => onChange && onChange(e.target.value)} />
  ),
  DiffEditor: () => <div data-testid="diff-editor" />,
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
    const decorations = [{ path: 'docs/spec.md', line: 1, message: 'rework' }];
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
});
