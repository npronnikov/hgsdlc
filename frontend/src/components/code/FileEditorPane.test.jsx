import { describe, it, expect, vi } from 'vitest';
import { render, screen, fireEvent } from '@testing-library/react';
import FileEditorPane from './FileEditorPane.jsx';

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

const base = {
  selectedPath: 'README.md', viewMode: 'file',
  viewData: { content: 'hello', language: 'markdown', hash: 'H1' },
  diffMode: 'side-by-side', onDiffModeChange: () => {},
  editMode: 'direct-save', editedContent: 'hello', isDirty: false,
  onEdit: vi.fn(), onSave: vi.fn(), onRevert: vi.fn(), saving: false, saveError: '',
};

describe('FileEditorPane', () => {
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

  it('в readonly-режиме нет кнопки Save и редактор read-only', () => {
    render(<FileEditorPane {...base} editMode="readonly" />);
    expect(screen.queryByRole('button', { name: /save/i })).toBeNull();
    expect(screen.getByTestId('editor').getAttribute('data-readonly')).toBe('true');
  });
});
