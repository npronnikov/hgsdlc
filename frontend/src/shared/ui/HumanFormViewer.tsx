import { Button, Checkbox, Form, Input, InputNumber, Radio, Select, Typography } from 'antd';
import { useId, useState } from 'react';
import { useTranslation } from 'react-i18next';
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
  disabled?: boolean;
}

function FieldInput({ field, inputId, onChange, readOnly, disabled }: FieldInputProps): JSX.Element {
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
          disabled={disabled}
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
          disabled={disabled}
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
          disabled={disabled}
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
          disabled={disabled}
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
          disabled={disabled}
          onChange={(val) => onChange(id, val)}
        />
      );
    default:
      return (
        <Input
          id={inputId}
          data-testid={`human-input-input-${id}`}
          value={(value as string) || ''}
          disabled={disabled}
          onChange={(e) => onChange(id, e.target.value)}
        />
      );
  }
}

function CustomAnswerField({ field, inputId, onChange, disabled }: Omit<FieldInputProps, 'readOnly'>): JSX.Element {
  const { t } = useTranslation();
  const { id, type, options = [], value } = field;
  const multiple = type === 'checkbox';
  const values = Array.isArray(value) ? value : [value];
  const regularChoices = values.filter((item): item is string => typeof item === 'string' && options.includes(item));
  const [customText, setCustomText] = useState<string | null>(() =>
    values.find((item): item is string =>
      typeof item === 'string' && !options.includes(item) && /\P{White_Space}/u.test(item)) ?? null);
  // Отмеченные варианты сохраняются отдельно, даже если собственный ответ совпадает с одним из них.
  const [checkedChoices, setCheckedChoices] = useState(regularChoices);
  const customOpen = customText !== null;

  function updateAnswer(text: string | null, choices: string[]): void {
    setCustomText(text);
    setCheckedChoices(choices);
    const customValue = text !== null && /\P{White_Space}/u.test(text) ? text : null;
    if (multiple) {
      const answer = customValue === null ? choices : [...new Set([...choices, customValue])];
      onChange(id, answer);
    } else {
      onChange(id, customValue);
    }
  }

  function handleChoiceChange(fieldId: string, choice: unknown): void {
    if (multiple && customOpen) {
      updateAnswer(customText, choice as string[]);
    } else {
      setCustomText(null);
      onChange(fieldId, choice);
    }
  }

  return (
    <>
      <FieldInput
        field={{ ...field, value: customOpen ? (multiple ? checkedChoices : null) : value }}
        inputId={inputId}
        onChange={handleChoiceChange}
        readOnly={false}
        disabled={disabled}
      />
      {customOpen && (
        <Input.TextArea
          id={`${inputId}-custom`}
          data-testid={`human-input-custom-value-${id}`}
          aria-label={t('humanForm.customAnswerLabel', { field: field.label || id })}
          autoFocus
          autoSize={{ minRows: 2, maxRows: 12 }}
          style={{ marginTop: 8 }}
          disabled={disabled}
          value={customText}
          onChange={(e) => updateAnswer(e.target.value, checkedChoices)}
        />
      )}
      <Button
        type="link"
        style={{ paddingInline: 0 }}
        data-testid={customOpen ? `human-input-custom-cancel-${id}` : `human-input-custom-${id}`}
        aria-expanded={customOpen}
        aria-controls={customOpen ? `${inputId}-custom` : undefined}
        disabled={disabled}
        onClick={() => customOpen ? updateAnswer(null, checkedChoices) : updateAnswer('', regularChoices)}
      >
        {t(customOpen ? 'humanForm.cancelCustomAnswer' : 'humanForm.customAnswer')}
      </Button>
    </>
  );
}

export interface HumanFormViewerProps {
  formJson: HumanFormPayload | null;
  onChange?: (json: string) => void;
  readOnly?: boolean;
  allowCustomAnswers?: boolean;
}

export function HumanFormViewer({ formJson, onChange, readOnly = false, allowCustomAnswers = false }: HumanFormViewerProps): JSX.Element {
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
              {allowCustomAnswers && !readOnly && (isGroup || field.type === 'select')
                ? <CustomAnswerField field={field} inputId={inputId} onChange={handleChange} disabled={!onChange} />
                : <FieldInput field={field} inputId={inputId} onChange={handleChange} readOnly={readOnly} disabled={allowCustomAnswers && !onChange ? true : undefined} />}
            </Form.Item>
          );
        })}
      </Form>
    </div>
  );
}
