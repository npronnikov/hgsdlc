import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent, waitFor } from '@testing-library/react';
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

function makeDataSource(changes) {
  return {
    fullTree: false,
    loadChanges: vi.fn().mockResolvedValue({
      changes,
      files_changed: changes.length, added: 0, removed: 0, diff_base: 'HEAD', truncated: false,
    }),
    loadTree: vi.fn().mockResolvedValue({ nodes: [] }),
    loadDiff: vi.fn().mockResolvedValue({ patch: '', original_content: 'a', modified_content: 'b' }),
    loadFile: vi.fn().mockResolvedValue({ content: 'hello', language: 'json' }),
  };
}

describe('CodeChangesWorkbench editableTab (human_input Editable/Changes switcher)', () => {
  let ds;
  beforeEach(() => {
    ds = makeDataSource([
      { path: 'input/questionnaire.json', status: 'M', added: 1, removed: 0, binary: false },
      { path: 'src/other.java', status: 'M', added: 2, removed: 1, binary: false },
    ]);
  });

  it('human_input: Editable по умолчанию показывает только editable-файлы, Changes — все', async () => {
    render(
      <CodeChangesWorkbench
        dataSource={ds}
        editableTab
        editablePaths={['input/questionnaire.json']}
      />,
    );
    // Editable активна по умолчанию: виден questionnaire, не виден other.
    expect(await screen.findByText('input/questionnaire.json')).toBeInTheDocument();
    expect(screen.queryByText('src/other.java')).not.toBeInTheDocument();

    // переключаемся на Changes → видны оба
    fireEvent.click(screen.getByText(/^Changes/));
    expect(await screen.findByText('src/other.java')).toBeInTheDocument();
    expect(await screen.findByText('input/questionnaire.json')).toBeInTheDocument();
  });

  it('editable становится дефолтом, даже если editablePaths подгрузились async (после mount)', async () => {
    const { rerender } = render(
      <CodeChangesWorkbench dataSource={ds} editableTab editablePaths={[]} />,
    );
    // Пока editablePaths пустые — таба Editable нет, показаны все изменения.
    expect(await screen.findByText('src/other.java')).toBeInTheDocument();

    // editablePaths подгрузились после монтирования.
    rerender(
      <CodeChangesWorkbench dataSource={ds} editableTab editablePaths={['input/questionnaire.json']} />,
    );
    // Теперь Editable должен стать активным по умолчанию: other скрыт.
    expect(await screen.findByText('input/questionnaire.json')).toBeInTheDocument();
    await waitFor(() => expect(screen.queryByText('src/other.java')).not.toBeInTheDocument());
  });

  it('не переопределяет ручной выбор Changes при повторных рендерах', async () => {
    const { rerender } = render(
      <CodeChangesWorkbench dataSource={ds} editableTab editablePaths={['input/questionnaire.json']} />,
    );
    await screen.findByText('input/questionnaire.json');
    // Пользователь вручную переключился на Changes.
    fireEvent.click(screen.getByText(/^Changes/));
    expect(await screen.findByText('src/other.java')).toBeInTheDocument();
    // Повторный рендер (напр. поллинг) не возвращает на Editable.
    rerender(
      <CodeChangesWorkbench dataSource={ds} editableTab editablePaths={['input/questionnaire.json']} />,
    );
    expect(await screen.findByText('src/other.java')).toBeInTheDocument();
  });

  it('без editableTab поведение не меняется (нет таба Editable)', async () => {
    const single = makeDataSource([{ path: 'a.js', status: 'M', added: 1, removed: 0, binary: false }]);
    render(<CodeChangesWorkbench dataSource={single} />);
    await screen.findByText('a.js');
    expect(screen.queryByText(/^Editable/)).not.toBeInTheDocument();
  });
});
