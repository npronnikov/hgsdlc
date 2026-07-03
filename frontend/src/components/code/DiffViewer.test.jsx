import { describe, it, expect, vi } from 'vitest';
import { render, screen, fireEvent } from '@testing-library/react';
import DiffViewer from './DiffViewer.jsx';

// Мокаем monaco: <Editor> → textarea, дергающая onChange; <DiffEditor> → div.
vi.mock('@monaco-editor/react', () => ({
  __esModule: true,
  default: ({ value, onChange, options }) => (
    <textarea
      data-testid="editor"
      data-readonly={String(!!options?.readOnly)}
      value={value ?? ''}
      onChange={(e) => onChange && onChange(e.target.value)}
    />
  ),
  DiffEditor: () => <div data-testid="diff-editor" />,
}));

// ThemeContext-хук используется внутри DiffViewer.
vi.mock('../../theme/ThemeContext.jsx', () => ({ useThemeMode: () => ({ isDark: false }) }));
vi.mock('../../utils/monacoTheme.js', () => ({
  configureMonacoThemes: () => {}, getMonacoThemeName: () => 'vs',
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
