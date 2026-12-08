import { Checkbox, Form, Input, InputNumber, Radio, Select, Typography } from 'antd';
import { useId } from 'react';
import { i18n } from '@shared/i18n';

/**
 * Перенос frontend/src/components/HumanFormViewer.jsx. Рендер/валидация human-form
 * артефакта. isHumanForm/validateHumanForm — чистые функции, экспортируются отдельно.
 * Чистый UI — без сети.
 */

const { Text, Title } = Typography;

interface HumanFormField {
  id: string;
  type?: string;
  label?: string;
  options?: string[];
  value?: unknown;
  required?: boolean;
}

interface HumanFormPayload {
  kind?: string;
  title?: string;
  fields?: HumanFormField[];
}

/**
 * Если payload — human-form, возвращает распарсенный объект; иначе null.
 * Принимает объект или JSON-строку.
 */
export function isHumanForm(payload: unknown): HumanFormPayload | null {
  if (!payload) return null;
  if (typeof payload === 'object') {
    return (payload as HumanFormPayload)?.kind === 'human-form' ? (payload as HumanFormPayload) : null;
  }
  if (typeof payload !== 'string') {
    return null;
  }
  try {
    const parsed = JSON.parse(payload) as HumanFormPayload;
    return parsed?.kind === 'human-form' ? parsed : null;
  } catch {
    return null;
  }
}

function hasHumanFormValue(value: unknown): boolean {
  if (Array.isArray(value)) return value.length > 0;
  return value !== null && value !== undefined && value !== '';
}

export function validateHumanForm(
  form: HumanFormPayload | null | undefined,
  hasValue = hasHumanFormValue,
): string | null {
  if (!form) return null;
  const missing = (form.fields || []).filter((field) => field.required && !hasValue(field.value));
  if (missing.length === 0) return null;
  return i18n.t('humanForm.requiredFields', { fields: missing.map((f) => f.label || f.id).join(', ') });
}

interface FieldInputProps {
  field: HumanFormField;
  inputId: string;
  onChange: (fieldId: string, value: unknown) => void;
  readOnly: boolean;
}

function FieldInput({ field, inputId, onChange, readOnly }: FieldInputProps): JSX.Element {
  const { id, type, options = [], value } = field;

  if (readOnly) {
    const display = Array.isArray(value) ? value.join(', ') : (value ?? '—');
    return <Text className="human-form-viewer__value">{String(display)}</Text>;
  }

  const groupProps = { role: type === 'radio' ? 'radiogroup' : 'group', 'aria-labelledby': `${inputId}-label` };
  switch (type) {
    case 'textarea':
      return (
        <Input.TextArea
          id={inputId}
          data-testid={`human-input-input-${id}`}
          autoSize={{ minRows: 4, maxRows: 12 }}
          value={(value as string) || ''}
          onChange={(e) => onChange(id, e.target.value)}
        />
      );
    case 'radio':
      return (
        <Radio.Group
          {...groupProps}
          name={inputId}
          data-testid={`human-input-group-${id}`}
          value={(value as string) ?? null}
          onChange={(e) => onChange(id, e.target.value)}
          style={{ display: 'flex', flexDirection: 'column', gap: 8 }}
        >
          {options.map((opt) => (
            <Radio key={opt} value={opt} data-testid={`human-input-option-${id}-${opt}`}>{opt}</Radio>
          ))}
        </Radio.Group>
      );
    case 'checkbox':
      return (
        <Checkbox.Group
          {...groupProps}
          data-testid={`human-input-group-${id}`}
          value={(value as string[]) ?? []}
          onChange={(vals) => onChange(id, vals)}
          style={{ display: 'flex', flexDirection: 'column', gap: 8 }}
        >
          {options.map((opt) => (
            <Checkbox key={opt} value={opt} data-testid={`human-input-option-${id}-${opt}`}>{opt}</Checkbox>
          ))}
        </Checkbox.Group>
      );
    case 'select':
      return (
        <Select
          id={inputId}
          data-testid={`human-input-input-${id}`}
          style={{ width: '100%' }}
          value={(value as string) ?? undefined}
          onChange={(val) => onChange(id, val)}
          options={options.map((opt) => ({ value: opt, label: opt }))}
        />
      );
    case 'number':
      return (
        <InputNumber
          id={inputId}
          data-testid={`human-input-input-${id}`}
          style={{ width: '100%' }}
          value={(value as number) ?? null}
          onChange={(val) => onChange(id, val)}
        />
      );
    default:
      return (
        <Input
          id={inputId}
          data-testid={`human-input-input-${id}`}
          value={(value as string) || ''}
          onChange={(e) => onChange(id, e.target.value)}
        />
      );
  }
}

export interface HumanFormViewerProps {
  formJson: HumanFormPayload | null;
  onChange?: (json: string) => void;
  readOnly?: boolean;
}

export function HumanFormViewer({ formJson, onChange, readOnly = false }: HumanFormViewerProps): JSX.Element {
  const formId = useId();
  const fields = formJson?.fields || [];

  const handleChange = (fieldId: string, value: unknown): void => {
    if (!onChange) return;
    const updated: HumanFormPayload = {
      ...(formJson as HumanFormPayload),
      fields: fields.map((f) => (f.id === fieldId ? { ...f, value } : f)),
    };
    onChange(JSON.stringify(updated, null, 2));
  };

  return (
    <div className="human-form-viewer">
      {formJson?.title && (
        <Title level={5} style={{ marginTop: 0, marginBottom: 16 }}>
          {formJson.title}
        </Title>
      )}
      <Form layout="vertical" style={{ marginBottom: 0 }}>
        {fields.map((field, index) => {
          const inputId = `${formId}-field-${index}`;
          const isGroup = field.type === 'radio' || field.type === 'checkbox';
          return (
            <Form.Item
              key={field.id}
              htmlFor={readOnly || isGroup ? undefined : inputId}
              label={<Text strong id={`${inputId}-label`}>{field.label || field.id}</Text>}
              required={!readOnly && field.required}
            >
              <FieldInput field={field} inputId={inputId} onChange={handleChange} readOnly={readOnly} />
            </Form.Item>
          );
        })}
      </Form>
    </div>
  );
}
