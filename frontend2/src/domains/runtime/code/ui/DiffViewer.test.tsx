import { describe, it, expect, vi } from 'vitest';
import { render, screen, fireEvent } from '@testing-library/react';
import DiffViewer from './DiffViewer';

// Мокаем monaco: <Editor> → textarea, дергающая onChange; <DiffEditor> → div, отражающая
// полученные options в data-options (JSON), чтобы тесты могли проверить переданные пропы.
vi.mock('@monaco-editor/react', () => ({
  __esModule: true,
  default: ({ value, onChange, options }: { value?: string; onChange?: (v: string) => void; options?: { readOnly?: boolean } }) => (
    <textarea
      data-testid="editor"
      data-readonly={String(!!options?.readOnly)}
      value={value ?? ''}
      onChange={(e) => onChange && onChange(e.target.value)}
    />
  ),
  DiffEditor: ({
    options,
    keepCurrentOriginalModel,
    keepCurrentModifiedModel,
  }: {
    options?: Record<string, unknown>;
    keepCurrentOriginalModel?: boolean;
    keepCurrentModifiedModel?: boolean;
  }) => (
    <div
      data-testid="diff-editor"
      data-options={JSON.stringify(options ?? {})}
      data-keep-original={String(!!keepCurrentOriginalModel)}
      data-keep-modified={String(!!keepCurrentModifiedModel)}
    />
  ),
}));

// В v2 useThemeMode/configureMonacoThemes/getMonacoThemeName приходят из @shared/index.
vi.mock('@shared/index', () => ({
  useThemeMode: () => ({ isDark: false }),
  configureMonacoThemes: () => {},
  getMonacoThemeName: () => 'vs',
}));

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
});
