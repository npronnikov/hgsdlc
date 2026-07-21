/**
 * GenerateKeyModal — модалка генерации API key (idempotency).
 * Дословный порт из pages/Settings.jsx.
 */

import { useEffect, useState } from 'react';
import { Button, DatePicker, Form, Input, Modal, Select } from 'antd';
import dayjs, { type Dayjs } from 'dayjs';
import { message } from '@shared/index';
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
  const [form] = Form.useForm<GenerateKeyFormValues>();
  const [loading, setLoading] = useState(false);
  const [flows, setFlows] = useState<{ id: string; name?: string }[]>([]);
  const [flowsLoading, setFlowsLoading] = useState(false);
  const [selectedFlows, setSelectedFlows] = useState<string[]>([]);

  useEffect(() => {
    if (!open) return;
    form.resetFields();
    setSelectedFlows([]);
    setFlowsLoading(true);
    listActiveProjects()
      .then(setFlows)
      .catch(() => setFlows([]))
      .finally(() => setFlowsLoading(false));
  }, [open, form]);

  const handleSubmit = async (): Promise<void> => {
    let values: GenerateKeyFormValues;
    try {
      values = await form.validateFields();
    } catch {
      return;
    }
    if (!selectedFlows.length) {
      message.error('Select at least one allowed flow');
      return;
    }
    setLoading(true);
    try {
      const result = await createApiKey({
        name: values.name,
        expires_at: values.expires_at.toISOString(),
        allowed_project_ids: selectedFlows,
      });
      onCreated(result?.api_key || result?.key?.api_key || '');
    } catch (err) {
      message.errorFrom(err as Error, 'Failed to create API key');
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
      title="Generate API Key"
      open={open}
      onCancel={onClose}
      footer={[
        <Button key="cancel" onClick={onClose}>
          Cancel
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
          Generate
        </Button>,
      ]}
    >
      <Form form={form} layout="vertical" style={{ marginTop: 12 }} disabled={readOnly}>
        <Form.Item label="Name" name="name" rules={[{ required: true, message: 'Name is required' }]}>
          <Input placeholder="CI pipeline key" />
        </Form.Item>
        <Form.Item
          label="Expires at"
          name="expires_at"
          rules={[{ required: true, message: 'Expiry date is required' }]}
        >
          <DatePicker
            style={{ width: '100%' }}
            disabledDate={(d) => Boolean(d && d.isBefore(dayjs()))}
            showTime
          />
        </Form.Item>
        <Form.Item
          label="Allowed projects"
          required
          help={!selectedFlows.length ? 'At least one project must be selected' : undefined}
          validateStatus={!selectedFlows.length ? 'warning' : undefined}
        >
          <Select
            mode="multiple"
            disabled={readOnly}
            loading={flowsLoading}
            options={flowOptions}
            value={selectedFlows}
            onChange={setSelectedFlows}
            placeholder="Select allowed projects…"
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
