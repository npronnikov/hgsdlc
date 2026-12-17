/**
 * McpServersSection — state-full блок MCP Servers.
 * UI держит форму-конструктор, useMcpServers инкапсулирует API-вызовы,
 * lib/mcpConfigBuilder отвечает за преобразование формы в backend config.
 */

import { usePermissionModal } from '@shared/rbac/PermissionModal';
import { useEffect, useRef, useState, type ReactNode } from 'react';
import { Button, Col, Form, Input, Modal, Row, Select, Space, Switch, Table, Tag, Typography } from 'antd';
import { DeleteOutlined, PlusOutlined } from '@ant-design/icons';
import type { ColumnsType } from 'antd/es/table';
import { useTranslation } from 'react-i18next';
import { isFormValidationError } from '@shared/index';
import { useMcpServers } from '../hooks';
import {
  DEFAULT_MCP_FORM_VALUES,
  MCP_SECRET_MASK,
  McpCustomFieldError,
  buildMcpConfigFromForm,
  buildMcpDraft,
  mcpConfigToFormValues,
} from '../lib';
import type { McpNamedValueFormEntry, McpServer, McpServerFormValues, McpServerPreviewMode } from '../model';
import { SettingSection } from './SettingSection';
import { McpDiagnosticsPanel } from './McpDiagnosticsPanel';

const { Text } = Typography;
const MCP_CONNECTION_TYPE_OPTIONS = [
  { value: 'LOCAL_COMMAND', label: 'STDIO' },
  { value: 'REMOTE_ENDPOINT', label: 'HTTP' },
];

interface McpServersSectionProps {
  readOnly: boolean;
  projectId?: string;
  canDiagnoseStdio?: boolean;
}

export function McpServersSection({ readOnly, projectId, canDiagnoseStdio = !projectId && !readOnly }: McpServersSectionProps): JSX.Element {
  const modal = usePermissionModal(!readOnly);
  const { t } = useTranslation();
  const { servers, loading, saving, submit, renderPreview, toggleEnabled, remove, diagnostics } = useMcpServers(projectId);
  const inherited = (server: McpServer): boolean => Boolean(projectId && server.scope === 'GLOBAL');
  const mcpPreviewModeOptions: { value: McpServerPreviewMode; label: string }[] = [
    { value: 'DEFAULT', label: t('settingsPage.defaultConfig') },
    { value: 'codex', label: 'Codex' },
    { value: 'qwen', label: 'Qwen' },
    { value: 'gigacode', label: 'Gigacode' },
    { value: 'claude', label: 'Claude' },
  ];
  const [form] = Form.useForm<McpServerFormValues>();
  const [modalOpen, setModalOpen] = useState(false);
  const [editing, setEditing] = useState<McpServer | null>(null);
  const [draft, setDraft] = useState(() => buildMcpDraft(buildMcpConfigFromForm()));
  const [customFieldError, setCustomFieldError] = useState<string | null>(null);
  const invalidJson = draft.config === undefined;
  const jsonPreviewError = invalidJson ? t('settingsPage.previewMustBeValidJson')
    : draft.incompatibleField ? t('settingsPage.incompatibleMcpField', { name: draft.incompatibleField }) : customFieldError;
  const formReadOnly = readOnly || Boolean(editing && inherited(editing));
  const [previewMode, setPreviewMode] = useState<McpServerPreviewMode>('DEFAULT');
  const [agentPreview, setAgentPreview] = useState({ path: '', content: '', format: '' });
  const [agentPreviewLoading, setAgentPreviewLoading] = useState(false);
  const [agentPreviewError, setAgentPreviewError] = useState<string | null>(null);
  const connectionType = Form.useWatch('connection_type', form) || 'LOCAL_COMMAND';
  const stdioRestricted = connectionType === 'LOCAL_COMMAND' && !canDiagnoseStdio;
  const { url, httpUrl } = asRecord(asRecord(draft.config).connection);
  const ambiguous = httpUrl !== undefined && httpUrl !== url;
  // Old records with two endpoints still allow a description-only edit.
  const saveDisabled = formReadOnly || Boolean(jsonPreviewError)
    || (ambiguous && JSON.stringify(draft.config) !== JSON.stringify(editing?.config));
  const checkDisabled = saveDisabled || stdioRestricted || ambiguous;
  const authType = Form.useWatch('auth_type', form) || 'NONE';
  const serverName = Form.useWatch('canonical_name', form) || '';

  const openModal = (server: McpServer | null = null): void => {
    diagnostics.invalidate();
    setEditing(server);
    const initial = buildMcpDraft(server?.config ? structuredClone(server.config) : buildMcpConfigFromForm());
    form.setFieldsValue(mcpConfigToFormValues({ ...server, config: initial.config }));
    setDraft(initial);
    setCustomFieldError(null);
    setPreviewMode('DEFAULT');
    setAgentPreview({ path: '', content: '', format: '' });
    setAgentPreviewError(null);
    setModalOpen(true);
  };

  const closeModal = (): void => {
    diagnostics.invalidate();
    setModalOpen(false);
    setEditing(null);
    setCustomFieldError(null);
    setPreviewMode('DEFAULT');
    setAgentPreview({ path: '', content: '', format: '' });
    setAgentPreviewError(null);
    setAgentPreviewLoading(false);
    form.resetFields();
  };

  const handleOk = async (): Promise<void> => {
    try {
      if (saveDisabled) return;
      const values = await form.validateFields();
      await submit(values, draft.config, editing);
      closeModal();
    } catch (err) {
      if (isFormValidationError(err)) return;
      // Toast для ошибки сохранения уже показан в submit(); проглатываем,
      // чтобы не получить unhandled promise rejection.
    }
  };

  const handlePreviewChange = (text: string): void => {
    diagnostics.invalidate();
    setCustomFieldError(null);
    let config: unknown;
    try {
      config = JSON.parse(text);
    } catch {
      // Never rebuild an unfinished edit from the previous endpoint and a new credential.
      setDraft(buildMcpDraft(undefined, text));
      return;
    }
    const next = buildMcpDraft(config, text);
    setDraft(next);
    syncConstructor(next.config);
  };

  const syncConstructor = (config: unknown): void => {
    const values = mcpConfigToFormValues({ config });
    form.setFieldsValue({
      ...values,
      ...form.getFieldsValue(['canonical_name', 'description']),
    });
  };

  const handleFormChange = (changed: Partial<McpServerFormValues>): void => {
    diagnostics.invalidate();
    if (invalidJson || Object.keys(changed).every(key => key === 'canonical_name' || key === 'description')) return;
    if (changed.auth_type === 'NONE') form.setFieldsValue({ auth_token: '', auth_secret_id: undefined });
    if ('auth_token' in changed) form.setFieldValue('auth_token_kind', 'SECRET');
    if (changed.connection_type && !draft.incompatibleField) {
      // Keep cwd with the inactive STDIO inputs while the HTTP form is visible.
      const { custom_fields, stdio_cwd }: McpServerFormValues = form.getFieldsValue(true);
      const fields = custom_fields.filter(field => field.name !== 'cwd');
      if (changed.connection_type === 'LOCAL_COMMAND' && stdio_cwd) fields.push(stdio_cwd);
      form.setFieldsValue({ custom_fields: fields, stdio_cwd: custom_fields.find(field => field.name === 'cwd') });
    }
    try {
      const next = buildMcpConfigFromForm(form.getFieldsValue(true), draft.config, changed);
      setDraft(buildMcpDraft(next));
      if (changed.connection_type && draft.incompatibleField) syncConstructor(next);
      if (changed.custom_fields || changed.connection_type) setCustomFieldError(null);
    } catch (error) {
      if (!(error instanceof McpCustomFieldError)) throw error;
      const key = error.reason === 'reserved' ? 'reservedMcpCustomField' : 'invalidMcpCustomFieldType';
      setCustomFieldError(t(`settingsPage.${key}`, { name: error.fieldName }));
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
      setAgentPreviewError(t('settingsPage.enterServerNameForPreview'));
      setAgentPreviewLoading(false);
      return;
    }
    if (jsonPreviewError) {
      setAgentPreview({ path: '', content: '', format: '' });
      setAgentPreviewError(jsonPreviewError);
      setAgentPreviewLoading(false);
      return;
    }
    let cancelled = false;
    setAgentPreviewLoading(true);
    setAgentPreviewError(null);
    void renderPreview({
      coding_agent: previewMode,
      canonical_name: canonicalName,
      config: draft.config,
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
      setAgentPreviewError(err instanceof Error ? err.message : t('settingsPage.failedToRenderMcpPreview'));
    }).finally(() => {
      if (!cancelled) {
        setAgentPreviewLoading(false);
      }
    });
    return () => {
      cancelled = true;
    };
  }, [draft.config, jsonPreviewError, modalOpen, previewMode, renderPreview, serverName, t]);

  const canApproveCheck = !formReadOnly && canDiagnoseStdio && diagnostics.result?.success === false
    && diagnostics.result.stage === 'APPROVAL' && diagnostics.result.approval_available
    && (diagnostics.result.agent === 'gigacode' || diagnostics.result.agent === 'qwen');
  const handleDiagnose = async (approve = false): Promise<void> => {
    if (approve && !canApproveCheck) return;
    if (checkDisabled) return;
    try {
      const values = await form.validateFields();
      await diagnostics.diagnose({
        canonical_name: values.canonical_name,
        config: draft.config,
        ...(editing ? { server_id: editing.id } : {}),
        ...(approve ? { approve_for_this_check: true } : {}),
      });
    } catch (err) {
      if (!isFormValidationError(err)) throw err;
    }
  };

  const confirmDelete = (server: McpServer): void => {
    modal.confirm({
      title: t('settingsPage.deleteMcpServerTitle'),
      content: server.canonical_name,
      okText: t('common.delete'),
      okButtonProps: { danger: true },
      onOk: () => remove(server),
    });
  };

  const columns: ColumnsType<McpServer> = [
    {
      title: t('settingsPage.serverName'),
      dataIndex: 'canonical_name',
      align: 'center',
      render: (value: string) => <Text strong>{value}</Text>,
    },
    ...(projectId ? [{
      title: t('projectSettings.mcpSource'),
      key: 'scope',
      render: (_value: unknown, row: McpServer) => (
        <Space>
          <Tag>{t(row.scope === 'GLOBAL' ? 'projectSettings.mcpGlobal' : 'projectSettings.mcpProject')}</Tag>
          {row.shadowed ? <Tag>{t('projectSettings.mcpOverridden')}</Tag> : null}
        </Space>
      ),
    } as ColumnsType<McpServer>[number]] : []),
    {
      title: t('settingsPage.connectionType'),
      dataIndex: 'transport',
      width: 150,
      align: 'center',
      render: (value: string) => <Tag>{value}</Tag>,
    },
    {
      title: t('settingsPage.commandOrEndpoint'),
      align: 'center',
      render: (_value: unknown, row: McpServer) => {
        const value = formatCommandOrEndpoint(row);
        return value ? <Text code>{value}</Text> : <Text type="secondary">{t('settingsPage.none')}</Text>;
      },
    },
    {
      title: t('settingsPage.description'),
      dataIndex: 'description',
      align: 'center',
      render: (value?: string) => value ? <Text>{value}</Text> : <Text type="secondary">{t('settingsPage.none')}</Text>,
    },
    {
      title: t('settingsPage.enabled'),
      dataIndex: 'enabled',
      width: 100,
      align: 'center',
      render: (enabled: boolean, row: McpServer) => (
        <Switch
          checked={enabled}
          onChange={(checked) => void toggleEnabled(row, checked)}
          disabled={readOnly || inherited(row)}
        />
      ),
    },
    {
      title: '',
      width: 150,
      align: 'center',
      render: (_value: unknown, row: McpServer) => (
        <Space size={6}>
          <Button size="small" onClick={() => openModal(row)} disabled={readOnly && !inherited(row)}>
            {t(inherited(row) ? 'projectSettings.mcpView' : 'common.edit')}
          </Button>
          <Button size="small" danger onClick={() => confirmDelete(row)} disabled={readOnly || inherited(row)}>
            {t('common.delete')}
          </Button>
        </Space>
      ),
    },
  ];

  return (
    <>
      <SettingSection
        title={t('settingsPage.serverDefinitions')}
        desc={t(projectId ? 'projectSettings.descMcp' : 'settingsPage.serverDefinitionsDesc')}
        extra={(
          <Button
            icon={<PlusOutlined />}
            aria-label={t('settingsPage.mcpServerCreateAction')}
            onClick={() => openModal()}
            disabled={readOnly}
          >
            {t('settingsPage.mcpServerCreateAction')}
          </Button>
        )}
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
        title={editing ? t('settingsPage.editMcpServer') : t('settingsPage.addMcpServer')}
        open={modalOpen}
        onCancel={closeModal}
        onOk={() => void handleOk()}
        okText={editing ? t('common.save') : t('settingsPage.add')}
        confirmLoading={saving}
        okButtonProps={{ disabled: saveDisabled }}
        width={1160}
      >
        <Form<McpServerFormValues>
          form={form}
          layout="vertical"
          disabled={formReadOnly || invalidJson}
          initialValues={DEFAULT_MCP_FORM_VALUES}
          onValuesChange={handleFormChange}
        >
          <Form.Item name="auth_secret_id" hidden><Input /></Form.Item>
          <div className="mcp-builder-form-grid">
            <div className="mcp-builder-constructor" data-testid="mcp-modal-constructor">
              <Row gutter={16}>
                <Col xs={24} md={12}>
                  <Form.Item
                    label={t('settingsPage.serverName')}
                    name="canonical_name"
                    rules={[
                      { required: true, message: t('settingsPage.enterServerName') },
                      { pattern: /^[a-z0-9](?:[a-z0-9_-]*[a-z0-9])?$/, message: t('settingsPage.lowercasePattern') },
                    ]}
                  >
                    <Input placeholder="github" />
                  </Form.Item>
                </Col>
                <Col xs={24} md={12}>
                  <Form.Item label={t('settingsPage.connectionType')} name="connection_type" rules={[{ required: true }]}>
                    <Select options={MCP_CONNECTION_TYPE_OPTIONS} />
                  </Form.Item>
                </Col>
              </Row>
              <Form.Item label={t('settingsPage.description')} name="description">
                <Input placeholder={t('settingsPage.repositoryIssueContextPlaceholder')} />
              </Form.Item>
              {connectionType === 'LOCAL_COMMAND' && (
                <>
                  <Form.Item label={t('settingsPage.command')} name="command" rules={[{ required: true, message: t('settingsPage.enterCommand') }]}>
                    <Input placeholder="npx" />
                  </Form.Item>
                  <McpArgumentsEditor />
                  <McpNamedValuesEditor title={t('settingsPage.environment')} name="environment" addLabel={t('settingsPage.addEnv')} testId="mcp-environment-section" />
                  <McpCustomFieldsEditor />
                </>
              )}
              {connectionType === 'REMOTE_ENDPOINT' && (
                <>
                  <Form.Item label={t('settingsPage.endpointUrl')} name="url" rules={[{ required: true, message: t('settingsPage.enterEndpointUrl') }]}>
                    <Input placeholder="https://mcp.example.com/mcp" />
                  </Form.Item>
                  <Form.Item label={t('settingsPage.authentication')} name="auth_type">
                    <Select
                      options={[
                        { value: 'NONE', label: t('settingsPage.noAuth') },
                        { value: 'BEARER', label: t('settingsPage.bearerToken') },
                      ]}
                    />
                  </Form.Item>
                  {authType === 'BEARER' && (
                    <Form.Item label={t('settingsPage.bearerToken')} name="auth_token">
                      <Input.Password placeholder={form.getFieldValue('auth_secret_id') ? t('settingsPage.configured') : t('settingsPage.tokenValue')} visibilityToggle={false} />
                    </Form.Item>
                  )}
                  <McpNamedValuesEditor title={t('settingsPage.headers')} name="headers" addLabel={t('settingsPage.addHeader')} testId="mcp-headers-section" />
                  <McpCustomFieldsEditor />
                </>
              )}
            </div>
            <div className="mcp-builder-preview" data-testid="mcp-modal-preview">
              <div className="mcp-builder-preview-title">{t('settingsPage.generatedConfigPreview')}</div>
              <Form.Item label={t('settingsPage.previewMode')} className="mcp-builder-preview-mode">
                <Select
                  aria-label={t('settingsPage.previewMode')}
                  value={previewMode}
                  options={mcpPreviewModeOptions}
                  onChange={(value) => setPreviewMode(value)}
                />
              </Form.Item>
              {previewMode === 'DEFAULT' ? (
                <>
                  <McpJsonPreviewEditor value={draft.text} onChange={handlePreviewChange} disabled={formReadOnly} />
                  {jsonPreviewError ? <Text type="danger">{jsonPreviewError}</Text> : null}
                </>
              ) : (
                <>
                  {agentPreview.path ? <Text code>{agentPreview.path}</Text> : null}
                  <McpJsonPreviewEditor
                    value={agentPreviewLoading ? t('settingsPage.renderingPreview') : agentPreview.content}
                    onChange={() => undefined}
                    ariaLabel={t('settingsPage.generatedConfigPreview')}
                    readOnly
                  />
                  {agentPreviewError ? <Text type="danger">{agentPreviewError}</Text> : null}
                </>
              )}
            </div>
          </div>
        </Form>
        {!formReadOnly && (
          <Space direction="vertical" style={{ width: '100%', marginTop: 16 }}>
            <Text type="secondary">{t('settingsPage.mcpDiagnosticHint')}</Text>
            {connectionType === 'LOCAL_COMMAND' && <Text type="secondary">{t('settingsPage.mcpDiagnosticWorkspace')}</Text>}
            {stdioRestricted && <Text>{t('settingsPage.mcpDiagnosticStdioAdmin')}</Text>}
            {ambiguous && <Text type="warning">{t('settingsPage.mcpDiagnosticReasons.AMBIGUOUS_URL')}</Text>}
            <Button
              onClick={() => void handleDiagnose()}
              loading={diagnostics.loading}
              disabled={checkDisabled}
            >
              {t('settingsPage.mcpDiagnosticCheck')}
            </Button>
            <McpDiagnosticsPanel result={diagnostics.result} administrator={canDiagnoseStdio} />
            {canApproveCheck && (
              <Button disabled={diagnostics.loading || Boolean(jsonPreviewError)} onClick={() => void handleDiagnose(true)}>
                {t('settingsPage.mcpDiagnosticApproveOnce')}
              </Button>
            )}
          </Space>
        )}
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
  const { t } = useTranslation();
  return (
    <Form.List name="arguments">
      {(fields, { add, remove }) => (
        <McpInlineSection
          title={t('settingsPage.arguments')}
          addLabel={t('settingsPage.addArgument')}
          onAdd={() => add({ value: '' })}
          testId="mcp-arguments-section"
          emptyText={t('settingsPage.noArguments')}
        >
          {fields.map(({ key, name: fieldName, ...restField }) => (
            <div key={key} className="mcp-inline-row mcp-inline-row--single">
              <div className="mcp-inline-cell">
                <Form.Item {...restField} name={[fieldName, 'value']} noStyle>
                  <Input />
                </Form.Item>
              </div>
              <Button className="mcp-inline-row-remove" aria-label={t('settingsPage.removeArgument')} icon={<DeleteOutlined />} size="small" danger onClick={() => remove(fieldName)} />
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
  ariaLabel,
  disabled,
  readOnly = false,
}: {
  value: string;
  onChange: (value: string) => void;
  ariaLabel?: string;
  disabled?: boolean;
  readOnly?: boolean;
}): JSX.Element {
  const { t } = useTranslation();
  const lineCount = Math.max(1, String(value || '').split('\n').length);
  const lineNumbersRef = useRef<HTMLDivElement | null>(null);
  const lineNumbers = Array.from({ length: lineCount }, (_, index) => index + 1);

  return (
    <div className="mcp-json-preview-editor-wrap">
      <div className="mcp-json-preview-line-numbers" data-testid="mcp-json-preview-line-numbers" aria-hidden="true" ref={lineNumbersRef}>
        {lineNumbers.map((line) => <div key={line}>{line}</div>)}
      </div>
      <Input.TextArea
        aria-label={ariaLabel ?? t('settingsPage.generatedJsonPreview')}
        disabled={disabled}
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
  const { t } = useTranslation();
  return (
    <McpNamedValuesEditor
      title={t('settingsPage.customFields')}
      name="custom_fields"
      addLabel={t('settingsPage.addField')}
      testId="mcp-custom-fields-section"
      plainOnly
    />
  );
}

function McpNamedValuesEditor({
  title,
  name,
  addLabel,
  testId,
  plainOnly = false,
}: {
  title: string;
  name: 'environment' | 'headers' | 'custom_fields';
  addLabel: string;
  testId: string;
  plainOnly?: boolean;
}): JSX.Element {
  const { t } = useTranslation();
  return (
    <Form.List name={name}>
      {(fields, { add, remove }) => (
        <McpInlineSection
          title={title}
          addLabel={addLabel}
          onAdd={() => add({ kind: 'PLAIN' } satisfies Partial<McpNamedValueFormEntry>)}
          testId={testId}
          emptyText={t('settingsPage.noEntries')}
        >
          {fields.map(({ key, name: fieldName, ...restField }) => (
            <div key={key} className={`mcp-inline-row ${plainOnly ? 'mcp-inline-row--custom' : 'mcp-inline-row--named'}`}>
              <div className="mcp-inline-cell mcp-inline-cell-name">
                <Form.Item {...restField} name={[fieldName, 'name']} rules={[{ required: true, whitespace: true, message: t('settingsPage.nameRequired') }]} noStyle>
                  <Input />
                </Form.Item>
              </div>
              {!plainOnly && (
                <div className="mcp-inline-cell mcp-inline-cell-kind">
                  <Form.Item {...restField} name={[fieldName, 'kind']} noStyle>
                    <Select
                      options={[
                        { value: 'PLAIN', label: t('settingsPage.plain') },
                        { value: 'SECRET', label: t('settingsPage.secret') },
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
                      <Form.Item
                        {...restField}
                        name={[fieldName, 'value']}
                        rules={!plainOnly && kind === 'PLAIN' ? [{ required: true, whitespace: true, message: t('settingsPage.fieldRequired') }] : undefined}
                        noStyle
                      >
                        {kind === 'SECRET'
                          ? <Input.Password visibilityToggle={false} placeholder={getFieldValue([name, fieldName, 'secret_id']) ? MCP_SECRET_MASK : undefined} />
                          : <Input />}
                      </Form.Item>
                    );
                  }}
                </Form.Item>
              </div>
              <Button className="mcp-inline-row-remove" aria-label={`${t('common.remove')} ${title}`} icon={<DeleteOutlined />} size="small" danger onClick={() => remove(fieldName)} />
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
