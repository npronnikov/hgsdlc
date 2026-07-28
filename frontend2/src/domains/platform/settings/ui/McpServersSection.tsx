/**
 * McpServersSection — state-full блок MCP Servers.
 * Дословный порт из pages/Settings.jsx (функция McpServersSection).
 * API-вызовы инкапсулированы в useMcpServers (lint rule: ui → hooks → api).
 */

import { useState } from 'react';
import { Button, Col, Form, Input, Modal, Row, Select, Space, Switch, Table, Tag, Typography } from 'antd';
import type { ColumnsType } from 'antd/es/table';
import Editor from '@monaco-editor/react';
import { configureMonacoThemes, isFormValidationError } from '@shared/index';
import { useMcpServers } from '../hooks';
import {
  BASE_EDITOR_OPTIONS,
  MCP_CANONICAL_NAME_RULES,
  MCP_TRANSPORT_OPTIONS,
  defaultMcpConfigTemplate,
  formatMcpConfigJson,
} from '../lib';
import type { McpServer, McpServerFormValues, McpTransport } from '../model';
import { SettingSection } from './SettingSection';

const { Text } = Typography;

interface McpServersSectionProps {
  readOnly: boolean;
  monacoTheme: string;
}

export function McpServersSection({ readOnly, monacoTheme }: McpServersSectionProps): JSX.Element {
  const { servers, loading, saving, submit, toggleEnabled, remove } = useMcpServers();
  const [form] = Form.useForm<McpServerFormValues>();
  const [modalOpen, setModalOpen] = useState(false);
  const [editing, setEditing] = useState<McpServer | null>(null);
  const transportValue = (Form.useWatch('transport', form) || 'STDIO') as McpTransport;

  const openModal = (server: McpServer | null = null): void => {
    setEditing(server);
    form.setFieldsValue({
      canonical_name: server?.canonical_name || '',
      description: server?.description || '',
      enabled: server?.enabled ?? true,
      transport: server?.transport || 'STDIO',
      config_json: formatMcpConfigJson(server?.config, server?.transport || 'STDIO'),
    });
    setModalOpen(true);
  };

  const closeModal = (): void => {
    setModalOpen(false);
    setEditing(null);
    form.resetFields();
  };

  const handleOk = async (): Promise<void> => {
    try {
      const values = await form.validateFields();
      await submit(values, editing);
      form.resetFields();
      setModalOpen(false);
      setEditing(null);
    } catch (err) {
      if (isFormValidationError(err)) return;
      // Toast для ошибки сохранения уже показан в submit(); проглатываем,
      // чтобы не получить unhandled promise rejection.
    }
  };

  const confirmDelete = (server: McpServer): void => {
    Modal.confirm({
      title: 'Delete MCP server?',
      content: server.canonical_name,
      okText: 'Delete',
      okButtonProps: { danger: true },
      onOk: () => remove(server),
    });
  };

  const columns: ColumnsType<McpServer> = [
    {
      title: 'Name',
      dataIndex: 'canonical_name',
      render: (value: string, row: McpServer) => (
        <Space direction="vertical" size={0}>
          <Text strong>{value}</Text>
          {row.description ? <Text type="secondary">{row.description}</Text> : null}
        </Space>
      ),
    },
    {
      title: 'Transport',
      dataIndex: 'transport',
      width: 110,
      render: (value: string) => <Tag>{value}</Tag>,
    },
    {
      title: 'Required env',
      dataIndex: 'required_env',
      render: (items: string[] = []) => (
        <Space size={[4, 4]} wrap>
          {items.length === 0 ? (
            <Text type="secondary">None</Text>
          ) : (
            items.map((item) => <Tag key={item}>{item}</Tag>)
          )}
        </Space>
      ),
    },
    {
      title: 'Enabled',
      dataIndex: 'enabled',
      width: 100,
      render: (enabled: boolean, row: McpServer) => (
        <Switch
          checked={enabled}
          onChange={(checked) => void toggleEnabled(row, checked)}
          disabled={readOnly}
        />
      ),
    },
    {
      title: '',
      width: 150,
      render: (_value: unknown, row: McpServer) => (
        <Space size={6}>
          <Button size="small" onClick={() => openModal(row)} disabled={readOnly}>
            Edit
          </Button>
          <Button size="small" danger onClick={() => confirmDelete(row)} disabled={readOnly}>
            Delete
          </Button>
        </Space>
      ),
    },
  ];

  return (
    <>
      <SettingSection
        title="Server Definitions"
        desc="Each AI node may reference these by canonical name through mcp_refs."
        last
        extra={
          <Button type="primary" onClick={() => openModal()} disabled={readOnly}>
            Add MCP server
          </Button>
        }
      >
        <Table<McpServer>
          rowKey="id"
          size="small"
          loading={loading}
          pagination={false}
          dataSource={servers}
          columns={columns}
        />
      </SettingSection>

      <Modal
        title={editing ? 'Edit MCP server' : 'Add MCP server'}
        open={modalOpen}
        onCancel={closeModal}
        onOk={() => void handleOk()}
        okText={editing ? 'Save' : 'Add'}
        confirmLoading={saving}
        okButtonProps={{ disabled: readOnly }}
        width={760}
      >
        <Form
          form={form}
          layout="vertical"
          disabled={readOnly}
          initialValues={{
            enabled: true,
            transport: 'STDIO' as McpTransport,
            config_json: defaultMcpConfigTemplate('STDIO'),
          }}
        >
          <Row gutter={16}>
            <Col xs={24} md={12}>
              <Form.Item
                label="Canonical name"
                name="canonical_name"
                rules={[...MCP_CANONICAL_NAME_RULES]}
              >
                <Input placeholder="github" />
              </Form.Item>
            </Col>
            <Col xs={24} md={12}>
              <Form.Item label="Transport" name="transport" rules={[{ required: true }]}>
                <Select
                  options={MCP_TRANSPORT_OPTIONS.map((option) => ({
                    value: option.value,
                    label: option.label,
                  }))}
                  onChange={(value: string) => {
                    if (!editing) {
                      form.setFieldValue('config_json', defaultMcpConfigTemplate(value as McpTransport));
                    }
                  }}
                />
              </Form.Item>
            </Col>
          </Row>
          <Form.Item label="Description" name="description">
            <Input placeholder="Repository and issue context" />
          </Form.Item>
          <Form.Item label="Enabled" name="enabled" valuePropName="checked">
            <Switch />
          </Form.Item>
          <Form.Item
            label="Config JSON"
            name="config_json"
            trigger="onChange"
            getValueFromEvent={(value: unknown) => (value ?? '') as string}
            getValueProps={(value: unknown) => ({
              value: (value ?? defaultMcpConfigTemplate(transportValue)) as string,
            })}
            rules={[
              { required: true, message: 'Enter config JSON' },
              {
                validator: (_rule, value: unknown) => {
                  const text = typeof value === 'string' ? value : '';
                  try {
                    JSON.parse(text || '{}');
                    return Promise.resolve();
                  } catch {
                    return Promise.reject(new Error('Config must be valid JSON'));
                  }
                },
              },
            ]}
          >
            <Editor
              height="240px"
              language="json"
              beforeMount={configureMonacoThemes}
              theme={monacoTheme}
              options={{ ...BASE_EDITOR_OPTIONS, readOnly }}
            />
          </Form.Item>
        </Form>
      </Modal>
    </>
  );
}
