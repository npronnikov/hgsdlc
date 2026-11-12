import { useEffect, useRef, useState } from 'react';
import { Alert, App, Button, Form, Input, InputNumber, Modal, Select, Space, Table, Tabs, Tag, Tooltip, Typography } from 'antd';
import { MonacoEditor as Editor } from '@shared/ui/MonacoEditor';
import { ApiRequestError, configureMonacoThemes, getMonacoThemeName, message, useExternalGateProviders, useThemeMode } from '@shared/index';
import { useTranslation } from 'react-i18next';
import { ApiOutlined, PlusOutlined, QuestionCircleOutlined } from '@ant-design/icons';
import { ADAPTER_YAML_MODEL_PATH, configureAdapterYamlSchemas } from '../lib/adapterYamlSchemas';
import { useExternalGates } from '../hooks/useExternalGates';
import { CallbackTokenRevealModal } from './CallbackTokenRevealModal';
import { ExternalGateParametersHelp } from './ExternalGateParametersHelp';
import { withCallbackParameter } from '../lib/externalGateCallbackYaml';

type ExternalAdapterConfig = ReturnType<typeof useExternalGates>['adapters'][number];
type AdapterPayload = Parameters<ReturnType<typeof useExternalGates>['create']>[0];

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
  const { modal } = App.useApp();
  const { isDark } = useThemeMode();
  const monacoTheme = getMonacoThemeName(isDark);
  const gates = useExternalGates(projectId);
  const providerCatalog = useExternalGateProviders();
  const defaultProvider = providerCatalog.providers.find(provider => provider.type === 'jenkins')?.type
    ?? providerCatalog.providers[0]?.type ?? '';
  const errorMessage = (error: unknown) => error instanceof ApiRequestError && error.status === 403
    ? t('projectSettings.externalGatesAccessDenied')
    : error instanceof Error ? error.message : String(error);
  const currentProjectId = useRef(projectId);
  currentProjectId.current = projectId;
  const [form] = Form.useForm<FormValues>();
  const [editing, setEditing] = useState<ExternalAdapterConfig | null>(null);
  const [open, setOpen] = useState(false);
  const [activeTab, setActiveTab] = useState('outbound');
  const [token, setToken] = useState<string | null>(null);
  const mode = Form.useWatch('completionMode', form);
  const providerType = Form.useWatch('providerType', form) || defaultProvider;
  const displayName = Form.useWatch('displayName', form);
  const configYaml = Form.useWatch('configYaml', form);
  const secretInput = Form.useWatch('secretInput', form);
  const completionTimeoutSeconds = Form.useWatch('completionTimeoutSeconds', form);
  const pollIntervalSeconds = Form.useWatch('pollIntervalSeconds', form);
  const canCreate = Boolean(!providerCatalog.loading && !providerCatalog.error
    && providerCatalog.providers.some(provider => provider.type === providerType)
    && displayName?.trim() && configYaml?.trim()
    && secretInput?.trim() && mode && completionTimeoutSeconds != null
    && (mode !== 'POLLING' || pollIntervalSeconds != null));
  const completionModeLabels: Record<string, string> = {
    polling: t('projectSettings.externalGatesResultPolling'),
    callback: t('projectSettings.externalGatesInboundRequest'),
  };
  const callbackTokenHelpKey = !editing
    ? 'projectSettings.externalGatesCallbackTokenCreate'
    : editing.completion_mode === 'callback'
      ? 'projectSettings.externalGatesCallbackTokenExisting'
      : 'projectSettings.externalGatesCallbackTokenEnable';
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
    setActiveTab('outbound');
    form.resetFields();
    form.setFieldsValue({ providerType: defaultProvider, displayName: '', configYaml: YAML_TEMPLATES[defaultProvider] ?? '',
      secretInput: '', completionMode: 'POLLING', completionTimeoutSeconds: 2700, pollIntervalSeconds: 300 });
    setOpen(true);
  };
  const edit = (adapter: ExternalAdapterConfig) => {
    setEditing(adapter);
    setActiveTab('outbound');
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
      const missingCallbackBaseUrl = error instanceof ApiRequestError
        && error.code === 'validation_error'
        && (error.message.includes('HGSDLC_EXTERNAL_GATE_CALLBACK_BASE_URL')
          || error.message.includes('public-base-url'));
      message.error(missingCallbackBaseUrl
        ? t('projectSettings.externalGatesCallbackBaseUrlRequired')
        : errorMessage(error));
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
    } catch (error) { message.error(errorMessage(error)); }
    finally {
      rotating.current.delete(adapter.id);
      setRotatingIds(Array.from(rotating.current));
    }
  };
  const remove = (adapter: ExternalAdapterConfig) => {
    modal.confirm({
      title: t('projectSettings.externalGatesDeleteTitle', { name: adapter.display_name }),
      content: t('projectSettings.externalGatesDeleteContent'),
      okText: t('common.delete'),
      cancelText: t('common.cancel'),
      okButtonProps: { danger: true },
      onOk: async () => {
        const submittedProjectId = projectId;
        try {
          await gates.remove(adapter.id);
          if (currentProjectId.current === submittedProjectId) await gates.reload();
        } catch (error) {
          message.error(error instanceof ApiRequestError && error.status === 409
            ? t('projectSettings.externalGatesDeleteActiveRun')
            : errorMessage(error));
        }
      },
    });
  };
  const test = async (adapter: ExternalAdapterConfig) => {
    try {
      const result = await gates.testConnection(adapter.id);
      if (result.ok) message.success(t('projectSettings.externalGatesConnectionSucceeded'));
      else if (result.code === 'UNREACHABLE') {
        const loopbackTarget = /https?:\/\/127\.0\.0\.1(?::\d+)?(?:[/?#]|$)/i.test(result.message);
        message.warning({
          content: t('projectSettings.externalGatesUnreachable', { name: adapter.display_name })
            + (loopbackTarget ? ' ' + t('projectSettings.externalGatesLoopbackHint') : ''),
          duration: 8,
        });
      } else message.warning(`${result.code}: ${result.message}`);
    } catch (error) { message.error(errorMessage(error)); }
  };

  return <>
    <div style={{ display: 'flex', justifyContent: 'flex-end', marginBottom: 12 }}>
      <Button icon={<PlusOutlined />} onClick={create} disabled={providerCatalog.loading || !!providerCatalog.error || !providerCatalog.providers.length}>
        {t('projectSettings.externalGatesAdd')}
      </Button>
    </div>
    {providerCatalog.error && <Alert type="error" showIcon message={t('common.externalGateProvidersLoadError')} />}
    <Table rowKey="id" loading={gates.loading} dataSource={gates.adapters} pagination={false}
      data-testid="external-gates-table" columns={[
        { title: t('projectSettings.externalGatesName'), dataIndex: 'display_name' },
        { title: t('projectSettings.externalGatesProvider'), dataIndex: 'provider_type' },
        { title: t('projectSettings.externalGatesMode'), dataIndex: 'completion_mode',
          render: (value: string) => completionModeLabels[value?.toLowerCase()] ?? value },
        { title: t('projectSettings.externalGatesStatus'), dataIndex: 'status', render: (status: string) => <Tag>{status}</Tag> },
        { title: t('projectSettings.externalGatesActions'), render: (_: unknown, adapter: ExternalAdapterConfig) => <Space size={6} wrap>
          <Tooltip title={t('projectSettings.externalGatesTest')}>
            <Button size="small" icon={<ApiOutlined />} aria-label={t('projectSettings.externalGatesTest')}
              onClick={() => void test(adapter)} />
          </Tooltip>
          <Button size="small" onClick={() => edit(adapter)}>{t('projectSettings.externalGatesEdit')}</Button>
          {adapter.completion_mode === 'callback' && <Button size="small" loading={rotatingIds.includes(adapter.id)}
            disabled={rotatingIds.includes(adapter.id)} onClick={() => void rotate(adapter)}>{t('projectSettings.externalGatesRotate')}</Button>}
          <Button size="small" danger onClick={() => remove(adapter)}>{t('projectSettings.externalGatesDelete')}</Button>
        </Space> },
      ]} />
    <Modal title={editing ? t('projectSettings.externalGatesEditTitle', { name: editing.display_name }) : t('projectSettings.externalGatesAdd')} open={open}
      onCancel={() => setOpen(false)} onOk={() => void submit()} okText={t(editing ? 'common.save' : 'common.create')} confirmLoading={saving}
      okButtonProps={{ disabled: !editing && !canCreate }}
      destroyOnHidden width={720} centered
      styles={{
        content: { maxHeight: 'calc(100dvh - 32px)', display: 'flex', flexDirection: 'column' },
        header: { flexShrink: 0 },
        body: { minHeight: 0, overflowY: 'auto' },
        footer: { flexShrink: 0 },
      }}>
      <Form form={form} layout="vertical" preserve>
        <Space wrap>
          <Form.Item name="providerType" label={t('projectSettings.externalGatesProvider')} rules={[{ required: true }]}>
            <Select style={{ minWidth: 160 }} disabled={!!editing || providerCatalog.loading || !!providerCatalog.error}
              loading={providerCatalog.loading}
              options={providerCatalog.providers.map(provider => ({ value: provider.type, label: provider.display_name }))}
              onChange={(value: string) => {
                if (!editing) {
                  const yaml = YAML_TEMPLATES[value] ?? '';
                  form.setFieldValue('configYaml', mode === 'CALLBACK' ? withCallbackParameter(yaml) : yaml);
                }
              }} />
          </Form.Item>
          <Form.Item name="displayName" label={t('projectSettings.externalGatesDisplayName')} rules={[{ required: true }]}>
            <Input style={{ minWidth: 240 }} />
          </Form.Item>
          <Form.Item name="completionMode" label={t('projectSettings.externalGatesCompletion')} rules={[{ required: true }]}>
            <Select style={{ minWidth: 140 }} options={[
              { value: 'POLLING', label: t('projectSettings.externalGatesResultPolling') },
              { value: 'CALLBACK', label: t('projectSettings.externalGatesInboundRequest') },
            ]} onChange={value => {
              if (value === 'CALLBACK') {
                try { form.setFieldValue('configYaml', withCallbackParameter(form.getFieldValue('configYaml') ?? '')); }
                catch { message.error(t('projectSettings.externalGatesCallbackYamlInvalid')); }
                setActiveTab('completion');
              }
            }} />
          </Form.Item>
        </Space>
        {editing && mode && mode !== editing.completion_mode.toUpperCase() &&
          <Alert type="warning" showIcon style={{ marginBottom: 16 }}
            message={t('projectSettings.externalGatesModeChangeWarning')} />}
        <Tabs activeKey={activeTab} onChange={setActiveTab} destroyInactiveTabPane={false} items={[
          { key: 'outbound', label: t('projectSettings.externalGatesOutbound'), forceRender: true, children: <>
            <Form.Item name="configYaml" label={t('projectSettings.externalGatesYaml')} rules={[{ required: true }]}
              tooltip={{
                icon: <button type="button" aria-label={t('projectSettings.externalGatesParameterHelpTitle')}
                  style={{ padding: 0, border: 0, background: 'none' }}><QuestionCircleOutlined /></button>,
                trigger: ['hover', 'focus'],
                color: '#262626',
                styles: { root: { maxWidth: 'min(440px, calc(100vw - 32px))' } },
                title: <>
                  <strong>{t('projectSettings.externalGatesParameterHelpTitle')}</strong>
                  <div style={{ marginTop: 8 }}>{t('projectSettings.externalGatesExplicitParameters')}</div>
                  <div style={{ marginTop: 8 }}>{t(providerType === 'gitlab'
                    ? 'projectSettings.externalGatesParametersGitLab' : 'projectSettings.externalGatesParametersJenkins')}</div>
                  <div style={{ marginTop: 8 }}>{t('projectSettings.externalGatesCallbackParameterHelp')}</div>
                  <div style={{ marginTop: 8 }}>{t('projectSettings.externalGatesAutoCallbackToken')}</div>
                </>,
              }}
              extra={<ExternalGateParametersHelp providerType={providerType} />}>
              <AdapterYamlEditor providerType={providerType} theme={monacoTheme} />
            </Form.Item>
            <Form.Item name="secretInput" label={t('projectSettings.externalGatesSecret')}
              rules={editing ? [] : [{ required: true }]}
              extra={editing ? t('projectSettings.externalGatesSecretKeep') : undefined}>
              <Input.Password autoComplete="new-password" />
            </Form.Item>
          </> },
          { key: 'completion', label: t(mode === 'CALLBACK'
            ? 'projectSettings.externalGatesInboundRequest'
            : 'projectSettings.externalGatesResultPolling'), forceRender: true, children: <>
            <Form.Item name="completionTimeoutSeconds" label={t('projectSettings.externalGatesTimeout')} rules={[{ required: true }]}>
              <InputNumber min={60} max={86400} style={{ width: '100%' }} />
            </Form.Item>
            {mode === 'POLLING' ? <Form.Item name="pollIntervalSeconds" label={t('projectSettings.externalGatesPollInterval')} rules={[{ required: true }]}>
              <InputNumber min={5} max={600} style={{ width: '100%' }} />
            </Form.Item> : <>
              <Alert type="warning" showIcon message={t('projectSettings.externalGatesCallbackContract')} description={<>
                <Typography.Paragraph>{t(callbackTokenHelpKey)}</Typography.Paragraph>
                <Typography.Paragraph>{t('projectSettings.externalGatesCallbackHelp')}</Typography.Paragraph>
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
