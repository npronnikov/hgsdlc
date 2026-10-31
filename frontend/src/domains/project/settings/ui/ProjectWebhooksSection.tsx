/**
 * ProjectWebhooksSection — project-scoped outbound webhook settings.
 * API calls are isolated in useProjectWebhooks.
 */

import { usePermissionModal } from '@shared/rbac/PermissionModal';
import { useState } from 'react';
import { Button, Col, Form, Input, Modal, Row, Select, Space, Switch, Table, Tag } from 'antd';
import type { ColumnsType } from 'antd/es/table';
import { useTranslation } from 'react-i18next';
import { HeaderActionsPortal } from '@app/shell';
import { useProjectWebhooks } from '../hooks/useProjectWebhooks';
import {
  buildHookNameRules,
  HTTP_METHOD_OPTIONS,
  OUTBOUND_EVENT_OPTIONS,
} from '../lib/projectWebhooks';
import type {
  OutboundHookFormValues,
  ProjectOutboundWebhook,
} from '../model/projectWebhooks';

interface ProjectWebhooksSectionProps {
  projectId: string;
  readOnly: boolean;
}

export function ProjectWebhooksSection({ projectId, readOnly }: ProjectWebhooksSectionProps): JSX.Element {
  const modal = usePermissionModal(!readOnly);
  const { t } = useTranslation();
  const {
    settings,
    setSettings,
    outboundHooks,
    loading,
    settingsSaving,
    saveSettings,
    submitOutbound,
    removeOutbound,
  } = useProjectWebhooks(projectId);
  const [outboundForm] = Form.useForm<OutboundHookFormValues>();
  const [outboundModalOpen, setOutboundModalOpen] = useState(false);
  const [editingOutbound, setEditingOutbound] = useState<ProjectOutboundWebhook | null>(null);

  const openOutboundModal = (record: ProjectOutboundWebhook | null = null): void => {
    setEditingOutbound(record);
    outboundForm.setFieldsValue(
      record
        ? {
            name: record.name,
            display_name: record.display_name || '',
            event: record.event || '',
            method: record.method || 'POST',
            url: record.url || '',
            header_name: record.header_name || '',
            token: '',
          }
        : { method: 'POST', header_name: '' },
    );
    setOutboundModalOpen(true);
  };


  const handleOutboundSubmit = async (): Promise<void> => {
    const values = await outboundForm.validateFields();
    await submitOutbound(values, editingOutbound?.id ?? null);
    outboundForm.resetFields();
    setOutboundModalOpen(false);
    setEditingOutbound(null);
  };


  const deleteOutbound = (record: ProjectOutboundWebhook): void => {
    modal.confirm({
      title: t('settingsPage.deleteOutgoingHookTitle'),
      content: t('settingsPage.deleteOutgoingHookContent', { name: record.name }),
      okText: t('common.delete'),
      okButtonProps: { danger: true },
      onOk: () => removeOutbound(record),
    });
  };


  const outboundColumns: ColumnsType<ProjectOutboundWebhook> = [
    { title: t('settingsPage.name'), dataIndex: 'name' },
    { title: t('settingsPage.event'), dataIndex: 'event' },
    { title: t('settingsPage.method'), dataIndex: 'method' },
    { title: 'URL', dataIndex: 'url', ellipsis: true },
    { title: t('settingsPage.header'), dataIndex: 'header_name' },
    {
      title: t('settingsPage.headerValue'),
      render: (_value: unknown, row: ProjectOutboundWebhook) =>
        row.token_masked ? <Tag>{t('settingsPage.masked')}</Tag> : '—',
    },
    {
      title: '',
      width: 140,
      render: (_value: unknown, row: ProjectOutboundWebhook) => (
        <Space size={6}>
          <Button size="small" onClick={() => openOutboundModal(row)} disabled={readOnly}>
            {t('common.edit')}
          </Button>
          <Button size="small" danger onClick={() => deleteOutbound(row)} disabled={readOnly}>
            {t('common.delete')}
          </Button>
        </Space>
      ),
    },
  ];


  return (
    <>
      <HeaderActionsPortal>
        <div className="page-header page-header-controls">
          <Button
            type="primary"
            loading={settingsSaving}
            onClick={() => void saveSettings()}
            disabled={readOnly}
          >
            {t('common.save')}
          </Button>
        </div>
      </HeaderActionsPortal>
      <Space direction="vertical" size={16} style={{ width: '100%' }}>
        <div>
          <div style={{ marginBottom: 12 }}>
          <div style={{ display: 'flex', alignItems: 'center', gap: 14, padding: '10px 12px',
            border: '1px solid var(--border)', borderRadius: 6, background: 'var(--surface)' }}>
            <div style={{ flex: 1, minWidth: 0 }}>
              <div style={{ fontSize: 13, fontWeight: 500 }}>{t('settingsPage.outboundHook')}</div>
              <div style={{ fontSize: 11.5, color: 'var(--text-muted)', marginTop: 2 }}>
                {t('settingsPage.outboundHookHint')}
              </div>
            </div>
            <Switch
              aria-label={t('settingsPage.outboundHook')}
              checked={settings.outbound_enabled}
              onChange={(checked) =>
                setSettings((current) => ({ ...current, outbound_enabled: checked }))
              }
              disabled={readOnly}
            />
          </div>
          </div>
          <div style={{ display: 'flex', justifyContent: 'flex-end', marginBottom: 12 }}>
            <Button onClick={() => openOutboundModal()} disabled={readOnly}>
              {t('settingsPage.addOutgoingHook')}
            </Button>
          </div>
          <Table<ProjectOutboundWebhook>
            title={() => t('settingsPage.outgoingHooks')}
            rowKey="id"
            size="small"
            loading={loading}
            pagination={false}
            dataSource={outboundHooks}
            columns={outboundColumns}
          />
        </div>

        <Modal
          title={editingOutbound ? t('settingsPage.editOutgoingHook') : t('settingsPage.addOutgoingHook')}
          open={outboundModalOpen}
          onCancel={() => {
            setOutboundModalOpen(false);
            setEditingOutbound(null);
            outboundForm.resetFields();
          }}
          onOk={() => void handleOutboundSubmit()}
          okText={editingOutbound ? t('common.save') : t('settingsPage.add')}
          okButtonProps={{ disabled: readOnly }}
        >
          <Form form={outboundForm} layout="vertical" disabled={readOnly}>
            <Form.Item label={t('settingsPage.name')} name="name" rules={buildHookNameRules(t)}>
              <Input placeholder="hook-name" />
            </Form.Item>
            <Form.Item label={t('settingsPage.displayName')} name="display_name" rules={[{ required: true }]}>
              <Input />
            </Form.Item>
            <Row gutter={16}>
              <Col xs={24} md={12}>
                <Form.Item label={t('settingsPage.event')} name="event" rules={[{ required: true }]}>
                  <Select
                    options={OUTBOUND_EVENT_OPTIONS.map((value) => ({ value, label: value }))}
                  />
                </Form.Item>
              </Col>
              <Col xs={24} md={12}>
                <Form.Item label={t('settingsPage.method')} name="method" rules={[{ required: true }]}>
                  <Select
                    options={HTTP_METHOD_OPTIONS.map((value) => ({ value, label: value }))}
                  />
                </Form.Item>
              </Col>
            </Row>
            <Form.Item label="URL" name="url" rules={[{ required: true }]}>
              <Input />
            </Form.Item>
            <Row gutter={16}>
              <Col xs={24} md={12}>
                <Form.Item label={t('settingsPage.headerName')} name="header_name">
                  <Input placeholder="Authorization" />
                </Form.Item>
              </Col>
              <Col xs={24} md={12}>
                <Form.Item
                  label={t('settingsPage.headerValue')}
                  name="token"
                  dependencies={['header_name']}
                  rules={[
                    ({ getFieldValue }) => ({
                      validator(_rule, value) {
                        const headerName = String(getFieldValue('header_name') || '').trim();
                        const token = String(value || '').trim();
                        if (!headerName || token) {
                          return Promise.resolve();
                        }
                        return Promise.reject(new Error(t('settingsPage.enterHeaderValue')));
                      },
                    }),
                  ]}
                >
                  <Input.Password
                    placeholder={
                      editingOutbound?.token_masked ? t('settingsPage.leaveEmptyToClear') : ''
                    }
                  />
                </Form.Item>
              </Col>
            </Row>
          </Form>
        </Modal>
      </Space>
    </>
  );
}
