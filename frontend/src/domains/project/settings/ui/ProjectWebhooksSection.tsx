/**
 * ProjectWebhooksSection — project-scoped outbound webhook settings.
 * API calls are isolated in useProjectWebhooks.
 */

import { usePermissionModal } from '@shared/rbac/PermissionModal';
import { PlusOutlined } from '@ant-design/icons';
import { useState } from 'react';
import { Button, Col, Form, Input, Modal, Row, Select, Space, Switch, Table } from 'antd';
import type { ColumnsType } from 'antd/es/table';
import { useTranslation } from 'react-i18next';
import { HeaderActionsPortal } from '@app/shell';
import { SettingRow } from '@shared/ui/SettingRow';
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
import { ProjectWebhookDetailsModal } from './ProjectWebhookDetailsModal';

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
  const [viewedOutbound, setViewedOutbound] = useState<ProjectOutboundWebhook | null>(null);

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
      title: t('projectSettings.webhooks.deleteOutgoingHookTitle'),
      content: t('projectSettings.webhooks.deleteOutgoingHookContent', { name: record.name }),
      okText: t('common.delete'),
      okButtonProps: { danger: true },
      onOk: () => removeOutbound(record),
    });
  };


  const outboundColumns: ColumnsType<ProjectOutboundWebhook> = [
    { title: t('projectSettings.webhooks.name'), dataIndex: 'name', width: '18%', ellipsis: true },
    { title: t('projectSettings.webhooks.event'), dataIndex: 'event', width: '20%', ellipsis: true },
    { title: t('projectSettings.webhooks.method'), dataIndex: 'method', width: '10%' },
    { title: 'URL', dataIndex: 'url', width: '22%', ellipsis: true },
    {
      title: t('common.actions'),
      width: '30%',
      className: 'project-webhook-actions-cell',
      render: (_value: unknown, row: ProjectOutboundWebhook) => (
        <Space size={6} wrap className="project-webhook-actions">
          <Button
            size="small"
            aria-label={t('projectSettings.webhooks.viewNamed', { name: row.name })}
            onClick={() => setViewedOutbound(row)}
          >
            {t('projectSettings.webhooks.view')}
          </Button>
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
            <SettingRow
              label={t('projectSettings.webhooks.outboundHook')}
              hint={t('projectSettings.webhooks.outboundHookHint')}
            >
              <Switch
                aria-label={t('projectSettings.webhooks.outboundHook')}
                checked={settings.outbound_enabled}
                onChange={(checked) =>
                  setSettings((current) => ({ ...current, outbound_enabled: checked }))
                }
                disabled={readOnly}
              />
            </SettingRow>
          </div>
          <div style={{ display: 'flex', justifyContent: 'flex-end', marginBottom: 12 }}>
            <Button
              icon={<PlusOutlined />}
              aria-label={t('projectSettings.webhooks.addOutgoingHook')}
              onClick={() => openOutboundModal()}
              disabled={readOnly}
            >
              {t('projectSettings.webhooks.addOutgoingHook')}
            </Button>
          </div>
          <Table<ProjectOutboundWebhook>
            className="project-webhooks-table"
            rowKey="id"
            size="small"
            tableLayout="fixed"
            loading={loading}
            pagination={false}
            dataSource={outboundHooks}
            columns={outboundColumns}
          />
        </div>

        <ProjectWebhookDetailsModal webhook={viewedOutbound} onClose={() => setViewedOutbound(null)} />

        <Modal
          title={editingOutbound ? t('projectSettings.webhooks.editOutgoingHook') : t('projectSettings.webhooks.addOutgoingHook')}
          open={outboundModalOpen}
          onCancel={() => {
            setOutboundModalOpen(false);
            setEditingOutbound(null);
            outboundForm.resetFields();
          }}
          onOk={() => void handleOutboundSubmit()}
          okText={editingOutbound ? t('common.save') : t('projectSettings.webhooks.add')}
          okButtonProps={{ disabled: readOnly }}
        >
          <Form form={outboundForm} layout="vertical" disabled={readOnly}>
            <Form.Item label={t('projectSettings.webhooks.name')} name="name" rules={buildHookNameRules(t)}>
              <Input placeholder="hook-name" />
            </Form.Item>
            <Form.Item label={t('projectSettings.webhooks.displayName')} name="display_name" rules={[{ required: true }]}>
              <Input />
            </Form.Item>
            <Row gutter={16}>
              <Col xs={24} md={12}>
                <Form.Item label={t('projectSettings.webhooks.event')} name="event" rules={[{ required: true }]}>
                  <Select
                    options={OUTBOUND_EVENT_OPTIONS.map((value) => ({ value, label: value }))}
                  />
                </Form.Item>
              </Col>
              <Col xs={24} md={12}>
                <Form.Item label={t('projectSettings.webhooks.method')} name="method" rules={[{ required: true }]}>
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
                <Form.Item label={t('projectSettings.webhooks.headerName')} name="header_name">
                  <Input placeholder="Authorization" />
                </Form.Item>
              </Col>
              <Col xs={24} md={12}>
                <Form.Item
                  label={t('projectSettings.webhooks.headerValue')}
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
                        return Promise.reject(new Error(t('projectSettings.webhooks.enterHeaderValue')));
                      },
                    }),
                  ]}
                >
                  <Input.Password
                    placeholder={
                      editingOutbound?.token_masked ? t('projectSettings.webhooks.leaveEmptyToClear') : ''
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
