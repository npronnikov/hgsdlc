import { useEffect, useState } from 'react';
import { Button, DatePicker, Form, Input, Modal, Radio, Select } from 'antd';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import { message } from '@shared/index';
import { listActiveProjects } from '../hooks';
import { API_KEY_TYPES } from '../lib/settingsDefaults';
import type { ApiKeyType, ApiKeyUser, ApiKeyCreateRequest } from '../model/types';

interface GenerateKeyModalProps {
  open: boolean;
  onClose: () => void;
  onCreated: (plaintext: string, type: ApiKeyType) => void;
  createKey: (payload: ApiKeyCreateRequest) => Promise<string>;
  users: ApiKeyUser[];
  readOnly: boolean;
}

interface GenerateKeyFormValues {
  name: string;
  expires_at: Dayjs;
  key_type: ApiKeyType;
  actor_user_id?: string;
  allowed_project_ids: string[];
}

export function GenerateKeyModal({
  open,
  onClose,
  onCreated,
  createKey,
  users,
  readOnly,
}: GenerateKeyModalProps): JSX.Element {
  const { t } = useTranslation();
  const [form] = Form.useForm<GenerateKeyFormValues>();
  const [loading, setLoading] = useState(false);
  const [projects, setProjects] = useState<{ id: string; name?: string }[]>([]);
  const [projectsLoading, setProjectsLoading] = useState(false);
  const type = Form.useWatch('key_type', form);
  const actorId = Form.useWatch('actor_user_id', form);
  const selectedProjects = Form.useWatch('allowed_project_ids', form);

  useEffect(() => {
    if (!open) return;
    form.resetFields();
    setProjects([]);
    setProjectsLoading(true);
    listActiveProjects()
      .then(setProjects)
      .catch(() => setProjects([]))
      .finally(() => setProjectsLoading(false));
  }, [open, form]);

  const handleSubmit = async (): Promise<void> => {
    let values: GenerateKeyFormValues;
    try {
      values = await form.validateFields();
    } catch {
      return;
    }
    const payload = {
      name: values.name.trim(),
      expires_at: values.expires_at.toISOString(),
      allowed_project_ids: values.allowed_project_ids,
    };
    setLoading(true);
    try {
      let plaintext: string;
      if (values.key_type === 'USER') {
        if (!values.actor_user_id) return;
        plaintext = await createKey({ ...payload, key_type: 'USER', actor_user_id: values.actor_user_id });
      } else {
        plaintext = await createKey({ ...payload, key_type: 'SYSTEM' });
      }
      onCreated(plaintext, values.key_type);
    } catch (err) {
      message.errorFrom(err as Error, t('settingsPage.failedToCreateApiKey'));
    } finally {
      setLoading(false);
    }
  };

  const projectOptions = projects.map((project) => ({
    value: project.id,
    label: `${project.name || ''} (${project.id})`,
  }));

  return (
    <Modal
      title={t('settingsPage.generateApiKey')}
      open={open}
      onCancel={onClose}
      closable={!loading}
      maskClosable={!loading}
      keyboard={!loading}
      footer={[
        <Button key="cancel" disabled={loading} onClick={onClose}>
          {t('common.cancel')}
        </Button>,
        <Button
          key="create"
          type="primary"
          loading={loading}
          disabled={readOnly || !selectedProjects?.length || !type || (type === 'USER' && !actorId)}
          onClick={() => {
            void handleSubmit();
          }}
        >
          {t('settingsPage.generate')}
        </Button>,
      ]}
    >
      <Form form={form} layout="vertical" style={{ marginTop: 12 }} disabled={readOnly || loading}>
        <Form.Item label={t('settingsPage.keyType')} name="key_type" rules={[{ required: true }]}>
          <Radio.Group
            onChange={() => form.resetFields(['actor_user_id'])}
            options={API_KEY_TYPES.map((value) => ({
              value,
              label: value === 'SYSTEM' ? t('settingsPage.systemKey') : t('settingsPage.userKey'),
            }))}
          />
        </Form.Item>
        {type === 'SYSTEM' && <p>{t('settingsPage.systemKeyHelp')}</p>}
        {type === 'USER' && (
          <Form.Item
            label={t('settingsPage.actingUser')}
            name="actor_user_id"
            preserve={false}
            extra={t('settingsPage.userKeyHelp')}
            rules={[{ required: true, message: t('settingsPage.actorRequired') }]}
          >
            <Select
              showSearch
              optionFilterProp="label"
              options={users.map((user) => ({ value: user.id, label: user.username }))}
            />
          </Form.Item>
        )}
        <Form.Item label={t('settingsPage.name')} name="name" rules={[{ required: true, whitespace: true, message: t('settingsPage.nameRequired') }]}>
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
          name="allowed_project_ids"
          rules={[{ required: true, type: 'array', min: 1, message: t('settingsPage.atLeastOneProject') }]}
        >
          <Select
            mode="multiple"
            loading={projectsLoading}
            options={projectOptions}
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
