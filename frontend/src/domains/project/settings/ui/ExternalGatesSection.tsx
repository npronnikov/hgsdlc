import { useEffect, useRef, useState } from 'react';
import { Alert, App, Button, Form, Input, InputNumber, Modal, Select, Space, Table, Tabs, Tag, Typography } from 'antd';
import { MonacoEditor as Editor } from '@shared/ui/MonacoEditor';
import { configureMonacoThemes, getMonacoThemeName, useThemeMode } from '@shared/index';
import { useTranslation } from 'react-i18next';
import type { ExternalAdapterConfig, AdapterPayload } from '../api/externalGatesApi';
import { ADAPTER_YAML_MODEL_PATH, configureAdapterYamlSchemas } from '../lib/adapterYamlSchemas';
import { useExternalGates } from '../hooks/useExternalGates';
import { CallbackTokenRevealModal } from './CallbackTokenRevealModal';

interface FormValues {
  providerType: string;
  displayName: string;
  configYaml: string;
  secretInput: string;
  completionMode: 'POLLING' | 'CALLBACK';
  completionTimeoutSeconds: number;
  pollIntervalSeconds: number;
}

const YAML_TEMPLATES: Record<string, string> = {
  jenkins: 'connection:\n  baseUrl: https://jenkins.example.internal\n  username: svc-hgsdlc\njob:\n  path: folder/job-name\n',
  gitlab: 'connection:\n  baseUrl: https://gitlab.example.internal\nproject:\n  id: group/project\n  ref: main\n',
};

function AdapterYamlEditor({ value, onChange, providerType, theme }: {
  value?: string;
  onChange?: (value: string) => void;
  providerType: string;
  theme: string;
}): JSX.Element {
  return <div className="mono" data-testid="external-adapter-yaml-editor"
    style={{ height: 200, minHeight: 120, resize: 'vertical', overflow: 'hidden' }}>
    <Editor height="100%" language="yaml"
      path={ADAPTER_YAML_MODEL_PATH[providerType] ?? 'external-adapter.yaml'}
      value={value ?? ''} onChange={next => onChange?.(next ?? '')}
      beforeMount={monaco => { configureMonacoThemes(monaco); configureAdapterYamlSchemas(monaco); }}
      theme={theme} options={{ automaticLayout: true, minimap: { enabled: false },
        quickSuggestions: { other: true, comments: false, strings: true } }} />
  </div>;
}

export function ExternalGatesSection({ projectId }: { projectId: string }): JSX.Element {
  const { t } = useTranslation();
  const { message, modal } = App.useApp();
  const { isDark } = useThemeMode();
  const monacoTheme = getMonacoThemeName(isDark);
  const gates = useExternalGates(projectId);
  const currentProjectId = useRef(projectId);
  currentProjectId.current = projectId;
  const [form] = Form.useForm<FormValues>();
  const [editing, setEditing] = useState<ExternalAdapterConfig | null>(null);
  const [open, setOpen] = useState(false);
  const [token, setToken] = useState<string | null>(null);
  const mode = Form.useWatch('completionMode', form);
  const providerType = Form.useWatch('providerType', form) || 'jenkins';
  const [saving, setSaving] = useState(false);
  const rotating = useRef(new Set<string>());
  const [rotatingIds, setRotatingIds] = useState<string[]>([]);

  useEffect(() => {
    setToken(null);
    setOpen(false);
    setEditing(null);
  }, [projectId]);

  const create = () => {
    setEditing(null);
    form.resetFields();
    form.setFieldsValue({ providerType: 'jenkins', displayName: '', configYaml: YAML_TEMPLATES.jenkins,
      secretInput: '', completionMode: 'POLLING', completionTimeoutSeconds: 2700, pollIntervalSeconds: 10 });
    setOpen(true);
  };
  const edit = (adapter: ExternalAdapterConfig) => {
    setEditing(adapter);
    form.resetFields();
    form.setFieldsValue({ providerType: adapter.provider_type, displayName: adapter.display_name,
      configYaml: adapter.config_yaml, secretInput: '',
      completionMode: adapter.completion_mode.toUpperCase() as FormValues['completionMode'],
      completionTimeoutSeconds: adapter.completion_timeout_seconds,
      pollIntervalSeconds: adapter.poll_interval_seconds });
    setOpen(true);
  };
  const submit = async () => {
    let values: FormValues;
    try { values = await form.validateFields(); } catch { return; }
    setSaving(true);
    const submittedProjectId = projectId;
    try {
      const payload: AdapterPayload = { ...values, activate: true };
      const response = editing
        ? await gates.update(editing.id, { ...payload, secretInput: values.secretInput || undefined })
        : await gates.create(payload);
      if (currentProjectId.current !== submittedProjectId) return;
      setOpen(false);
      if (response.callback_token) setToken(response.callback_token);
      await gates.reload();
      message.success(t('projectSettings.externalGatesSaved'));
    } catch (error) {
      message.error(error instanceof Error ? error.message : String(error));
    } finally { setSaving(false); }
  };
  const rotate = async (adapter: ExternalAdapterConfig) => {
    if (rotating.current.has(adapter.id)) return;
    rotating.current.add(adapter.id);
    setRotatingIds(Array.from(rotating.current));
    const submittedProjectId = projectId;
    try {
      const response = await gates.rotate(adapter.id);
      if (currentProjectId.current !== submittedProjectId) return;
      if (response.callback_token) setToken(response.callback_token);
      await gates.reload();
    } catch (error) { message.error(error instanceof Error ? error.message : String(error)); }
    finally {
      rotating.current.delete(adapter.id);
      setRotatingIds(Array.from(rotating.current));
    }
  };
  const toggle = async (adapter: ExternalAdapterConfig) => {
    try {
      await gates.update(adapter.id, { status: adapter.status === 'active' ? 'DISABLED' : 'ACTIVE' });
      await gates.reload();
      if (adapter.status !== 'active' && gates.adapters.filter(a => a.provider_type === adapter.provider_type && a.status === 'active').length > 0) {
        message.info(t('projectSettings.externalGatesNewScheduleChoice'));
      }
    } catch (error) { message.error(error instanceof Error ? error.message : String(error)); }
  };
  const remove = (adapter: ExternalAdapterConfig) => {
    modal.confirm({ title: t('projectSettings.externalGatesDeleteTitle', { name: adapter.display_name }), onOk: async () => {
      await gates.remove(adapter.id);
      await gates.reload();
    } });
  };
  const test = async (adapter: ExternalAdapterConfig) => {
    try {
      const result = await gates.testConnection(adapter.id);
      if (result.ok) message.success(t('projectSettings.externalGatesConnectionSucceeded'));
      else message.warning(`${result.code}: ${result.message}`);
    } catch (error) { message.error(error instanceof Error ? error.message : String(error)); }
  };

  return <>
    <Space style={{ marginBottom: 12 }}><Button type="primary" onClick={create}>{t('projectSettings.externalGatesAdd')}</Button></Space>
    <Table rowKey="id" loading={gates.loading} dataSource={gates.adapters} pagination={false}
      data-testid="external-gates-table" columns={[
        { title: t('projectSettings.externalGatesName'), dataIndex: 'display_name' },
        { title: t('projectSettings.externalGatesProvider'), dataIndex: 'provider_type' },
        { title: t('projectSettings.externalGatesMode'), dataIndex: 'completion_mode' },
        { title: t('projectSettings.externalGatesStatus'), dataIndex: 'status', render: (status: string) => <Tag>{status}</Tag> },
        { title: t('projectSettings.externalGatesActions'), render: (_: unknown, adapter: ExternalAdapterConfig) => <Space wrap>
          <Button onClick={() => edit(adapter)}>{t('projectSettings.externalGatesEdit')}</Button>
          <Button onClick={() => void test(adapter)}>{t('projectSettings.externalGatesTest')}</Button>
          {adapter.completion_mode === 'callback' && <Button loading={rotatingIds.includes(adapter.id)}
            disabled={rotatingIds.includes(adapter.id)} onClick={() => void rotate(adapter)}>{t('projectSettings.externalGatesRotate')}</Button>}
          <Button onClick={() => void toggle(adapter)}>{adapter.status === 'active' ? t('projectSettings.externalGatesDisable') : t('projectSettings.externalGatesEnable')}</Button>
          <Button danger onClick={() => remove(adapter)}>{t('projectSettings.externalGatesDelete')}</Button>
        </Space> },
      ]} />
    <Modal title={editing ? t('projectSettings.externalGatesEditTitle', { name: editing.display_name }) : t('projectSettings.externalGatesAdd')} open={open}
      onCancel={() => setOpen(false)} onOk={() => void submit()} confirmLoading={saving}
      destroyOnHidden width={720}>
      <Form form={form} layout="vertical" preserve>
        <Space wrap>
          <Form.Item name="providerType" label={t('projectSettings.externalGatesProvider')} rules={[{ required: true }]}>
            <Select style={{ minWidth: 160 }} disabled={!!editing} options={[
              { value: 'jenkins', label: 'Jenkins' }, { value: 'gitlab', label: 'GitLab CI' },
            ]} onChange={(value: string) => {
              if (!editing) form.setFieldValue('configYaml', YAML_TEMPLATES[value]);
            }} />
          </Form.Item>
          <Form.Item name="displayName" label={t('projectSettings.externalGatesDisplayName')} rules={[{ required: true }]}>
            <Input style={{ minWidth: 240 }} />
          </Form.Item>
          <Form.Item name="completionMode" label={t('projectSettings.externalGatesCompletion')} rules={[{ required: true }]}>
            <Select style={{ minWidth: 140 }} options={[{ value: 'POLLING', label: 'Polling' }, { value: 'CALLBACK', label: 'Callback' }]} />
          </Form.Item>
        </Space>
        {editing && mode && mode !== editing.completion_mode.toUpperCase() &&
          <Alert type="warning" showIcon style={{ marginBottom: 16 }}
            message={t('projectSettings.externalGatesModeChangeWarning')} />}
        <Tabs destroyInactiveTabPane={false} items={[
          { key: 'outbound', label: t('projectSettings.externalGatesOutbound'), forceRender: true, children: <>
            <Form.Item name="configYaml" label={t('projectSettings.externalGatesYaml')} rules={[{ required: true }]}>
              <AdapterYamlEditor providerType={providerType} theme={monacoTheme} />
            </Form.Item>
            <Form.Item name="secretInput" label={t('projectSettings.externalGatesSecret')}
              rules={editing ? [] : [{ required: true }]}
              extra={editing ? t('projectSettings.externalGatesSecretKeep') : undefined}>
              <Input.Password autoComplete="new-password" />
            </Form.Item>
          </> },
          { key: 'completion', label: mode === 'CALLBACK' ? 'Callback' : 'Polling', forceRender: true, children: <>
            <Form.Item name="completionTimeoutSeconds" label={t('projectSettings.externalGatesTimeout')} rules={[{ required: true }]}>
              <InputNumber min={60} max={86400} style={{ width: '100%' }} />
            </Form.Item>
            {mode === 'POLLING' ? <Form.Item name="pollIntervalSeconds" label={t('projectSettings.externalGatesPollInterval')} rules={[{ required: true }]}>
              <InputNumber min={5} max={600} style={{ width: '100%' }} />
            </Form.Item> : <>
              <Alert type="info" showIcon message={t('projectSettings.externalGatesCallbackContract')} description={<>
                <Typography.Paragraph>{t('projectSettings.externalGatesCallbackHelp')}</Typography.Paragraph>
                <pre>{`${gates.publicBaseUrl || '{public-base-url}'}/api/external-gates/callback/{runId}/{gateId}\nAuthorization: Callback hgdcb_…\n{"status":"success" | "failure", "details": {}}`}</pre>
              </>} />
              {editing && <Typography.Text type="secondary">{editing.callback_token_configured
                ? t('projectSettings.externalGatesTokenIssued', { date: editing.callback_token_issued_at })
                : t('projectSettings.externalGatesTokenMissing')}</Typography.Text>}
            </>}
          </> },
        ]} />
      </Form>
    </Modal>
    <CallbackTokenRevealModal token={token} onClose={() => setToken(null)} />
  </>;
}
