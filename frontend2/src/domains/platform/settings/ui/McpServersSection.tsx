/**
 * McpServersSection — state-full блок MCP Servers.
 * UI держит форму-конструктор, useMcpServers инкапсулирует API-вызовы,
 * lib/mcpConfigBuilder отвечает за преобразование формы в backend config.
 */

import { useEffect, useRef, useState, type ReactNode } from 'react';
import { Button, Col, Form, Input, Modal, Row, Select, Space, Switch, Table, Tag, Typography } from 'antd';
import { DeleteOutlined, PlusOutlined } from '@ant-design/icons';
import type { ColumnsType } from 'antd/es/table';
import { HeaderActionsPortal } from '@app/shell';
import { isFormValidationError } from '@shared/index';
import { useMcpServers } from '../hooks';
import {
  DEFAULT_MCP_FORM_VALUES,
  buildMcpConfigFromForm,
  mcpConfigToFormValues,
} from '../lib';
import type { McpNamedValueFormEntry, McpServer, McpServerFormValues, McpServerPreviewMode } from '../model';
import { SettingSection } from './SettingSection';

const { Text } = Typography;
const MCP_CONNECTION_TYPE_OPTIONS = [
  { value: 'LOCAL_COMMAND', label: 'STDIO' },
  { value: 'REMOTE_ENDPOINT', label: 'HTTP' },
];
const MCP_PREVIEW_MODE_OPTIONS: { value: McpServerPreviewMode; label: string }[] = [
  { value: 'DEFAULT', label: 'Default config' },
  { value: 'codex', label: 'Codex' },
  { value: 'qwen', label: 'Qwen' },
  { value: 'gigacode', label: 'Gigacode' },
  { value: 'claude', label: 'Claude' },
];

interface McpServersSectionProps {
  readOnly: boolean;
}

export function McpServersSection({ readOnly }: McpServersSectionProps): JSX.Element {
  const { servers, loading, saving, submit, renderPreview, toggleEnabled, remove } = useMcpServers();
  const [form] = Form.useForm<McpServerFormValues>();
  const [modalOpen, setModalOpen] = useState(false);
  const [editing, setEditing] = useState<McpServer | null>(null);
  const [jsonPreview, setJsonPreview] = useState(JSON.stringify(buildMcpConfigFromForm(DEFAULT_MCP_FORM_VALUES), null, 2));
  const [jsonPreviewError, setJsonPreviewError] = useState<string | null>(null);
  const [previewMode, setPreviewMode] = useState<McpServerPreviewMode>('DEFAULT');
  const [agentPreview, setAgentPreview] = useState({ path: '', content: '', format: '' });
  const [agentPreviewLoading, setAgentPreviewLoading] = useState(false);
  const [agentPreviewError, setAgentPreviewError] = useState<string | null>(null);
  const applyingJsonPreviewRef = useRef(false);
  const connectionType = Form.useWatch('connection_type', form) || 'LOCAL_COMMAND';
  const authType = Form.useWatch('auth_type', form) || 'NONE';
  const serverName = Form.useWatch('canonical_name', form) || '';

  const openModal = (server: McpServer | null = null): void => {
    setEditing(server);
    const values = mcpConfigToFormValues(server);
    form.setFieldsValue(values);
    setJsonPreview(JSON.stringify(buildMcpConfigFromForm(values), null, 2));
    setJsonPreviewError(null);
    setPreviewMode('DEFAULT');
    setAgentPreview({ path: '', content: '', format: '' });
    setAgentPreviewError(null);
    setModalOpen(true);
  };

  const closeModal = (): void => {
    setModalOpen(false);
    setEditing(null);
    setJsonPreviewError(null);
    setPreviewMode('DEFAULT');
    setAgentPreview({ path: '', content: '', format: '' });
    setAgentPreviewError(null);
    setAgentPreviewLoading(false);
    form.resetFields();
  };

  const handleOk = async (): Promise<void> => {
    try {
      if (jsonPreviewError) {
        return;
      }
      const values = await form.validateFields();
      await submit(values, editing);
      closeModal();
    } catch (err) {
      if (isFormValidationError(err)) return;
      // Toast для ошибки сохранения уже показан в submit(); проглатываем,
      // чтобы не получить unhandled promise rejection.
    }
  };

  const handlePreviewChange = (text: string): void => {
    setJsonPreview(text);
    try {
      const parsed = JSON.parse(text);
      applyingJsonPreviewRef.current = true;
      form.setFieldsValue(mcpConfigToFormValues({ config: parsed }));
      applyingJsonPreviewRef.current = false;
      setJsonPreviewError(null);
    } catch {
      applyingJsonPreviewRef.current = false;
      setJsonPreviewError('Preview must be valid JSON to update the form.');
    }
  };

  useEffect(() => {
    if (!modalOpen || previewMode === 'DEFAULT') {
      setAgentPreviewLoading(false);
      setAgentPreviewError(null);
      return;
    }
    const canonicalName = serverName.trim();
    if (!canonicalName) {
      setAgentPreview({ path: '', content: '', format: '' });
      setAgentPreviewError('Enter server name to render agent preview.');
      setAgentPreviewLoading(false);
      return;
    }
    let parsedConfig: unknown;
    try {
      parsedConfig = JSON.parse(jsonPreview);
    } catch {
      setAgentPreview({ path: '', content: '', format: '' });
      setAgentPreviewError('Default config must be valid JSON to render agent preview.');
      setAgentPreviewLoading(false);
      return;
    }
    let cancelled = false;
    setAgentPreviewLoading(true);
    setAgentPreviewError(null);
    void renderPreview({
      coding_agent: previewMode,
      canonical_name: canonicalName,
      config: parsedConfig,
    }).then((preview) => {
      if (cancelled) return;
      setAgentPreview({
        path: preview.path || '',
        content: preview.content || '',
        format: preview.format || '',
      });
    }).catch((err) => {
      if (cancelled) return;
      setAgentPreview({ path: '', content: '', format: '' });
      setAgentPreviewError(err instanceof Error ? err.message : 'Failed to render MCP preview');
    }).finally(() => {
      if (!cancelled) {
        setAgentPreviewLoading(false);
      }
    });
    return () => {
      cancelled = true;
    };
  }, [jsonPreview, modalOpen, previewMode, renderPreview, serverName]);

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
      title: 'Server name',
      dataIndex: 'canonical_name',
      align: 'center',
      render: (value: string) => <Text strong>{value}</Text>,
    },
    {
      title: 'Connection type',
      dataIndex: 'transport',
      width: 150,
      align: 'center',
      render: (value: string) => <Tag>{value}</Tag>,
    },
    {
      title: 'Command / endpoint',
      align: 'center',
      render: (_value: unknown, row: McpServer) => {
        const value = formatCommandOrEndpoint(row);
        return value ? <Text code>{value}</Text> : <Text type="secondary">None</Text>;
      },
    },
    {
      title: 'Description',
      dataIndex: 'description',
      align: 'center',
      render: (value?: string) => value ? <Text>{value}</Text> : <Text type="secondary">None</Text>,
    },
    {
      title: 'Enabled',
      dataIndex: 'enabled',
      width: 100,
      align: 'center',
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
      align: 'center',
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
      <HeaderActionsPortal>
        <div className="page-header page-header-controls">
          <Button onClick={() => openModal()} disabled={readOnly}>
            Add MCP server
          </Button>
        </div>
      </HeaderActionsPortal>

      <SettingSection
        title="Server Definitions"
        desc="Each AI node may reference these by canonical name through mcp_refs."
        last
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
        okButtonProps={{ disabled: readOnly || Boolean(jsonPreviewError) }}
        width={1160}
      >
        <Form<McpServerFormValues>
          form={form}
          layout="vertical"
          disabled={readOnly}
          initialValues={DEFAULT_MCP_FORM_VALUES}
          onValuesChange={(_, allValues) => {
            if (applyingJsonPreviewRef.current) {
              return;
            }
            setJsonPreview(JSON.stringify(buildMcpConfigFromForm(allValues), null, 2));
            setJsonPreviewError(null);
          }}
        >
          <div className="mcp-builder-form-grid">
            <div className="mcp-builder-constructor" data-testid="mcp-modal-constructor">
              <Row gutter={16}>
                <Col xs={24} md={12}>
                  <Form.Item
                    label="Server name"
                    name="canonical_name"
                    rules={[
                      { required: true, message: 'Enter server name' },
                      { pattern: /^[a-z0-9](?:[a-z0-9_-]*[a-z0-9])?$/, message: 'Use lowercase letters, digits, "-" or "_"' },
                    ]}
                  >
                    <Input placeholder="github" />
                  </Form.Item>
                </Col>
                <Col xs={24} md={12}>
                  <Form.Item label="Connection type" name="connection_type" rules={[{ required: true }]}>
                    <Select options={MCP_CONNECTION_TYPE_OPTIONS} />
                  </Form.Item>
                </Col>
              </Row>
              <Form.Item label="Description" name="description">
                <Input placeholder="Repository and issue context" />
              </Form.Item>
              {connectionType === 'LOCAL_COMMAND' && (
                <>
                  <Row gutter={16}>
                    <Col xs={24} md={12}>
                      <Form.Item label="Command" name="command" rules={[{ required: true, message: 'Enter command' }]}>
                        <Input placeholder="npx" />
                      </Form.Item>
                    </Col>
                    <Col xs={24} md={12}>
                      <Form.Item label="Working directory" name="cwd">
                        <Input placeholder="${PROJECT_ROOT}" />
                      </Form.Item>
                    </Col>
                  </Row>
                  <McpArgumentsEditor />
                  <McpNamedValuesEditor title="Environment" name="environment" valueLabel="Value" addLabel="Add env" testId="mcp-environment-section" />
                  <McpCustomFieldsEditor />
                </>
              )}
              {connectionType === 'REMOTE_ENDPOINT' && (
                <>
                  <Form.Item label="Endpoint URL" name="url" rules={[{ required: true, message: 'Enter endpoint URL' }]}>
                    <Input placeholder="https://mcp.example.com/mcp" />
                  </Form.Item>
                  <Form.Item label="Authentication" name="auth_type">
                    <Select
                      options={[
                        { value: 'NONE', label: 'No auth' },
                        { value: 'BEARER', label: 'Bearer token' },
                      ]}
                    />
                  </Form.Item>
                  {authType === 'BEARER' && (
                    <Form.Item label="Bearer token" name="auth_token">
                      <Input.Password placeholder={form.getFieldValue('auth_secret_id') ? 'Configured' : 'Token value'} visibilityToggle={false} />
                    </Form.Item>
                  )}
                  <McpNamedValuesEditor title="Headers" name="headers" valueLabel="Header value" addLabel="Add header" testId="mcp-headers-section" />
                  <McpCustomFieldsEditor />
                </>
              )}
            </div>
            <div className="mcp-builder-preview" data-testid="mcp-modal-preview">
              <div className="mcp-builder-preview-title">Generated config preview</div>
              <Form.Item label="Preview mode" className="mcp-builder-preview-mode">
                <Select
                  aria-label="Preview mode"
                  value={previewMode}
                  options={MCP_PREVIEW_MODE_OPTIONS}
                  onChange={(value) => setPreviewMode(value)}
                />
              </Form.Item>
              {previewMode === 'DEFAULT' ? (
                <>
                  <McpJsonPreviewEditor value={jsonPreview} onChange={handlePreviewChange} />
                  {jsonPreviewError ? <Text type="danger">{jsonPreviewError}</Text> : null}
                </>
              ) : (
                <>
                  {agentPreview.path ? <Text code>{agentPreview.path}</Text> : null}
                  <McpJsonPreviewEditor
                    value={agentPreviewLoading ? 'Rendering preview...' : agentPreview.content}
                    onChange={() => undefined}
                    ariaLabel="Generated config preview"
                    readOnly
                  />
                  {agentPreviewError ? <Text type="danger">{agentPreviewError}</Text> : null}
                </>
              )}
            </div>
          </div>
        </Form>
      </Modal>
    </>
  );
}

function formatCommandOrEndpoint(server: McpServer): string {
  const connection = connectionOf(server);
  if (isRemoteConnection(server)) {
    return textValue(connection.url);
  }
  const command = textValue(connection.command);
  const args = arrayValue(connection.args).map(textValue).filter(Boolean);
  return [command, ...args].filter(Boolean).join(' ');
}

function isRemoteConnection(server: McpServer): boolean {
  const type = textValue(connectionOf(server).type).toUpperCase();
  if (type) {
    return type === 'REMOTE_ENDPOINT';
  }
  return server.transport === 'HTTP';
}

function connectionOf(server: McpServer): Record<string, unknown> {
  return asRecord(asRecord(server.config).connection);
}

function asRecord(value: unknown): Record<string, unknown> {
  return value && typeof value === 'object' && !Array.isArray(value) ? value as Record<string, unknown> : {};
}

function arrayValue(value: unknown): unknown[] {
  return Array.isArray(value) ? value : [];
}

function textValue(value: unknown): string {
  return typeof value === 'string' ? value : '';
}

function McpArgumentsEditor(): JSX.Element {
  return (
    <Form.List name="arguments">
      {(fields, { add, remove }) => (
        <McpInlineSection
          title="Arguments"
          addLabel="Add argument"
          onAdd={() => add({ value: '' })}
          testId="mcp-arguments-section"
          emptyText="No arguments"
        >
          {fields.map(({ key, name: fieldName, ...restField }) => (
            <div key={key} className="mcp-inline-row mcp-inline-row--single">
              <div className="mcp-inline-cell">
                <Form.Item {...restField} name={[fieldName, 'value']} noStyle>
                  <Input placeholder="-y" />
                </Form.Item>
              </div>
              <Button className="mcp-inline-row-remove" aria-label="Remove argument" icon={<DeleteOutlined />} size="small" danger onClick={() => remove(fieldName)} />
            </div>
          ))}
        </McpInlineSection>
      )}
    </Form.List>
  );
}

function McpJsonPreviewEditor({
  value,
  onChange,
  ariaLabel = 'Generated JSON preview',
  readOnly = false,
}: {
  value: string;
  onChange: (value: string) => void;
  ariaLabel?: string;
  readOnly?: boolean;
}): JSX.Element {
  const lineCount = Math.max(1, String(value || '').split('\n').length);
  const lineNumbersRef = useRef<HTMLDivElement | null>(null);
  const lineNumbers = Array.from({ length: lineCount }, (_, index) => index + 1);

  return (
    <div className="mcp-json-preview-editor-wrap">
      <div className="mcp-json-preview-line-numbers" data-testid="mcp-json-preview-line-numbers" aria-hidden="true" ref={lineNumbersRef}>
        {lineNumbers.map((line) => <div key={line}>{line}</div>)}
      </div>
      <Input.TextArea
        aria-label={ariaLabel}
        readOnly={readOnly}
        value={value}
        autoSize={{ minRows: 22 }}
        className="mcp-builder-preview-editor"
        onScroll={(event) => {
          if (lineNumbersRef.current) {
            lineNumbersRef.current.scrollTop = event.currentTarget.scrollTop;
          }
        }}
        onChange={(event) => {
          if (!readOnly) {
            onChange(event.target.value);
          }
        }}
      />
    </div>
  );
}

function McpCustomFieldsEditor(): JSX.Element {
  return (
    <McpNamedValuesEditor
      title="Custom fields"
      name="custom_fields"
      valueLabel="Value"
      addLabel="Add field"
      testId="mcp-custom-fields-section"
      plainOnly
    />
  );
}

function McpNamedValuesEditor({
  title,
  name,
  valueLabel,
  addLabel,
  testId,
  plainOnly = false,
}: {
  title: string;
  name: 'environment' | 'headers' | 'custom_fields';
  valueLabel: string;
  addLabel: string;
  testId: string;
  plainOnly?: boolean;
}): JSX.Element {
  return (
    <Form.List name={name}>
      {(fields, { add, remove }) => (
        <McpInlineSection
          title={title}
          addLabel={addLabel}
          onAdd={() => add({ kind: 'PLAIN' } satisfies Partial<McpNamedValueFormEntry>)}
          testId={testId}
          emptyText="No entries"
        >
          {fields.map(({ key, name: fieldName, ...restField }) => (
            <div key={key} className={`mcp-inline-row ${plainOnly ? 'mcp-inline-row--custom' : 'mcp-inline-row--named'}`}>
              <div className="mcp-inline-cell mcp-inline-cell-name">
                <Form.Item {...restField} name={[fieldName, 'name']} rules={[{ required: true, message: 'Name required' }]} noStyle>
                  <Input placeholder={name === 'headers' ? 'X-Api-Key' : name === 'custom_fields' ? 'timeout' : 'GITHUB_TOKEN'} />
                </Form.Item>
              </div>
              {!plainOnly && (
                <div className="mcp-inline-cell mcp-inline-cell-kind">
                  <Form.Item {...restField} name={[fieldName, 'kind']} noStyle>
                    <Select
                      options={[
                        { value: 'PLAIN', label: 'Plain' },
                        { value: 'SECRET', label: 'Secret' },
                      ]}
                    />
                  </Form.Item>
                </div>
              )}
              <div className="mcp-inline-cell mcp-inline-cell-value">
                <Form.Item shouldUpdate noStyle>
                  {({ getFieldValue }) => {
                    const kind = plainOnly ? 'PLAIN' : getFieldValue([name, fieldName, 'kind']) || 'PLAIN';
                    return (
                      <Form.Item {...restField} name={[fieldName, 'value']} noStyle>
                        {kind === 'SECRET'
                          ? <Input.Password placeholder="Secret value" visibilityToggle={false} />
                          : <Input placeholder={valueLabel} />}
                      </Form.Item>
                    );
                  }}
                </Form.Item>
              </div>
              <Button className="mcp-inline-row-remove" aria-label={`Remove ${title}`} icon={<DeleteOutlined />} size="small" danger onClick={() => remove(fieldName)} />
            </div>
          ))}
        </McpInlineSection>
      )}
    </Form.List>
  );
}

function McpInlineSection({
  title,
  addLabel,
  onAdd,
  testId,
  emptyText,
  children,
}: {
  title: string;
  addLabel: string;
  onAdd: () => void;
  testId: string;
  emptyText: string;
  children: ReactNode;
}): JSX.Element {
  const hasChildren = Array.isArray(children) ? children.length > 0 : Boolean(children);
  return (
    <section className="mcp-inline-section" data-testid={testId}>
      <div className="mcp-inline-section-header">
        <div className="mcp-inline-section-title">{title}</div>
        <Button size="small" icon={<PlusOutlined />} onClick={onAdd}>
          {addLabel}
        </Button>
      </div>
      <Space direction="vertical" style={{ width: '100%' }} size={8}>
        {hasChildren ? children : <Text type="secondary" className="mcp-inline-empty">{emptyText}</Text>}
      </Space>
    </section>
  );
}
