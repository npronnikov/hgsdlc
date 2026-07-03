import { describe, it, expect, vi } from 'vitest';
import { render, screen, fireEvent } from '@testing-library/react';
import FormArtifactEditor from './FormArtifactEditor.jsx';

vi.mock('@monaco-editor/react', () => ({
  __esModule: true,
  default: ({ value, onChange, options }) => (
    <textarea
      data-testid="json-editor"
      data-readonly={String(!!options?.readOnly)}
      value={value ?? ''}
      onChange={(e) => onChange && onChange(e.target.value)}
    />
  ),
}));
vi.mock('../../theme/ThemeContext.jsx', () => ({ useThemeMode: () => ({ isDark: false }) }));
vi.mock('../../utils/monacoTheme.js', () => ({
  configureMonacoThemes: () => {}, getMonacoThemeName: () => 'vs',
}));

const FORM_JSON = JSON.stringify({
  kind: 'human-form',
  title: 'Approval questionnaire',
  fields: [
    { id: 'q1', label: 'Comment', type: 'text', required: false, value: '' },
  ],
}, null, 2);

describe('FormArtifactEditor', () => {
  it('по умолчанию рендерит режим Форма', () => {
    render(<FormArtifactEditor content={FORM_JSON} onChange={vi.fn()} />);
    expect(screen.getByText('Approval questionnaire')).toBeInTheDocument();
    expect(screen.queryByTestId('json-editor')).toBeNull();
  });

  it('переключает на JSON и обратно на Форма', () => {
    render(<FormArtifactEditor content={FORM_JSON} onChange={vi.fn()} />);
    fireEvent.click(screen.getByRole('radio', { name: /json/i }));
    expect(screen.getByTestId('json-editor')).toBeInTheDocument();
    expect(screen.queryByText('Approval questionnaire')).toBeNull();
    fireEvent.click(screen.getByRole('radio', { name: /форма|form/i }));
    expect(screen.getByText('Approval questionnaire')).toBeInTheDocument();
  });

  it('правка в форме зовёт onChange со строкой JSON', () => {
    const onChange = vi.fn();
    render(<FormArtifactEditor content={FORM_JSON} onChange={onChange} />);
    // HumanFormViewer's Form.Item label is a visual sibling (no htmlFor/id linkage to the
    // input), so getByLabelText cannot resolve it; the fixture has a single text field.
    const input = screen.getByRole('textbox');
    fireEvent.change(input, { target: { value: 'looks good' } });
    expect(onChange).toHaveBeenCalledTimes(1);
    const nextStr = onChange.mock.calls[0][0];
    expect(typeof nextStr).toBe('string');
    const parsed = JSON.parse(nextStr);
    expect(parsed.fields[0].value).toBe('looks good');
  });

  it('readOnly: тумблер виден, оба режима нередактируемы', () => {
    render(<FormArtifactEditor content={FORM_JSON} onChange={vi.fn()} readOnly />);
    expect(screen.getByRole('radio', { name: /форма|form/i })).toBeInTheDocument();
    expect(screen.queryByLabelText('Comment')).toBeNull();
    fireEvent.click(screen.getByRole('radio', { name: /json/i }));
    expect(screen.getByTestId('json-editor').getAttribute('data-readonly')).toBe('true');
  });
});
