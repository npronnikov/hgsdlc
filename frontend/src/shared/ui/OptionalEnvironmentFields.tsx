import { Checkbox, Form, Input, Typography } from 'antd';
import { useTranslation } from 'react-i18next';

/** Template references are hints; only the backend can evaluate whether a value is required. */
export function OptionalEnvironmentFields({ keys, requiredKeys = [] }: {
  keys: string[];
  requiredKeys?: string[];
}) {
  const form = Form.useFormInstance();
  const env = Form.useWatch('env', { form, preserve: true }) as Record<string, unknown> | undefined;
  const { t } = useTranslation();
  const optional = [...new Set(keys)].filter(key => !requiredKeys.includes(key)).sort();
  if (!optional.length) return null;
  return <div>
    <Typography.Paragraph type="secondary">{t('common.optionalEnvHint')}</Typography.Paragraph>
    {optional.map(key => {
      const enabled = env?.[key] !== undefined && env[key] !== null;
      return <div key={key}>
        <Checkbox checked={enabled} onChange={event =>
          form.setFieldValue(['env', key], event.target.checked ? '' : undefined)}>
          {t('common.sendEnvValue', { key })}
        </Checkbox>
        <Form.Item name={['env', key]} label={`env.${key}`}
          getValueProps={value => ({ value: value == null ? '' : typeof value === 'string' ? value : JSON.stringify(value) })}>
          <Input disabled={!enabled} />
        </Form.Item>
      </div>;
    })}
  </div>;
}
