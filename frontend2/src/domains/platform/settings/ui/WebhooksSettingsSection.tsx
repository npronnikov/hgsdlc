/**
 * WebhooksSettingsSection — state-full блок Webhooks Settings.
 * Дословный порт из pages/Settings.jsx (функция WebhooksSection).
 * API-вызовы инкапсулированы в useWebhooks (lint rule: ui → hooks → api).
 */

import { useState } from 'react';
import { Button, Col, Form, Input, Modal, Row, Select, Space, Switch, Table, Tag } from 'antd';
import type { ColumnsType } from 'antd/es/table';
import { HeaderActionsPortal } from '@app/shell';
import { useWebhooks } from '../hooks';
import {
  HOOK_NAME_RULES,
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
    Modal.confirm({
      title: 'Delete outgoing hook?',
      content: `Hook "${record.name}" will be removed from the catalog.`,
      okText: 'Delete',
      okButtonProps: { danger: true },
      onOk: () => removeOutbound(record),
    });
  };

  const deleteInbound = (record: InboundWebhook): void => {
    Modal.confirm({
      title: 'Delete incoming hook?',
      content: `Hook "${record.name}" will stop accepting receiver calls.`,
      okText: 'Delete',
      okButtonProps: { danger: true },
      onOk: () => removeInbound(record),
    });
  };

  const outboundColumns: ColumnsType<OutboundWebhook> = [
    { title: 'Name', dataIndex: 'name' },
    { title: 'Event', dataIndex: 'event' },
    { title: 'Method', dataIndex: 'method' },
    { title: 'URL', dataIndex: 'url', ellipsis: true },
    { title: 'Header', dataIndex: 'header_name' },
    {
      title: 'Header value',
      render: (_value: unknown, row: OutboundWebhook) =>
        row.token_masked ? <Tag>masked</Tag> : '—',
    },
    {
      title: '',
      width: 140,
      render: (_value: unknown, row: OutboundWebhook) => (
        <Space size={6}>
          <Button size="small" onClick={() => openOutboundModal(row)} disabled={readOnly}>
            Edit
          </Button>
          <Button size="small" danger onClick={() => deleteOutbound(row)} disabled={readOnly}>
            Delete
          </Button>
        </Space>
      ),
    },
  ];

  const inboundColumns: ColumnsType<InboundWebhook> = [
    { title: 'Name', dataIndex: 'name' },
    { title: 'URL', dataIndex: 'inbound_url' },
    {
      title: 'Auth',
      render: (_value: unknown, row: InboundWebhook) =>
        row.require_api_key ? <Tag color="blue">API key</Tag> : <Tag>Public</Tag>,
    },
    {
      title: '',
      width: 140,
      render: (_value: unknown, row: InboundWebhook) => (
        <Space size={6}>
          <Button size="small" onClick={() => openInboundModal(row)} disabled={readOnly}>
            Edit
          </Button>
          <Button size="small" danger onClick={() => deleteInbound(row)} disabled={readOnly}>
            Delete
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
            Save
          </Button>
        </div>
      </HeaderActionsPortal>
      <Space direction="vertical" size={16} style={{ width: '100%' }}>
        <SettingSection title="Settings" desc="Global webhook switches.">
          <SettingRow label="Inbound hook" hint="If off, incoming webhook calls are rejected.">
            <Switch
              checked={settings.inbound_enabled}
              onChange={(checked) =>
                setSettings((current) => ({ ...current, inbound_enabled: checked }))
              }
              disabled={readOnly}
            />
          </SettingRow>
          <SettingRow
            label="Outbound hook"
            hint="If off, run events are not sent to configured outbound hooks."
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

        <SettingSection title="Outgoing hooks" desc="Run events sent to external URLs.">
          <div style={{ display: 'flex', justifyContent: 'flex-end', marginBottom: 12 }}>
            <Button onClick={() => openOutboundModal()} disabled={readOnly}>
              Add outgoing hook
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

        <SettingSection title="Incoming hooks" desc="Receiver URLs for CI systems.">
          <div style={{ display: 'flex', justifyContent: 'flex-end', marginBottom: 12 }}>
            <Button onClick={() => openInboundModal()} disabled={readOnly}>
              Add incoming hook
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
          title={editingOutbound ? 'Edit outgoing hook' : 'Add outgoing hook'}
          open={outboundModalOpen}
          onCancel={() => {
            setOutboundModalOpen(false);
            setEditingOutbound(null);
            outboundForm.resetFields();
          }}
          onOk={() => void handleOutboundSubmit()}
          okText={editingOutbound ? 'Save' : 'Add'}
          okButtonProps={{ disabled: readOnly }}
        >
          <Form form={outboundForm} layout="vertical" disabled={readOnly}>
            <Form.Item label="Name" name="name" rules={[...HOOK_NAME_RULES]}>
              <Input placeholder="hook-name" />
            </Form.Item>
            <Form.Item label="Display name" name="display_name" rules={[{ required: true }]}>
              <Input />
            </Form.Item>
            <Row gutter={16}>
              <Col xs={24} md={12}>
                <Form.Item label="Event" name="event" rules={[{ required: true }]}>
                  <Select
                    options={OUTBOUND_EVENT_OPTIONS.map((value) => ({ value, label: value }))}
                  />
                </Form.Item>
              </Col>
              <Col xs={24} md={12}>
                <Form.Item label="Method" name="method" rules={[{ required: true }]}>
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
                <Form.Item label="Header name" name="header_name">
                  <Input placeholder="Authorization" />
                </Form.Item>
              </Col>
              <Col xs={24} md={12}>
                <Form.Item
                  label="Header value"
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
                        return Promise.reject(new Error('Enter header value when header name is set'));
                      },
                    }),
                  ]}
                >
                  <Input.Password
                    placeholder={
                      editingOutbound?.token_masked ? 'Leave empty to clear header value' : ''
                    }
                  />
                </Form.Item>
              </Col>
            </Row>
          </Form>
        </Modal>
        <Modal
          title={editingInbound ? 'Edit incoming hook' : 'Add incoming hook'}
          open={inboundModalOpen}
          onCancel={() => {
            setInboundModalOpen(false);
            setEditingInbound(null);
            inboundForm.resetFields();
          }}
          onOk={() => void handleInboundSubmit()}
          okText={editingInbound ? 'Save' : 'Add'}
          okButtonProps={{ disabled: readOnly }}
        >
          <Form form={inboundForm} layout="vertical" disabled={readOnly}>
            <Form.Item label="Name" name="name" rules={[...HOOK_NAME_RULES]}>
              <Input placeholder="hook-name" />
            </Form.Item>
            <Form.Item label="Display name" name="display_name" rules={[{ required: true }]}>
              <Input />
            </Form.Item>
            <Form.Item label="Require API key" name="require_api_key" valuePropName="checked">
              <Switch />
            </Form.Item>
          </Form>
        </Modal>
      </Space>
    </>
  );
}
