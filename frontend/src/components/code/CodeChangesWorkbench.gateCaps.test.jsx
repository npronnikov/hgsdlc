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
});
