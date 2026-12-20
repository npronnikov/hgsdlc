import { useState } from 'react';
import { Button, Form, Input, Select } from 'antd';
import { useTranslation } from 'react-i18next';
import { formatErrorMessage } from '@shared/index';
import type { ProviderFormValues, ScmProviderConfig, ScmProviderOption } from '../model';

export function FirstRunScmStep({ options, providers, providerId, addProvider, onContinue, onBusyChange }: {
  options: ScmProviderOption[];
  providers: ScmProviderConfig[];
  providerId?: string;
  addProvider: (values: ProviderFormValues) => Promise<ScmProviderConfig>;
  onContinue: (providerId: string) => void;
  onBusyChange: (busy: boolean) => void;
}): JSX.Element {
  const { t } = useTranslation();
  const [form] = Form.useForm<ProviderFormValues>();
  const [selection, setSelection] = useState(providerId ?? providers[0]?.id);
  const [adding, setAdding] = useState(providers.length === 0);
  const [saving, setSaving] = useState(false);
  const [saveError, setSaveError] = useState<string>();
  const defaultOption = options.find((option) => option.default_provider) ?? options[0];

  async function submit(values: ProviderFormValues) {
    setSaving(true);
    onBusyChange(true);
    setSaveError(undefined);
    try {
      const provider = await addProvider(values);
      onContinue(provider.id);
    } catch (error) {
      setSaveError(formatErrorMessage(t('settingsPage.failedSaveScmProvider'), error));
    } finally {
      setSaving(false);
      onBusyChange(false);
    }
  }

  if (!adding) {
    return (
      <Form layout="vertical">
        <Form.Item label={t('settingsPage.scmProvider')} htmlFor="first-run-provider">
          <Select
            id="first-run-provider"
            value={selection}
            onChange={setSelection}
            options={providers.map((provider) => ({ value: provider.id, label: provider.name }))}
          />
        </Form.Item>
        <div className="first-run-actions">
          <Button onClick={() => setAdding(true)}>{t('settingsPage.addScmProvider')}</Button>
          <Button type="primary" disabled={!selection} onClick={() => selection && onContinue(selection)}>
            {t('firstRun.continue')}
          </Button>
        </div>
      </Form>
    );
  }

  if (!defaultOption) return <p className="first-run-error">{t('firstRun.noProviderTypes')}</p>;

  return (
    <Form
      form={form}
      layout="vertical"
      disabled={saving}
      onFinish={(values) => void submit(values)}
      onValuesChange={() => setSaveError(undefined)}
      initialValues={{ scm_provider: defaultOption.value, api_base_url: defaultOption.default_api_base_url }}
    >
      <div className="first-run-fields">
        <Form.Item label={t('firstRun.scm.name')} name="name" rules={[{ required: true, whitespace: true }]}>
          <Input autoComplete="off" />
        </Form.Item>
        <Form.Item label={t('settingsPage.scmProvider')} name="scm_provider" rules={[{ required: true }]}>
          <Select
            options={options.map((option) => ({ value: option.value, label: option.label }))}
            onChange={(value: string) => form.setFieldValue('api_base_url',
              options.find((option) => option.value === value)?.default_api_base_url ?? '')}
          />
        </Form.Item>
      </div>
      <Form.Item label={t('settingsPage.apiUrl')} name="api_base_url"><Input /></Form.Item>
      <div className="first-run-fields">
        <Form.Item label={t('settingsPage.scmUsername')} name="username"><Input autoComplete="off" /></Form.Item>
        <Form.Item label={t('settingsPage.apiToken')} name="api_token"><Input.Password autoComplete="new-password" /></Form.Item>
      </div>
      {saveError && <p className="first-run-error" role="alert">{saveError}</p>}
      <div className="first-run-actions">
        {providers.length > 0 && (
          <Button onClick={() => {
            setSaveError(undefined);
            setAdding(false);
          }}>{t('common.cancel')}</Button>
        )}
        <Button type="primary" htmlType="submit" loading={saving}>{t('firstRun.saveAndContinue')}</Button>
      </div>
    </Form>
  );
}
