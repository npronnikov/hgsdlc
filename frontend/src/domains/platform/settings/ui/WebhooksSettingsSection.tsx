/**
 * WebhooksSettingsSection — state-full блок Webhooks Settings.
 * Дословный порт из pages/Settings.jsx (функция WebhooksSection).
 * API-вызовы инкапсулированы в useWebhooks (lint rule: ui → hooks → api).
 */

import { usePermissionModal } from '@shared/rbac/PermissionModal';
import { useState } from 'react';
import { Button, Col, Form, Input, Modal, Row, Select, Space, Switch, Table, Tag } from 'antd';
import type { ColumnsType } from 'antd/es/table';
import { useTranslation } from 'react-i18next';
import { HeaderActionsPortal } from '@app/shell';
import { useWebhooks } from '../hooks';
import {
  buildHookNameRules,
  HTTP_METHOD_OPTIONS,
  OUTBOUND_EVENT_OPTIONS,
} from '../lib';
import type {
  InboundHookFormValues,
  InboundWebhook,
  OutboundHookFormValues,
  OutboundWebhook,
} from '../model';
import { SettingRow, SettingSection } from './SettingSection';

interface WebhooksSettingsSectionProps {
  readOnly: boolean;
}

export function WebhooksSettingsSection({ readOnly }: WebhooksSettingsSectionProps): JSX.Element {
  const modal = usePermissionModal(!readOnly);
  const { t } = useTranslation();
  const {
    settings,
    setSettings,
    outboundHooks,
    inboundHooks,
    loading,
    settingsSaving,
    saveSettings,
    submitOutbound,
    submitInbound,
    removeOutbound,
    removeInbound,
  } = useWebhooks();
  const [outboundForm] = Form.useForm<OutboundHookFormValues>();
  const [inboundForm] = Form.useForm<InboundHookFormValues>();
  const [outboundModalOpen, setOutboundModalOpen] = useState(false);
  const [inboundModalOpen, setInboundModalOpen] = useState(false);
  const [editingOutbound, setEditingOutbound] = useState<OutboundWebhook | null>(null);
  const [editingInbound, setEditingInbound] = useState<InboundWebhook | null>(null);

  const openOutboundModal = (record: OutboundWebhook | null = null): void => {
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

  const openInboundModal = (record: InboundWebhook | null = null): void => {
    setEditingInbound(record);
    inboundForm.setFieldsValue(
      record
        ? {
            name: record.name,
            display_name: record.display_name || '',
            require_api_key: Boolean(record.require_api_key),
          }
        : { require_api_key: false },
    );
    setInboundModalOpen(true);
  };

  const handleOutboundSubmit = async (): Promise<void> => {
    const values = await outboundForm.validateFields();
    await submitOutbound(values, editingOutbound?.id ?? null);
    outboundForm.resetFields();
    setOutboundModalOpen(false);
    setEditingOutbound(null);
  };

  const handleInboundSubmit = async (): Promise<void> => {
    const values = await inboundForm.validateFields();
    await submitInbound(values, editingInbound?.id ?? null);
    inboundForm.resetFields();
    setInboundModalOpen(false);
    setEditingInbound(null);
  };

  const deleteOutbound = (record: OutboundWebhook): void => {
    modal.confirm({
      title: t('settingsPage.deleteOutgoingHookTitle'),
      content: t('settingsPage.deleteOutgoingHookContent', { name: record.name }),
      okText: t('common.delete'),
      okButtonProps: { danger: true },
      onOk: () => removeOutbound(record),
    });
  };

  const deleteInbound = (record: InboundWebhook): void => {
    modal.confirm({
      title: t('settingsPage.deleteIncomingHookTitle'),
      content: t('settingsPage.deleteIncomingHookContent', { name: record.name }),
      okText: t('common.delete'),
      okButtonProps: { danger: true },
      onOk: () => removeInbound(record),
    });
  };

  const outboundColumns: ColumnsType<OutboundWebhook> = [
    { title: t('settingsPage.name'), dataIndex: 'name' },
    { title: t('settingsPage.event'), dataIndex: 'event' },
    { title: t('settingsPage.method'), dataIndex: 'method' },
    { title: 'URL', dataIndex: 'url', ellipsis: true },
    { title: t('settingsPage.header'), dataIndex: 'header_name' },
    {
      title: t('settingsPage.headerValue'),
      render: (_value: unknown, row: OutboundWebhook) =>
        row.token_masked ? <Tag>{t('settingsPage.masked')}</Tag> : '—',
    },
    {
      title: '',
      width: 140,
      render: (_value: unknown, row: OutboundWebhook) => (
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

  const inboundColumns: ColumnsType<InboundWebhook> = [
    { title: t('settingsPage.name'), dataIndex: 'name' },
    { title: 'URL', dataIndex: 'inbound_url' },
    {
      title: t('settingsPage.auth'),
      render: (_value: unknown, row: InboundWebhook) =>
        row.require_api_key ? <Tag color="blue">{t('settingsPage.apiKeyTag')}</Tag> : <Tag>{t('settingsPage.publicLabel')}</Tag>,
    },
    {
      title: '',
      width: 140,
      render: (_value: unknown, row: InboundWebhook) => (
        <Space size={6}>
          <Button size="small" onClick={() => openInboundModal(row)} disabled={readOnly}>
            {t('common.edit')}
          </Button>
          <Button size="small" danger onClick={() => deleteInbound(row)} disabled={readOnly}>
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
        <SettingSection title={t('settingsPage.settingsTitle')} desc={t('settingsPage.globalWebhookSwitches')}>
          <SettingRow label={t('settingsPage.inboundHook')} hint={t('settingsPage.inboundHookHint')}>
            <Switch
              checked={settings.inbound_enabled}
              onChange={(checked) =>
                setSettings((current) => ({ ...current, inbound_enabled: checked }))
              }
              disabled={readOnly}
            />
          </SettingRow>
          <SettingRow
            label={t('settingsPage.outboundHook')}
            hint={t('settingsPage.outboundHookHint')}
          >
            <Switch
              checked={settings.outbound_enabled}
              onChange={(checked) =>
                setSettings((current) => ({ ...current, outbound_enabled: checked }))
              }
              disabled={readOnly}
            />
          </SettingRow>
        </SettingSection>

        <SettingSection title={t('settingsPage.outgoingHooks')} desc={t('settingsPage.outgoingHooksDesc')}>
          <div style={{ display: 'flex', justifyContent: 'flex-end', marginBottom: 12 }}>
            <Button onClick={() => openOutboundModal()} disabled={readOnly}>
              {t('settingsPage.addOutgoingHook')}
            </Button>
          </div>
          <Table<OutboundWebhook>
            rowKey="id"
            size="small"
            loading={loading}
            pagination={false}
            dataSource={outboundHooks}
            columns={outboundColumns}
          />
        </SettingSection>

        <SettingSection title={t('settingsPage.incomingHooks')} desc={t('settingsPage.incomingHooksDesc')}>
          <div style={{ display: 'flex', justifyContent: 'flex-end', marginBottom: 12 }}>
            <Button onClick={() => openInboundModal()} disabled={readOnly}>
              {t('settingsPage.addIncomingHook')}
            </Button>
          </div>
          <Table<InboundWebhook>
            rowKey="id"
            size="small"
            loading={loading}
            pagination={false}
            dataSource={inboundHooks}
            columns={inboundColumns}
          />
        </SettingSection>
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
        <Modal
          title={editingInbound ? t('settingsPage.editIncomingHook') : t('settingsPage.addIncomingHook')}
          open={inboundModalOpen}
          onCancel={() => {
            setInboundModalOpen(false);
            setEditingInbound(null);
            inboundForm.resetFields();
          }}
          onOk={() => void handleInboundSubmit()}
          okText={editingInbound ? t('common.save') : t('settingsPage.add')}
          okButtonProps={{ disabled: readOnly }}
        >
          <Form form={inboundForm} layout="vertical" disabled={readOnly}>
            <Form.Item label={t('settingsPage.name')} name="name" rules={buildHookNameRules(t)}>
              <Input placeholder="hook-name" />
            </Form.Item>
            <Form.Item label={t('settingsPage.displayName')} name="display_name" rules={[{ required: true }]}>
              <Input />
            </Form.Item>
            <Form.Item label={t('settingsPage.requireApiKey')} name="require_api_key" valuePropName="checked">
              <Switch />
            </Form.Item>
          </Form>
        </Modal>
      </Space>
    </>
  );
}
