import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import { CodeChangesWorkbench } from './CodeChangesWorkbench';
import type { DataSourceAdapter } from '../model/types';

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
  DiffEditor: () => <div data-testid="diff-editor" />,
}));

vi.mock('@shared/index', () => ({
  useThemeMode: () => ({ isDark: false }),
  configureMonacoThemes: () => {},
  getMonacoThemeName: () => 'vs',
}));

function makeDataSource(changes: Record<string, unknown>[]): DataSourceAdapter {
  return {
    fullTree: false,
    loadChanges: vi.fn().mockResolvedValue({
      changes,
      files_changed: changes.length,
      added: 0,
      removed: 0,
      diff_base: 'HEAD',
      truncated: false,
    }),
    loadTree: vi.fn().mockResolvedValue({ nodes: [] }),
    loadDiff: vi.fn().mockResolvedValue({ patch: '', original_content: 'a', modified_content: 'b' }),
    loadFile: vi.fn().mockResolvedValue({ content: 'hello', language: 'json' }),
  } as DataSourceAdapter;
}

describe('CodeChangesWorkbench editableTab (human_input Editable/Changes switcher)', () => {
  let ds: DataSourceAdapter;
  beforeEach(() => {
    ds = makeDataSource([
      { path: 'input/questionnaire.json', status: 'M', added: 1, removed: 0, binary: false },
      { path: 'src/other.java', status: 'M', added: 2, removed: 1, binary: false },
    ]);
  });

  it('human_input: Editable по умолчанию показывает только editable-файлы, Changes — только non-editable', async () => {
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

    // переключаемся на Changes → editable скрыт, остаются только прочие изменения
    fireEvent.click(screen.getByText(/^Changes/));
    expect(await screen.findByText('src/other.java')).toBeInTheDocument();
    await waitFor(() =>
      expect(screen.queryByText('input/questionnaire.json')).not.toBeInTheDocument(),
    );
  });

  it('editable становится дефолтом, даже если editablePaths подгрузились async (после mount)', async () => {
    const { rerender } = render(
      <CodeChangesWorkbench dataSource={ds} editableTab editablePaths={[]} />,
    );
    // Пока editablePaths пустые — табы Editable нет, показаны все изменения.
    expect(await screen.findByText('src/other.java')).toBeInTheDocument();

    // editablePaths подгрузились после монтирования.
    rerender(
      <CodeChangesWorkbench
        dataSource={ds}
        editableTab
        editablePaths={['input/questionnaire.json']}
      />,
    );
    // Теперь Editable должен стать активным по умолчанию: other скрыт.
    expect(await screen.findByText('input/questionnaire.json')).toBeInTheDocument();
    await waitFor(() => expect(screen.queryByText('src/other.java')).not.toBeInTheDocument());
  });

  it('не переопределяет ручной выбор Changes при повторных рендерах', async () => {
    const { rerender } = render(
      <CodeChangesWorkbench
        dataSource={ds}
        editableTab
        editablePaths={['input/questionnaire.json']}
      />,
    );
    await screen.findByText('input/questionnaire.json');
    // Пользователь вручную переключился на Changes.
    fireEvent.click(screen.getByText(/^Changes/));
    expect(await screen.findByText('src/other.java')).toBeInTheDocument();
    // Повторный рендер (напр. поллинг) не возвращает на Editable.
    rerender(
      <CodeChangesWorkbench
        dataSource={ds}
        editableTab
        editablePaths={['input/questionnaire.json']}
      />,
    );
    expect(await screen.findByText('src/other.java')).toBeInTheDocument();
  });

  it('без editableTab поведение не меняется (нет таба Editable)', async () => {
    const single = makeDataSource([{ path: 'a.js', status: 'M', added: 1, removed: 0, binary: false }]);
    render(<CodeChangesWorkbench dataSource={single} />);
    await screen.findByText('a.js');
    expect(screen.queryByText(/^Editable/)).not.toBeInTheDocument();
  });

  it('human_input с .hgsdlc-артефактом: Editable показывает только текущий gate artifact, Changes — sibling changes', async () => {
    const hgsdlcDs = makeDataSource([
      {
        path: '.hgsdlc/nodes/ai-clarifying-questions/attempt-1/questions.md',
        status: 'untracked',
        added: 114,
        removed: 0,
        binary: false,
      },
      {
        path: '.hgsdlc/nodes/human-answer-questions/attempt-1/questions.md',
        status: 'artifact',
        added: 0,
        removed: 0,
        binary: false,
        is_artifact: true,
      },
    ]);
    render(
      <CodeChangesWorkbench
        dataSource={hgsdlcDs}
        editableTab
        editablePaths={['.hgsdlc/nodes/human-answer-questions/attempt-1/questions.md']}
      />,
    );

    expect(
      await screen.findByText('.hgsdlc/nodes/human-answer-questions/attempt-1/questions.md'),
    ).toBeInTheDocument();
    expect(
      screen.queryByText('.hgsdlc/nodes/ai-clarifying-questions/attempt-1/questions.md'),
    ).not.toBeInTheDocument();

    fireEvent.click(screen.getByText(/^Changes/));
    expect(
      await screen.findByText('.hgsdlc/nodes/ai-clarifying-questions/attempt-1/questions.md'),
    ).toBeInTheDocument();
    await waitFor(() =>
      expect(
        screen.queryByText('.hgsdlc/nodes/human-answer-questions/attempt-1/questions.md'),
      ).not.toBeInTheDocument(),
    );
  });

  it('human_approval: Run tab shows run-scope artifacts separately from git changes', async () => {
    const runDs: DataSourceAdapter = {
      fullTree: false,
      loadChanges: vi.fn().mockResolvedValue({
        changes: [{ path: 'src/App.java', status: 'modified', added: 1, removed: 0, binary: false }],
        run_changes: [
          { path: '.hgsdlc/nodes/ai/attempt-1/report.md', status: 'present', is_run_scope: true },
        ],
        files_changed: 1,
        added: 1,
        removed: 0,
        diff_base: 'HEAD',
        truncated: false,
      }),
      loadTree: vi.fn().mockResolvedValue({ nodes: [] }),
      loadDiff: vi
        .fn()
        .mockResolvedValue({ patch: '', original_content: '', modified_content: '' }),
      loadFile: vi.fn().mockResolvedValue({ content: 'report', language: 'markdown' }),
    } as DataSourceAdapter;

    render(<CodeChangesWorkbench dataSource={runDs} runScopeTab />);

    expect(await screen.findByText('src/App.java')).toBeInTheDocument();
    expect(
      screen.queryByText('.hgsdlc/nodes/ai/attempt-1/report.md'),
    ).not.toBeInTheDocument();
    expect(screen.getByText('Run (1)')).toBeInTheDocument();

    fireEvent.click(screen.getByText('Run (1)'));
    expect(
      await screen.findByText('.hgsdlc/nodes/ai/attempt-1/report.md'),
    ).toBeInTheDocument();
    await waitFor(() => expect(screen.queryByText('src/App.java')).not.toBeInTheDocument());
  });

  it('human_approval: defaults to Run tab when only run-scope artifacts are present', async () => {
    const runDs: DataSourceAdapter = {
      fullTree: false,
      loadChanges: vi.fn().mockResolvedValue({
        changes: [],
        run_changes: [
          { path: '.hgsdlc/nodes/ai/attempt-1/report.md', status: 'present', is_run_scope: true },
        ],
        files_changed: 0,
        added: 0,
        removed: 0,
        diff_base: 'HEAD',
        truncated: false,
      }),
      loadTree: vi.fn().mockResolvedValue({ nodes: [] }),
      loadDiff: vi
        .fn()
        .mockResolvedValue({ patch: '', original_content: '', modified_content: '' }),
      loadFile: vi.fn().mockResolvedValue({ content: 'report', language: 'markdown' }),
    } as DataSourceAdapter;

    render(<CodeChangesWorkbench dataSource={runDs} runScopeTab defaultPanel="auto" />);

    expect(
      await screen.findByText('.hgsdlc/nodes/ai/attempt-1/report.md'),
    ).toBeInTheDocument();
    await waitFor(
      () =>
        expect(runDs.loadFile).toHaveBeenCalledWith('.hgsdlc/nodes/ai/attempt-1/report.md'),
      { timeout: 500 },
    );
    expect(screen.getByText('Changes (0)')).toBeInTheDocument();
  });

  it('human_approval: clicking a deleted run-scope entry shows an explicit deletion placeholder', async () => {
    const deletedPath = '.hgsdlc/nodes/ai/attempt-1/removed.md';
    const runDs: DataSourceAdapter = {
      fullTree: false,
      loadChanges: vi.fn().mockResolvedValue({
        changes: [],
        run_changes: [
          { path: deletedPath, status: 'deleted', is_run_scope: true },
        ],
        files_changed: 1,
        added: 0,
        removed: 0,
        diff_base: 'HEAD',
        truncated: false,
      }),
      loadDiff: vi.fn().mockResolvedValue({
        patch: '', original_content: '', modified_content: '', deleted: true,
      }),
      loadFile: vi.fn().mockResolvedValue({ content: '', deleted: true }),
    } as DataSourceAdapter;

    render(<CodeChangesWorkbench dataSource={runDs} runScopeTab defaultPanel="run" />);

    fireEvent.click(await screen.findByText(deletedPath));
    await waitFor(() => expect(runDs.loadDiff).toHaveBeenCalledWith(deletedPath));
    expect(await screen.findByText('This run file was deleted. Historical content is not available.'))
      .toBeInTheDocument();
  });

  it('human_approval: Changes counter ignores run-scope-only files', async () => {
    const runDs: DataSourceAdapter = {
      fullTree: false,
      loadChanges: vi.fn().mockResolvedValue({
        changes: [],
        run_changes: [
          { path: '.hgsdlc/nodes/ai/attempt-1/report.md', status: 'present', is_run_scope: true },
        ],
        files_changed: 1,
        added: 0,
        removed: 0,
        diff_base: 'HEAD',
        truncated: false,
      }),
      loadTree: vi.fn().mockResolvedValue({ nodes: [] }),
      loadDiff: vi
        .fn()
        .mockResolvedValue({ patch: '', original_content: '', modified_content: '' }),
      loadFile: vi.fn().mockResolvedValue({ content: 'report', language: 'markdown' }),
    } as DataSourceAdapter;

    render(<CodeChangesWorkbench dataSource={runDs} runScopeTab defaultPanel="auto" />);

    expect(
      await screen.findByText('.hgsdlc/nodes/ai/attempt-1/report.md'),
    ).toBeInTheDocument();
    expect(screen.getByText('Changes (0)')).toBeInTheDocument();
    expect(screen.getByText('Run (1)')).toBeInTheDocument();
  });

  it('human_approval: keeps Changes as default when both git changes and run artifacts are present', async () => {
    const runDs: DataSourceAdapter = {
      fullTree: false,
      loadChanges: vi.fn().mockResolvedValue({
        changes: [{ path: 'src/App.java', status: 'modified', added: 1, removed: 0, binary: false }],
        run_changes: [
          { path: '.hgsdlc/nodes/ai/attempt-1/report.md', status: 'present', is_run_scope: true },
        ],
        files_changed: 2,
        added: 1,
        removed: 0,
        diff_base: 'HEAD',
        truncated: false,
      }),
      loadTree: vi.fn().mockResolvedValue({ nodes: [] }),
      loadDiff: vi
        .fn()
        .mockResolvedValue({ patch: '', original_content: '', modified_content: '' }),
      loadFile: vi.fn().mockResolvedValue({ content: 'report', language: 'markdown' }),
    } as DataSourceAdapter;

    render(<CodeChangesWorkbench dataSource={runDs} runScopeTab defaultPanel="auto" />);

    expect(await screen.findByText('src/App.java')).toBeInTheDocument();
    expect(screen.getByText('Changes (1)')).toBeInTheDocument();
    expect(screen.getByText('Run (1)')).toBeInTheDocument();
    expect(
      screen.queryByText('.hgsdlc/nodes/ai/attempt-1/report.md'),
    ).not.toBeInTheDocument();
  });

  it('human_approval: can autofocus a run-scope produced artifact', async () => {
    const runDs: DataSourceAdapter = {
      fullTree: false,
      loadChanges: vi.fn().mockResolvedValue({
        changes: [],
        run_changes: [
          { path: '.hgsdlc/nodes/ai/attempt-1/report.md', status: 'present', is_run_scope: true },
        ],
        files_changed: 0,
        added: 0,
        removed: 0,
        diff_base: 'HEAD',
        truncated: false,
      }),
      loadTree: vi.fn().mockResolvedValue({ nodes: [] }),
      loadDiff: vi
        .fn()
        .mockResolvedValue({ patch: '', original_content: '', modified_content: '' }),
      loadFile: vi.fn().mockResolvedValue({ content: 'report', language: 'markdown' }),
    } as DataSourceAdapter;

    render(
      <CodeChangesWorkbench
        dataSource={runDs}
        runScopeTab
        defaultPanel="auto"
        focusPath=".hgsdlc/nodes/ai/attempt-1/report.md"
        resolveChangeOpenMode={({ change }) =>
          change && (change as { is_run_scope?: boolean }).is_run_scope ? 'file' : 'diff'
        }
      />,
    );

    await waitFor(() =>
      expect(runDs.loadFile).toHaveBeenCalledWith('.hgsdlc/nodes/ai/attempt-1/report.md'),
    );
    expect(runDs.loadDiff).not.toHaveBeenCalledWith('.hgsdlc/nodes/ai/attempt-1/report.md');
  });
});
