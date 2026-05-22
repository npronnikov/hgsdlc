import { describe, it, expect, vi } from 'vitest';
import { render, screen, fireEvent } from '@testing-library/react';
import FormArtifactEditor from './FormArtifactEditor';

vi.mock('@monaco-editor/react', () => ({
  __esModule: true,
  default: ({
    value,
    onChange,
    onMount,
    options,
  }: {
    value?: string;
    onChange?: (v: string) => void;
    onMount?: (editor: { onDidBlurEditorText: (fn: () => void) => void }) => void;
    options?: { readOnly?: boolean };
  }) => {
    let blurHandler: () => void = () => {};
    if (onMount) {
      onMount({ onDidBlurEditorText: (fn: () => void) => { blurHandler = fn; } });
    }
    return (
      <textarea
        data-testid="json-editor"
        data-readonly={String(!!options?.readOnly)}
        value={value ?? ''}
        onChange={(e) => onChange && onChange(e.target.value)}
        onBlur={() => blurHandler()}
      />
    );
  },
}));

vi.mock('@shared/index', () => ({
  useThemeMode: () => ({ isDark: false }),
  configureMonacoThemes: () => {},
  getMonacoThemeName: () => 'vs',
  isHumanForm: (content: string | undefined) => {
    try {
      const parsed = content ? JSON.parse(content) : null;
      return parsed && parsed.kind === 'human-form' ? parsed : null;
    } catch {
      return null;
    }
  },
  HumanFormViewer: ({
    formJson,
    onChange,
    readOnly,
  }: {
    formJson: { title?: string; fields?: Array<{ id: string; label?: string }> };
    onChange?: (next: string) => void;
    readOnly?: boolean;
  }) => (
    <div>
      <h2>{formJson.title}</h2>
      {/* В реальном HumanFormViewer в readOnly-режиме поля-инпуты не рендерятся
          (вместо них показываются только значения). Эмулируем этот инвариант в макете,
          чтобы ассерт `queryByLabelText('Comment')` вёл себя как в v1. */}
      {!readOnly &&
        (formJson.fields || []).map((field) => (
          <input
            key={field.id}
            aria-label={field.label}
            disabled={readOnly}
            onChange={(e) => {
              const next = { ...formJson, fields: [{ ...field, value: e.target.value }] };
              onChange?.(JSON.stringify(next));
            }}
          />
        ))}
    </div>
  ),
}));

const FORM_JSON = JSON.stringify(
  {
    kind: 'human-form',
    title: 'Approval questionnaire',
    fields: [{ id: 'q1', label: 'Comment', type: 'text', required: false, value: '' }],
  },
  null,
  2,
);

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
    const nextStr = onChange.mock.calls[0]?.[0] as string;
    expect(typeof nextStr).toBe('string');
    const parsed = JSON.parse(nextStr) as { fields: Array<{ value: string }> };
    expect(parsed.fields[0]?.value).toBe('looks good');
  });

  it('readOnly: тумблер виден, оба режима нередактируемы', () => {
    render(<FormArtifactEditor content={FORM_JSON} onChange={vi.fn()} readOnly />);
    expect(screen.getByRole('radio', { name: /форма|form/i })).toBeInTheDocument();
    expect(screen.queryByLabelText('Comment')).toBeNull();
    fireEvent.click(screen.getByRole('radio', { name: /json/i }));
    expect(screen.getByTestId('json-editor').getAttribute('data-readonly')).toBe('true');
  });

  it('невалидный JSON на blur показывает ошибку и блокирует переключение на Форма', () => {
    render(<FormArtifactEditor content={FORM_JSON} onChange={vi.fn()} />);
    fireEvent.click(screen.getByRole('radio', { name: /json/i }));
    const editor = screen.getByTestId('json-editor');
    fireEvent.change(editor, { target: { value: '{ not valid json' } });
    fireEvent.blur(editor);
    expect(screen.getByText(/invalid json/i)).toBeInTheDocument();
    fireEvent.click(screen.getByRole('radio', { name: /форма|form/i }));
    // Остались в JSON-режиме — переключение заблокировано.
    expect(screen.getByTestId('json-editor')).toBeInTheDocument();
  });

  it('исправление JSON на blur снимает ошибку и разрешает переключение', () => {
    render(<FormArtifactEditor content={FORM_JSON} onChange={vi.fn()} />);
    fireEvent.click(screen.getByRole('radio', { name: /json/i }));
    const editor = screen.getByTestId('json-editor');
    fireEvent.change(editor, { target: { value: '{ bad' } });
    fireEvent.blur(editor);
    expect(screen.getByText(/invalid json/i)).toBeInTheDocument();
    fireEvent.change(editor, { target: { value: FORM_JSON } });
    fireEvent.blur(editor);
    expect(screen.queryByText(/invalid json/i)).toBeNull();
    fireEvent.click(screen.getByRole('radio', { name: /форма|form/i }));
    expect(screen.getByText('Approval questionnaire')).toBeInTheDocument();
  });

  it('правка в JSON-режиме зовёт onChange со строкой (даже до blur)', () => {
    const onChange = vi.fn();
    render(<FormArtifactEditor content={FORM_JSON} onChange={onChange} />);
    fireEvent.click(screen.getByRole('radio', { name: /json/i }));
    const editor = screen.getByTestId('json-editor');
    fireEvent.change(editor, { target: { value: FORM_JSON.replace('Comment', 'Comment updated') } });
    expect(onChange).toHaveBeenCalled();
    expect(typeof onChange.mock.calls.at(-1)?.[0]).toBe('string');
  });
});
