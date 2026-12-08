import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent } from '@testing-library/react';
import '@testing-library/jest-dom/vitest';
import { useState } from 'react';
import { SkillContentEditor } from './SkillContentEditor';
import { SubagentContentEditor } from './SubagentContentEditor';

// Поведенческий мок @monaco-editor/react, faithfully зеркалящий управление моделями в реальной
// библиотеке (v4.7.0):
//  • path → один Monaco-model на URI. getOrCreateModel: существующую модель переиспользует КАК
//    ЕСТЬ (не перезаписывая контент/undo), отсутствующую создаёт со значением value;
//  • смену value (controlled prop) применяет как executeEdits+pushUndoStop — записывает undo-запись,
//    но НЕ зовёт onChange (внутренний guard);
//  • без path — одну общую in-memory модель с единым undo-stack (это и есть источник P1-бага:
//    переключение файла пишется в общий undo, и Cmd/Ctrl+Z восстанавливает текст соседнего файла).
// Модели живут в module-level Map (как глобальный реестр моделей monaco) и сбрасываются в beforeEach.
const monacoState = vi.hoisted(() => ({
  models: new Map<string, { value: string; undo: string[] }>(),
}));

// Локальный monaco-бандл в jsdom не грузим: гейт обёрток открывается сразу
vi.mock('@shared/lib/monacoBootstrap', () => ({
  ensureMonaco: () => Promise.resolve({}),
  isMonacoReady: () => true,
}));
vi.mock('@monaco-editor/react', () => {
  const models = monacoState.models;
  function MockEditor(props: {
    path?: string;
    value?: string;
    onChange?: (v: string) => void;
    options?: { readOnly?: boolean };
  }) {
    const { path, value, onChange, options } = props;
    const key = path ?? '__shared_model__';
    if (!models.has(key)) models.set(key, { value: value ?? '', undo: [] });
    const model = models.get(key)!;
    // controlled value → executeEdits+pushUndoStop: undo-запись пишется, onChange молчит.
    if (value !== undefined && value !== model.value) {
      model.undo.push(model.value);
      model.value = value;
    }
    const handleInput = (event: { target: { value: string } }): void => {
      const next = event.target.value;
      const m = models.get(key)!;
      if (next !== m.value) {
        m.undo.push(m.value);
        m.value = next;
      }
      onChange?.(next);
    };
    const handleKeyDown = (event: {
      ctrlKey?: boolean;
      metaKey?: boolean;
      key: string;
    }): void => {
      const isUndo = (event.ctrlKey || event.metaKey) && (event.key === 'z' || event.key === 'Z');
      if (!isUndo) return;
      const m = models.get(key)!;
      if (m.undo.length > 0) {
        const prev = m.undo.pop()!;
        m.value = prev;
        onChange?.(prev);
      }
    };
    return (
      <textarea
        data-testid="monaco-editor"
        data-model-key={key}
        value={model.value}
        onChange={handleInput}
        onKeyDown={handleKeyDown}
        readOnly={!!options?.readOnly}
      />
    );
  }
  return { __esModule: true, default: MockEditor };
});

vi.mock('@shared/index', async () => ({
  MarkdownTable: (await import('@shared/ui/MarkdownTable')).MarkdownTable,
  useThemeMode: (): { isDark: boolean } => ({ isDark: false }),
  configureMonacoThemes: (): void => {},
  getMonacoThemeName: (): string => 'vs',
}));

// Минимальная реплика контракта useSkillFileTree: editorValue = контент выбранного файла,
// onEditorValueChange сохраняет правки в выбранный файл, переключение файла подставляет его контент.
function Harness({ files: initial }: { files: Record<string, string> }): JSX.Element {
  const [files, setFiles] = useState<Record<string, string>>(initial);
  const [selected, setSelected] = useState<string>(Object.keys(initial)[0] ?? '');
  return (
    <>
      <SkillContentEditor
        isEditing
        editorValue={files[selected] ?? ''}
        selectedFilePath={selected}
        onEditorValueChange={(v) => setFiles((prev) => ({ ...prev, [selected]: v }))}
      />
      <button data-testid="select-a" onClick={(): void => setSelected('A.md')}>A</button>
      <button data-testid="select-b" onClick={(): void => setSelected('B.md')}>B</button>
    </>
  );
}

const editor = (): HTMLTextAreaElement => screen.getByTestId('monaco-editor') as HTMLTextAreaElement;
const type = (value: string): void => {
  fireEvent.change(editor(), { target: { value } });
};
const undo = (): void => {
  fireEvent.keyDown(editor(), { key: 'z', ctrlKey: true });
};

describe.each([false, true])('catalog Markdown tables (isEditing=%s)', (isEditing) => {
  const markdown = 'Before table\n\n| Name | Value |\n| --- | --- |\n| alpha | beta |\n\nAfter table';

  function expectTableScrollContainer(): void {
    const table = screen.getByRole('table');
    const scrollContainer = table.closest('.markdown-table-scroll');
    expect(scrollContainer).not.toBeNull();
    expect(scrollContainer?.closest('.markdown-preview')).not.toBeNull();
    expect(scrollContainer).not.toContainElement(screen.getByText('Before table'));
    expect(scrollContainer).not.toContainElement(screen.getByText('After table'));
  }

  it('isolates the SKILL.md table from the surrounding preview text', () => {
    render(
      <SkillContentEditor
        isEditing={isEditing}
        editorValue={markdown}
        selectedFilePath="SKILL.md"
        onEditorValueChange={vi.fn()}
      />,
    );
    expectTableScrollContainer();
  });

  it('isolates the subagent table from the surrounding preview text', () => {
    render(
      <SubagentContentEditor
        isEditing={isEditing}
        codingAgent="claude"
        subagentId="reviewer"
        definitionContent={markdown}
        onDefinitionContentChange={vi.fn()}
      />,
    );
    expectTableScrollContainer();
  });
});

describe('SkillContentEditor — Monaco model per file (P1: shared undo-stack)', () => {
  beforeEach((): void => {
    monacoState.models.clear();
  });

  it('редактор использует отдельную Monaco-модель на файл (path=skill://<file>)', () => {
    render(<Harness files={{ 'A.md': 'A-content', 'B.md': 'B-content' }} />);
    expect(editor()).toHaveAttribute('data-model-key', 'skill://A.md');

    fireEvent.click(screen.getByTestId('select-b'));
    expect(editor()).toHaveAttribute('data-model-key', 'skill://B.md');
  });

  it('undo после переключения A→B не подменяет контент B текстом A', () => {
    render(<Harness files={{ 'A.md': 'A-content', 'B.md': 'B-content' }} />);

    type('A-content-EDITED');
    expect(editor()).toHaveValue('A-content-EDITED');

    fireEvent.click(screen.getByTestId('select-b'));
    expect(editor()).toHaveValue('B-content');

    // P1-регресс: без path обе версии делили бы одну модель — Cmd/Ctrl+Z откатил бы правку A
    // и через onChange записал «A-content-EDITED» в B. С path у B свой пустой undo-stack.
    undo();
    expect(editor()).toHaveValue('B-content');
  });

  it('undo-стек изолирован: Cmd/Ctrl+Z на A восстанавливает контент A, а не B', () => {
    render(<Harness files={{ 'A.md': 'A-content', 'B.md': 'B-content' }} />);

    type('A-content-EDITED');
    fireEvent.click(screen.getByTestId('select-b'));
    expect(editor()).toHaveValue('B-content');

    type('B-content-EDITED');
    fireEvent.click(screen.getByTestId('select-a'));
    // model A переиспользована: правка A на месте, её undo-стек не затронут правками B.
    expect(editor()).toHaveValue('A-content-EDITED');

    undo();
    // Откатывается именно A (до «A-content»), а не текст B.
    expect(editor()).toHaveValue('A-content');
  });

  it('view-only режим (isEditing=false) не монтирует редактор', () => {
    render(
      <SkillContentEditor
        isEditing={false}
        editorValue="A-content"
        selectedFilePath="A.md"
        onEditorValueChange={vi.fn()}
      />,
    );
    expect(screen.queryByTestId('monaco-editor')).toBeNull();
  });
});
