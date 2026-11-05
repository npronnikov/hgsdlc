/**
 * GenerateKeyModal — модалка генерации API key (idempotency).
 * Дословный порт из pages/Settings.jsx.
 */

import { useEffect, useMemo, useState } from 'react';
import { Button, DatePicker, Form, Input, Modal, Select } from 'antd';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import { ErrorSummary, createFieldFeedback, message, useServerFeedback } from '@shared/index';
import { createApiKey, listActiveProjects } from '../hooks';

interface GenerateKeyModalProps {
  open: boolean;
  onClose: () => void;
  onCreated: (plaintext: string) => void;
  readOnly: boolean;
}

interface GenerateKeyFormValues {
  name: string;
  expires_at: Dayjs;
}

export function GenerateKeyModal({
  open,
  onClose,
  onCreated,
  readOnly,
}: GenerateKeyModalProps): JSX.Element {
  const { t } = useTranslation();
  const [form] = Form.useForm<GenerateKeyFormValues>();
  const [loading, setLoading] = useState(false);
  const [flows, setFlows] = useState<{ id: string; name?: string }[]>([]);
  const [flowsLoading, setFlowsLoading] = useState(false);
  const [selectedFlows, setSelectedFlows] = useState<string[]>([]);
  const feedback = useServerFeedback();
  const fieldFeedback = useMemo(() => createFieldFeedback(form), [form]);

  // Серверные ошибки видимых полей; черновик сохраняется до явного успеха
  useEffect(() => {
    if (feedback.summaryError) {
      fieldFeedback.apply(feedback.summaryError);
    } else {
      fieldFeedback.clearAll();
    }
  }, [feedback.summaryError, fieldFeedback]);

  useEffect(() => {
    feedback.clear();
    if (!open) return;
    form.resetFields();
    setSelectedFlows([]);
    setFlowsLoading(true);
    listActiveProjects()
      .then(setFlows)
      .catch(() => setFlows([]))
      .finally(() => setFlowsLoading(false));
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [open, form]);

  const handleSubmit = async (): Promise<void> => {
    let values: GenerateKeyFormValues;
    try {
      values = await form.validateFields();
    } catch {
      return;
    }
    if (!selectedFlows.length) {
      message.error(t('settingsPage.selectAtLeastOneFlow'));
      return;
    }
    setLoading(true);
    const feedbackToken = feedback.begin();
    try {
      const result = await createApiKey({
        name: values.name,
        expires_at: values.expires_at.toISOString(),
        allowed_project_ids: selectedFlows,
      });
      if (!feedback.isCurrent(feedbackToken)) return;
      feedback.clear();
      onCreated(result?.api_key || result?.key?.api_key || '');
    } catch (err) {
      if (!feedback.isCurrent(feedbackToken)) return;
      feedback.fail(feedbackToken, err);
      message.errorFrom(err as Error, t('settingsPage.failedToCreateApiKey'));
    } finally {
      setLoading(false);
    }
  };

  const flowOptions = flows.map((f) => ({
    value: f.id,
    label: `${f.name || ''} (${f.id})`,
  }));

  return (
    <Modal
      title={t('settingsPage.generateApiKey')}
      open={open}
      onCancel={onClose}
      footer={[
        <Button key="cancel" onClick={onClose}>
          {t('common.cancel')}
        </Button>,
        <Button
          key="create"
          type="primary"
          loading={loading}
          disabled={readOnly || !selectedFlows.length}
          onClick={() => {
            void handleSubmit();
          }}
        >
          {t('settingsPage.generate')}
        </Button>,
      ]}
    >
      {feedback.summaryError ? (
        <ErrorSummary error={feedback.summaryError} fallback={t('settingsPage.failedToCreateApiKey')} />
      ) : null}
      <Form
        form={form}
        layout="vertical"
        style={{ marginTop: 12 }}
        disabled={readOnly}
        onValuesChange={(changed: Partial<GenerateKeyFormValues>) => {
          for (const name of Object.keys(changed)) {
            feedback.onFieldEdit(name);
          }
        }}
      >
        <Form.Item label={t('settingsPage.name')} name="name" rules={[{ required: true, message: t('settingsPage.nameRequired') }]}>
          <Input placeholder={t('settingsPage.ciPipelineKeyPlaceholder')} />
        </Form.Item>
        <Form.Item
          label={t('settingsPage.expiresAt')}
          name="expires_at"
          rules={[{ required: true, message: t('settingsPage.expiryRequired') }]}
        >
          <DatePicker
            style={{ width: '100%' }}
            disabledDate={(d) => Boolean(d && d.isBefore(dayjs()))}
            showTime
          />
        </Form.Item>
        <Form.Item
          label={t('settingsPage.allowedProjects')}
          required
          help={!selectedFlows.length ? t('settingsPage.atLeastOneProject') : undefined}
          validateStatus={!selectedFlows.length ? 'warning' : undefined}
        >
          <Select
            mode="multiple"
            disabled={readOnly}
            loading={flowsLoading}
            options={flowOptions}
            value={selectedFlows}
            onChange={setSelectedFlows}
            placeholder={t('settingsPage.selectAllowedProjects')}
            style={{ width: '100%' }}
            filterOption={(input, opt) =>
              String(opt?.label ?? '').toLowerCase().includes(input.toLowerCase())
            }
          />
        </Form.Item>
      </Form>
    </Modal>
  );
}
