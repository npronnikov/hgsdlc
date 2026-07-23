import { useEffect, useState } from 'react';
import { Button, Col, DatePicker, Descriptions, Form, Input, InputNumber, Modal, Row, Select, Space, Switch, Table, Tag, Tooltip, Typography } from 'antd';
import { message } from '../ui/notifications.js';
import dayjs from 'dayjs';
import Editor from '@monaco-editor/react';
import HeaderActionsPortal from '../components/HeaderActionsPortal.jsx';
import { apiRequest } from '../api/request.js';
import { useAuth } from '../auth/AuthContext.jsx';
import { canEditSettings, canManageMcpSettings } from '../auth/roleModel.js';
import { useThemeMode } from '../theme/ThemeContext.jsx';
import { configureMonacoThemes, getMonacoThemeName } from '../utils/monacoTheme.js';

const { Text } = Typography;
const DEFAULT_CATALOG_REPO_URL = 'https://github.com/npronnikov/catalog.git';
const BASE_EDITOR_OPTIONS = {
  minimap: { enabled: false },
  scrollBeyondLastLine: false,
  automaticLayout: true,
  wordWrap: 'on',
  fontFamily: "'Monaco', 'Menlo', 'Ubuntu Mono', 'Consolas', 'source-code-pro', monospace",
  fontSize: 13,
  lineHeight: 20,
};

const SETTINGS_SECTIONS = [
  { key: 'Runtime Settings', desc: 'Coding agent, workspace, timeouts and run-level policies.' },
  { key: 'Catalog Settings', desc: 'Remote repository, branch and checksum settings.' },
  { key: 'Git Settings', desc: 'SCM provider credentials and local git identity.' },
  { key: 'MCP Servers', desc: 'Global Model Context Protocol server definitions for AI nodes.' },
  { key: 'API Keys Settings', desc: 'Keys that allow external systems and CI pipelines to launch flows via the API.' },
  { key: 'Webhooks Settings', desc: 'Outbound event notifications to external services.' },
  { key: 'System Cleanup', desc: 'Destructive maintenance actions for runtime data and old workspaces.' },
];

const HOOK_NAME_RULES = [
  { required: true, message: 'Enter hook name' },
  {
    pattern: /^[a-z][a-z_-]*[a-z]$/,
    message: 'Use lowercase letters with "-" or "_" only; start and end with a letter',
  },
];

export function defaultAgentLaunchCommand(agent) {
  const n = String(agent || '').trim().toLowerCase();
  if (n === 'claude') return 'npx -y @agentclientprotocol/claude-agent-acp';
  if (n === 'gigacode') return 'gigacode --acp';
  if (n === 'codex') return 'npx -y @agentclientprotocol/codex-acp';
  if (n === 'opencode') return 'opencode acp';
  return 'qwen --acp';
}

function SettingSection({ title, desc, children, last, extra }) {
  return (
    <div style={{ marginBottom: last ? 0 : 28, paddingBottom: last ? 0 : 24, borderBottom: last ? 'none' : '1px solid var(--border)' }}>
      <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 12, flexWrap: 'wrap', marginBottom: 4 }}>
        <h3 style={{ margin: 0, fontSize: 14, fontWeight: 600 }}>{title}</h3>
        {extra}
      </div>
      {desc && <p style={{ margin: '0 0 14px', color: 'var(--text-muted)', fontSize: 12.5 }}>{desc}</p>}
      <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
        {children}
      </div>
    </div>
  );
}

function SettingRow({ label, hint, required = false, children }) {
  return (
    <div style={{ display: 'flex', alignItems: 'center', gap: 14, padding: '10px 12px', border: '1px solid var(--border)', borderRadius: 6, background: 'var(--surface)' }}>
      <div style={{ flex: '1 1 0%', minWidth: 0 }}>
        <div style={{ fontSize: 13, fontWeight: 500 }}>
          {label}
          {required ? <span aria-hidden="true" style={{ color: '#ff4d4f', marginLeft: 4 }}>*</span> : null}
        </div>
        {hint && <div style={{ fontSize: 11.5, color: 'var(--text-muted)', marginTop: 2 }}>{hint}</div>}
      </div>
      {children}
    </div>
  );
}

function SettingRowExpanded({ label, hint, action, children }) {
  return (
    <div style={{ padding: '10px 12px', border: '1px solid var(--border)', borderRadius: 6, background: 'var(--surface)' }}>
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'flex-start', marginBottom: 10 }}>
        <div>
          <div style={{ fontSize: 13, fontWeight: 500 }}>{label}</div>
          {hint && <div style={{ fontSize: 11.5, color: 'var(--text-muted)', marginTop: 2 }}>{hint}</div>}
        </div>
        {action}
      </div>
      {children}
    </div>
  );
}

export function defaultMcpConfigTemplate(transport = 'STDIO') {
  if (transport === 'HTTP') {
    return '{\n  "url": "https://mcp.example.com",\n  "bearer_token_env_var": "MCP_TOKEN",\n  "static_headers": {},\n  "env_headers": {}\n}\n';
  }
  return '{\n  "command": "npx",\n  "args": ["-y", "@modelcontextprotocol/server-github"],\n  "cwd": "${PROJECT_ROOT}",\n  "env_vars": ["GITHUB_TOKEN"]\n}\n';
}

function formatJson(value, fallbackTransport = 'STDIO') {
  if (!value) {
    return defaultMcpConfigTemplate(fallbackTransport);
  }
  if (typeof value === 'string') {
    return value;
  }
  try {
    return `${JSON.stringify(value, null, 2)}\n`;
  } catch {
    return defaultMcpConfigTemplate(fallbackTransport);
  }
}

function McpServersSection({ readOnly, monacoTheme }) {
  const [servers, setServers] = useState([]);
  const [loading, setLoading] = useState(false);
  const [saving, setSaving] = useState(false);
  const [modalOpen, setModalOpen] = useState(false);
  const [editing, setEditing] = useState(null);
  const [form] = Form.useForm();
  const transportValue = Form.useWatch('transport', form) || 'STDIO';

  const loadServers = async () => {
    setLoading(true);
    try {
      const data = await apiRequest('/settings/mcp-servers');
      setServers(Array.isArray(data) ? data : []);
    } catch (err) {
      message.errorFrom(err, 'Failed to load MCP servers');
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    loadServers();
  }, []);

  const openModal = (server = null) => {
    setEditing(server);
    form.setFieldsValue({
      canonical_name: server?.canonical_name || '',
      description: server?.description || '',
      enabled: server?.enabled ?? true,
      transport: server?.transport || 'STDIO',
      config_json: formatJson(server?.config, server?.transport || 'STDIO'),
    });
    setModalOpen(true);
  };

  const closeModal = () => {
    setModalOpen(false);
    setEditing(null);
    form.resetFields();
  };

  const submit = async () => {
    try {
      const values = await form.validateFields();
      const body = {
        canonical_name: values.canonical_name,
        description: values.description || null,
        enabled: values.enabled ?? true,
        transport: values.transport,
        config: JSON.parse(values.config_json || '{}'),
        resource_version: editing?.resource_version,
      };
      setSaving(true);
      const saved = await apiRequest(
        editing ? `/settings/mcp-servers/${editing.id}` : '/settings/mcp-servers',
        { method: editing ? 'PUT' : 'POST', body: JSON.stringify(body) },
      );
      setServers((current) => {
        if (!editing) {
          return [...current, saved].sort((a, b) => String(a.canonical_name).localeCompare(String(b.canonical_name)));
        }
        return current.map((item) => (item.id === saved.id ? saved : item));
      });
      message.success(editing ? 'MCP server saved' : 'MCP server added');
      closeModal();
    } catch (err) {
      if (err?.errorFields) return;
      message.errorFrom(err, 'Failed to save MCP server');
    } finally {
      setSaving(false);
    }
  };

  const toggleEnabled = async (server, enabled) => {
    try {
      const saved = await apiRequest(`/settings/mcp-servers/${server.id}/enabled`, {
        method: 'PATCH',
        body: JSON.stringify({ enabled, resource_version: server.resource_version }),
      });
      setServers((current) => current.map((item) => (item.id === saved.id ? saved : item)));
    } catch (err) {
      message.errorFrom(err, 'Failed to update MCP server');
    }
  };

  const deleteServer = (server) => {
    Modal.confirm({
      title: 'Delete MCP server?',
      content: server.canonical_name,
      okText: 'Delete',
      okButtonProps: { danger: true },
      onOk: async () => {
        try {
          await apiRequest(`/settings/mcp-servers/${server.id}?resource_version=${encodeURIComponent(server.resource_version)}`, { method: 'DELETE' });
          setServers((current) => current.filter((item) => item.id !== server.id));
          message.success('MCP server deleted');
        } catch (err) {
          message.errorFrom(err, 'Failed to delete MCP server');
        }
      },
    });
  };

  return (
    <>
      <SettingSection
        title="Server Definitions"
        desc="Each AI node may reference these by canonical name through mcp_refs."
        last
        extra={<Button type="primary" onClick={() => openModal()} disabled={readOnly}>Add MCP server</Button>}
      >
        <Table
          rowKey="id"
          size="small"
          loading={loading}
          dataSource={servers}
          pagination={false}
          columns={[
            {
              title: 'Name',
              dataIndex: 'canonical_name',
              render: (value, row) => (
                <Space direction="vertical" size={0}>
                  <Text strong>{value}</Text>
                  {row.description ? <Text type="secondary">{row.description}</Text> : null}
                </Space>
              ),
            },
            { title: 'Transport', dataIndex: 'transport', width: 110, render: (value) => <Tag>{value}</Tag> },
            {
              title: 'Required env',
              dataIndex: 'required_env',
              render: (items = []) => (
                <Space size={[4, 4]} wrap>
                  {items.length === 0 ? <Text type="secondary">None</Text> : items.map((item) => <Tag key={item}>{item}</Tag>)}
                </Space>
              ),
            },
            {
              title: 'Enabled',
              dataIndex: 'enabled',
              width: 100,
              render: (enabled, row) => (
                <Switch checked={enabled} onChange={(checked) => toggleEnabled(row, checked)} disabled={readOnly} />
              ),
            },
            {
              title: '',
              width: 150,
              render: (_, row) => (
                <Space size={6}>
                  <Button size="small" onClick={() => openModal(row)} disabled={readOnly}>Edit</Button>
                  <Button size="small" danger onClick={() => deleteServer(row)} disabled={readOnly}>Delete</Button>
                </Space>
              ),
            },
          ]}
        />
      </SettingSection>

      <Modal
        title={editing ? 'Edit MCP server' : 'Add MCP server'}
        open={modalOpen}
        onCancel={closeModal}
        onOk={submit}
        okText={editing ? 'Save' : 'Add'}
        confirmLoading={saving}
        okButtonProps={{ disabled: readOnly }}
        width={760}
      >
        <Form form={form} layout="vertical" disabled={readOnly} initialValues={{ enabled: true, transport: 'STDIO', config_json: defaultMcpConfigTemplate('STDIO') }}>
          <Row gutter={16}>
            <Col xs={24} md={12}>
              <Form.Item
                label="Canonical name"
                name="canonical_name"
                rules={[
                  { required: true, message: 'Enter canonical name' },
                  { pattern: /^[a-z0-9](?:[a-z0-9_-]*[a-z0-9])?$/, message: 'Use lowercase letters, digits, "-" or "_"' },
                ]}
              >
                <Input placeholder="github" />
              </Form.Item>
            </Col>
            <Col xs={24} md={12}>
              <Form.Item label="Transport" name="transport" rules={[{ required: true }]}>
                <Select
                  options={[
                    { value: 'STDIO', label: 'STDIO' },
                    { value: 'HTTP', label: 'HTTP' },
                  ]}
                  onChange={(value) => {
                    if (!editing) {
                      form.setFieldValue('config_json', defaultMcpConfigTemplate(value));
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
            getValueFromEvent={(value) => value ?? ''}
            getValueProps={(value) => ({ value: value ?? defaultMcpConfigTemplate(transportValue) })}
            rules={[
              { required: true, message: 'Enter config JSON' },
              {
                validator: (_, value) => {
                  try {
                    JSON.parse(value || '{}');
                    return Promise.resolve();
                  } catch {
                    return Promise.reject(new Error('Config must be valid JSON'));
                  }
                },
              },
            ]}
          >
            <Editor height="240px" language="json" beforeMount={configureMonacoThemes} theme={monacoTheme} options={{ ...BASE_EDITOR_OPTIONS, readOnly }} />
          </Form.Item>
        </Form>
      </Modal>
    </>
  );
}

function RepairCatalogModal({ open, onClose, onRepair, loading, readOnly }) {
  const [mode, setMode] = useState('pull_remote');
  const descriptions = {
    pull_remote: 'Pulls latest versions from the remote git repository and merges them into the local catalog index.',
    full_repair: 'Deletes all local catalog items, then rebuilds the index from the remote git mirror. All catalog items with scope = team will be deleted permanently. This is a destructive operation.',
  };
  return (
    <Modal
      title="Repair Catalog"
      open={open}
      onCancel={onClose}
      footer={[
        <Button key="cancel" onClick={onClose}>Cancel</Button>,
        <Button
          key="run"
          type={mode === 'full_repair' ? 'default' : 'primary'}
          danger={mode === 'full_repair'}
          loading={loading}
          disabled={readOnly}
          onClick={() => onRepair(mode)}
        >
          {mode === 'full_repair' ? 'Run Full Repair' : 'Pull Remote'}
        </Button>,
      ]}
    >
      <Space direction="vertical" style={{ width: '100%' }} size={12}>
        <Select
          value={mode}
          onChange={setMode}
          disabled={readOnly}
          style={{ width: '100%' }}
          options={[
            { value: 'pull_remote', label: 'Pull Remote' },
            { value: 'full_repair', label: 'Full Repair (destructive)' },
          ]}
        />
        <div style={{
          padding: '10px 12px',
          background: mode === 'full_repair' ? 'var(--status-err-bg)' : 'var(--surface-2)',
          borderRadius: 6,
          border: `1px solid ${mode === 'full_repair' ? 'color-mix(in oklab, var(--status-err) 30%, transparent)' : 'var(--border)'}`,
          fontSize: 13,
          color: 'var(--text-secondary)',
          lineHeight: 1.5,
        }}>
          {descriptions[mode]}
        </div>
      </Space>
    </Modal>
  );
}

function GenerateKeyModal({ open, onClose, onCreated, readOnly }) {
  const [form] = Form.useForm();
  const [loading, setLoading] = useState(false);
  const [flows, setFlows] = useState([]);
  const [flowsLoading, setFlowsLoading] = useState(false);
  const [selectedFlows, setSelectedFlows] = useState([]);

  useEffect(() => {
    if (!open) return;
    form.resetFields();
    setSelectedFlows([]);
    setFlowsLoading(true);
    apiRequest('/projects')
      .then((data) => setFlows(Array.isArray(data) ? data.filter((p) => p.status === 'active') : []))
      .catch(() => setFlows([]))
      .finally(() => setFlowsLoading(false));
  }, [open, form]);

  const handleSubmit = async () => {
    let values;
    try {
      values = await form.validateFields();
    } catch {
      return;
    }
    if (!selectedFlows.length) {
      message.error('Select at least one allowed flow');
      return;
    }
    setLoading(true);
    try {
      const idempotencyKey = crypto.randomUUID();
      const result = await apiRequest('/settings/api-keys', {
        method: 'POST',
        headers: { 'Idempotency-Key': idempotencyKey },
        body: JSON.stringify({
          name: values.name,
          expires_at: values.expires_at.toISOString(),
          allowed_project_ids: selectedFlows,
        }),
      });
      onCreated(result?.api_key || result?.key?.api_key || '');
    } catch (err) {
      message.errorFrom(err, 'Failed to create API key');
    } finally {
      setLoading(false);
    }
  };

  const flowOptions = flows.map((f) => ({
    value: f.id,
    label: `${f.name} (${f.id})`,
  }));

  return (
    <Modal
      title="Generate API Key"
      open={open}
      onCancel={onClose}
      footer={[
        <Button key="cancel" onClick={onClose}>Cancel</Button>,
        <Button
          key="create"
          type="primary"
          loading={loading}
          disabled={readOnly || !selectedFlows.length}
          onClick={handleSubmit}
        >
          Generate
        </Button>,
      ]}
    >
      <Form form={form} layout="vertical" style={{ marginTop: 12 }} disabled={readOnly}>
        <Form.Item label="Name" name="name" rules={[{ required: true, message: 'Name is required' }]}>
          <Input placeholder="CI pipeline key" />
        </Form.Item>
        <Form.Item label="Expires at" name="expires_at" rules={[{ required: true, message: 'Expiry date is required' }]}>
          <DatePicker
            style={{ width: '100%' }}
            disabledDate={(d) => d && d.isBefore(dayjs())}
            showTime
          />
        </Form.Item>
        <Form.Item
          label="Allowed projects"
          required
          help={!selectedFlows.length ? 'At least one project must be selected' : undefined}
          validateStatus={!selectedFlows.length ? 'warning' : undefined}
        >
          <Select
            mode="multiple"
            disabled={readOnly}
            loading={flowsLoading}
            options={flowOptions}
            value={selectedFlows}
            onChange={setSelectedFlows}
            placeholder="Select allowed projects…"
            style={{ width: '100%' }}
            filterOption={(input, opt) => opt.label.toLowerCase().includes(input.toLowerCase())}
          />
        </Form.Item>
      </Form>
    </Modal>
  );
}

function NewKeyRevealModal({ open, plaintext, onClose }) {
  const [copied, setCopied] = useState(false);

  const handleCopy = () => {
    navigator.clipboard.writeText(plaintext).then(() => {
      setCopied(true);
      setTimeout(() => setCopied(false), 2000);
    });
  };

  return (
    <Modal
      title="API Key Generated"
      open={open}
      onCancel={onClose}
      footer={[<Button key="close" type="primary" onClick={onClose}>I've copied it</Button>]}
      closable={false}
      maskClosable={false}
    >
      <Space direction="vertical" style={{ width: '100%' }} size={12}>
        <div style={{ padding: '10px 12px', background: 'var(--status-warn-bg)', border: '1px solid color-mix(in oklab, var(--status-warn) 40%, transparent)', borderRadius: 6, fontSize: 12.5, color: 'var(--text-secondary)', lineHeight: 1.5 }}>
          This is the only time this key will be shown. Copy it now — it cannot be retrieved later.
        </div>
        <div style={{ fontFamily: 'monospace', fontSize: 13, padding: '10px 12px', background: 'var(--surface-2)', border: '1px solid var(--border)', borderRadius: 6, wordBreak: 'break-all' }}>
          {plaintext}
        </div>
        <Button onClick={handleCopy} style={{ width: '100%' }}>
          {copied ? 'Copied!' : 'Copy to clipboard'}
        </Button>
      </Space>
    </Modal>
  );
}

function ApiKeysSection({ createOpen, onCloseCreate, readOnly }) {
  const [keys, setKeys] = useState([]);
  const [keysLoading, setKeysLoading] = useState(true);
  const [revealOpen, setRevealOpen] = useState(false);
  const [newPlaintext, setNewPlaintext] = useState('');
  const [revoking, setRevoking] = useState(null);
  const [showRevoked, setShowRevoked] = useState(false);
  const [projectsById, setProjectsById] = useState({});

  const load = async () => {
    setKeysLoading(true);
    try {
      const keysData = await apiRequest('/settings/api-keys');
      setKeys(Array.isArray(keysData) ? keysData : []);
      const map = {};
      if (Array.isArray(keysData)) {
        keysData.forEach((key) => {
          const allowedProjects = Array.isArray(key?.allowed_projects) ? key.allowed_projects : [];
          allowedProjects.forEach((project) => {
            if (project?.id && project?.name) {
              map[project.id] = project.name;
            }
          });
        });
      }
      setProjectsById(map);
    } catch (err) {
      message.errorFrom(err, 'Failed to load API keys');
    } finally {
      setKeysLoading(false);
    }
  };

  useEffect(() => { load(); }, []);

  const handleCreated = (plaintext) => {
    onCloseCreate();
    setNewPlaintext(plaintext);
    setRevealOpen(true);
    load();
  };

  const handleRevoke = async (id) => {
    setRevoking(id);
    try {
      await apiRequest(`/settings/api-keys/${id}/revoke`, { method: 'POST' });
      message.success('API key revoked');
      await load();
    } catch (err) {
      message.errorFrom(err, 'Failed to revoke key');
    } finally {
      setRevoking(null);
    }
  };

  const visibleKeys = showRevoked ? keys : keys.filter((k) => !k.revoked_at);

  const columns = [
    {
      title: 'Name',
      dataIndex: 'name',
      key: 'name',
      width: 120,
      render: (name, record) => (
        <Space direction="vertical" size={2}>
          <span style={{ fontWeight: 500 }}>{name}</span>
          <span style={{ fontFamily: 'monospace', fontSize: 11.5, color: 'var(--text-muted)' }}>
            {record.key_prefix}…
          </span>
        </Space>
      ),
    },
    {
      title: 'Allowed projects',
      dataIndex: 'allowed_project_ids',
      key: 'allowed_project_ids',
      width: 320,
      render: (ids) => (
        <Space wrap size={4}>
          {(ids || []).map((id) => (
            <div key={id} style={{ display: 'inline-flex', flexDirection: 'column', alignItems: 'flex-start', gap: 2 }}>
              <Tag style={{ margin: 0 }}>{projectsById[id] || id}</Tag>
              {projectsById[id] && (
                <span style={{ fontFamily: 'monospace', fontSize: 10.5, color: 'var(--text-muted)', paddingLeft: 2 }}>
                  {id.length > 15 ? `${id.slice(0, 15)}…` : id}
                </span>
              )}
            </div>
          ))}
        </Space>
      ),
    },
    {
      title: 'Expires',
      dataIndex: 'expires_at',
      key: 'expires_at',
      width: 160,
      render: (v) => v ? new Date(v).toLocaleString() : '—',
    },
    {
      title: 'Last used',
      dataIndex: 'last_used_at',
      key: 'last_used_at',
      width: 160,
      render: (v) => v ? new Date(v).toLocaleString() : 'Never',
    },
    {
      title: '',
      key: 'actions',
      width: 90,
      render: (_, record) =>
        record.revoked_at ? null : (
          <Tooltip title="Revoke key">
            <Button
              size="small"
              danger
              disabled={readOnly}
              loading={revoking === record.id}
              onClick={() => {
                Modal.confirm({
                  title: 'Revoke API key?',
                  content: `Key "${record.name}" will be permanently deactivated.`,
                  okText: 'Revoke',
                  okButtonProps: { danger: true },
                  onOk: () => handleRevoke(record.id),
                });
              }}
            >
              Revoke
            </Button>
          </Tooltip>
        ),
    },
    {
      title: 'Status',
      key: 'status',
      width: 100,
      render: (_, record) => {
        if (record.revoked_at) return <Tag color="red">Revoked</Tag>;
        if (new Date(record.expires_at) < new Date()) return <Tag color="orange">Expired</Tag>;
        return <Tag color="green">Active</Tag>;
      },
    },
  ];

  const revokedCount = keys.filter((k) => k.revoked_at).length;

  return (
    <div>
      <div style={{ display: 'flex', alignItems: 'center', marginBottom: 16, gap: 8 }}>
        <Switch
          size="small"
          checked={showRevoked}
          onChange={setShowRevoked}
          disabled={readOnly}
        />
        <span style={{ fontSize: 12.5, color: 'var(--text-muted)' }}>
          Show revoked{revokedCount > 0 ? ` (${revokedCount})` : ''}
        </span>
      </div>
      <Table
        dataSource={visibleKeys}
        columns={columns}
        rowKey="id"
        loading={keysLoading}
        pagination={false}
        size="small"
        locale={{ emptyText: 'No API keys yet' }}
      />
      <GenerateKeyModal
        open={createOpen}
        onClose={onCloseCreate}
        onCreated={handleCreated}
        readOnly={readOnly}
      />
      <NewKeyRevealModal
        open={revealOpen}
        plaintext={newPlaintext}
        onClose={() => { setRevealOpen(false); setNewPlaintext(''); }}
      />
    </div>
  );
}

function CleanupSection({ readOnly }) {
  const [purgeCutoff, setPurgeCutoff] = useState(() => dayjs().startOf('day'));
  const [purgePreview, setPurgePreview] = useState(null);
  const [previewLoading, setPreviewLoading] = useState(false);
  const [purgeLoading, setPurgeLoading] = useState(false);

  const previewPurge = async () => {
    if (!purgeCutoff) {
      message.error('Select a cutoff date first');
      return;
    }
    setPreviewLoading(true);
    try {
      const result = await apiRequest('/runs/purge', {
        method: 'POST',
        body: JSON.stringify({
          delete_before: purgeCutoff.toISOString(),
          dry_run: true,
        }),
      });
      setPurgePreview(result);
    } catch (err) {
      message.errorFrom(err, 'Failed to preview cleanup');
    } finally {
      setPreviewLoading(false);
    }
  };

  const applyPurge = async () => {
    if (!purgeCutoff) {
      message.error('Select a cutoff date first');
      return;
    }
    setPurgeLoading(true);
    try {
      const result = await apiRequest('/runs/purge', {
        method: 'POST',
        body: JSON.stringify({
          delete_before: purgeCutoff.toISOString(),
          dry_run: false,
        }),
      });
      message.success(`Deleted ${result?.candidate_run_count || 0} runs`);
      setPurgePreview(result);
    } catch (err) {
      message.errorFrom(err, 'Failed to delete old runs');
    } finally {
      setPurgeLoading(false);
    }
  };

  return (
    <SettingSection
      title="Cleanup"
      desc="Preview and permanently delete old runs with their dependent benchmark references and any existing workspace directories."
      last
    >
      <SettingRowExpanded
        label="Delete old runs"
        hint="This operation is destructive. Preview first, then confirm deletion."
        action={(
          <Space>
            <Button onClick={previewPurge} loading={previewLoading} disabled={readOnly || !purgeCutoff || purgeLoading}>
              Preview
            </Button>
            <Button
              danger
              type="primary"
              onClick={applyPurge}
              loading={purgeLoading}
              disabled={readOnly || !purgePreview || purgePreview.candidate_run_count === 0 || previewLoading}
            >
              Delete
            </Button>
          </Space>
        )}
      >
        <Space direction="vertical" size={12} style={{ width: '100%' }}>
          <DatePicker
            showTime
            value={purgeCutoff}
            onChange={setPurgeCutoff}
            disabled={readOnly}
            style={{ width: '100%' }}
          />
          {purgePreview && (
            <Descriptions column={1} bordered size="small">
              <Descriptions.Item label="Runs to delete">{purgePreview.candidate_run_count}</Descriptions.Item>
              <Descriptions.Item label="Benchmark refs to delete">{purgePreview.benchmark_reference_count}</Descriptions.Item>
              <Descriptions.Item label="Workspace directories">{purgePreview.workspace_directory_count}</Descriptions.Item>
            </Descriptions>
          )}
        </Space>
      </SettingRowExpanded>
    </SettingSection>
  );
}

function WebhooksSection({ readOnly }) {
  const [settings, setSettings] = useState({ inbound_enabled: false, outbound_enabled: false });
  const [outboundHooks, setOutboundHooks] = useState([]);
  const [inboundHooks, setInboundHooks] = useState([]);
  const [loading, setLoading] = useState(false);
  const [settingsSaving, setSettingsSaving] = useState(false);
  const [outboundForm] = Form.useForm();
  const [inboundForm] = Form.useForm();
  const [outboundModalOpen, setOutboundModalOpen] = useState(false);
  const [inboundModalOpen, setInboundModalOpen] = useState(false);
  const [editingOutbound, setEditingOutbound] = useState(null);
  const [editingInbound, setEditingInbound] = useState(null);

  const normalizeSettings = (data) => ({
    inbound_enabled: Boolean(data?.inbound_enabled),
    outbound_enabled: Boolean(data?.outbound_enabled),
  });

  const loadHooks = async () => {
    const [outboundData, inboundData] = await Promise.all([
      apiRequest('/webhooks/outbound'),
      apiRequest('/webhooks/inbound'),
    ]);
    setOutboundHooks(Array.isArray(outboundData) ? outboundData : []);
    setInboundHooks(Array.isArray(inboundData) ? inboundData : []);
  };

  const load = async () => {
    setLoading(true);
    try {
      const settingsData = await apiRequest('/webhooks/settings');
      const nextSettings = normalizeSettings(settingsData);
      setSettings(nextSettings);
      await loadHooks();
    } catch (err) {
      message.errorFrom(err, 'Failed to load webhooks');
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => { load(); }, []);

  const saveSettings = async () => {
    setSettingsSaving(true);
    try {
      const saved = await apiRequest('/webhooks/settings', { method: 'PUT', body: JSON.stringify(settings) });
      const nextSettings = normalizeSettings(saved || settings);
      setSettings(nextSettings);
      message.success('Webhook settings saved');
    } catch (err) {
      message.errorFrom(err, 'Failed to save webhook settings');
    } finally {
      setSettingsSaving(false);
    }
  };

  const openOutboundModal = (record = null) => {
    setEditingOutbound(record);
    outboundForm.setFieldsValue(record ? {
      name: record.name,
      display_name: record.display_name,
      event: record.event,
      method: record.method || 'POST',
      url: record.url,
      header_name: record.header_name || '',
      token: '',
    } : { method: 'POST', header_name: '' });
    setOutboundModalOpen(true);
  };

  const openInboundModal = (record = null) => {
    setEditingInbound(record);
    inboundForm.setFieldsValue(record ? {
      name: record.name,
      display_name: record.display_name,
      require_api_key: Boolean(record.require_api_key),
    } : { require_api_key: false });
    setInboundModalOpen(true);
  };

  const submitOutbound = async () => {
    const values = await outboundForm.validateFields();
    const payload = {
      ...values,
      header_name: values.header_name?.trim() || undefined,
    };
    const url = editingOutbound ? `/webhooks/outbound/${editingOutbound.id}` : '/webhooks/outbound';
    await apiRequest(url, { method: editingOutbound ? 'PUT' : 'POST', body: JSON.stringify(payload) });
    outboundForm.resetFields();
    setOutboundModalOpen(false);
    setEditingOutbound(null);
    await loadHooks();
  };

  const submitInbound = async () => {
    const values = await inboundForm.validateFields();
    const url = editingInbound ? `/webhooks/inbound/${editingInbound.id}` : '/webhooks/inbound';
    await apiRequest(url, { method: editingInbound ? 'PUT' : 'POST', body: JSON.stringify(values) });
    inboundForm.resetFields();
    setInboundModalOpen(false);
    setEditingInbound(null);
    await loadHooks();
  };

  const deleteOutbound = (record) => {
    Modal.confirm({
      title: 'Delete outgoing hook?',
      content: `Hook "${record.name}" will be removed from the catalog.`,
      okText: 'Delete',
      okButtonProps: { danger: true },
      onOk: async () => {
        await apiRequest(`/webhooks/outbound/${record.id}`, { method: 'DELETE' });
        await loadHooks();
      },
    });
  };

  const deleteInbound = (record) => {
    Modal.confirm({
      title: 'Delete incoming hook?',
      content: `Hook "${record.name}" will stop accepting receiver calls.`,
      okText: 'Delete',
      okButtonProps: { danger: true },
      onOk: async () => {
        await apiRequest(`/webhooks/inbound/${record.id}`, { method: 'DELETE' });
        await loadHooks();
      },
    });
  };

  return (
    <>
      <HeaderActionsPortal>
        <div className="page-header page-header-controls">
          <Button type="primary" loading={settingsSaving} onClick={saveSettings} disabled={readOnly}>
            Save
          </Button>
        </div>
      </HeaderActionsPortal>
      <Space direction="vertical" size={16} style={{ width: '100%' }}>
        <SettingSection title="Settings" desc="Global webhook switches.">
          <SettingRow label="Inbound hook" hint="If off, incoming webhook calls are rejected.">
            <Switch
              checked={settings.inbound_enabled}
              onChange={(checked) => setSettings((current) => ({ ...current, inbound_enabled: checked }))}
              disabled={readOnly}
            />
          </SettingRow>
          <SettingRow label="Outbound hook" hint="If off, run events are not sent to configured outbound hooks.">
            <Switch
              checked={settings.outbound_enabled}
              onChange={(checked) => setSettings((current) => ({ ...current, outbound_enabled: checked }))}
              disabled={readOnly}
            />
          </SettingRow>
        </SettingSection>

        <SettingSection title="Outgoing hooks" desc="Run events sent to external URLs.">
          <div style={{ display: 'flex', justifyContent: 'flex-end', marginBottom: 12 }}>
            <Button onClick={() => openOutboundModal()} disabled={readOnly}>Add outgoing hook</Button>
          </div>
          <Table
            rowKey="id"
            size="small"
            loading={loading}
            pagination={false}
            dataSource={outboundHooks}
            columns={[
              { title: 'Name', dataIndex: 'name' },
              { title: 'Event', dataIndex: 'event' },
              { title: 'Method', dataIndex: 'method' },
              { title: 'URL', dataIndex: 'url', ellipsis: true },
              { title: 'Header', dataIndex: 'header_name' },
              { title: 'Header value', render: (_, row) => row.token_masked ? <Tag>masked</Tag> : '—' },
              {
                title: '',
                width: 140,
                render: (_, row) => (
                  <Space size={6}>
                    <Button size="small" onClick={() => openOutboundModal(row)} disabled={readOnly}>Edit</Button>
                    <Button size="small" danger onClick={() => deleteOutbound(row)} disabled={readOnly}>Delete</Button>
                  </Space>
                ),
              },
            ]}
          />
        </SettingSection>

        <SettingSection title="Incoming hooks" desc="Receiver URLs for CI systems.">
          <div style={{ display: 'flex', justifyContent: 'flex-end', marginBottom: 12 }}>
            <Button onClick={() => openInboundModal()} disabled={readOnly}>Add incoming hook</Button>
          </div>
          <Table
            rowKey="id"
            size="small"
            loading={loading}
            pagination={false}
            dataSource={inboundHooks}
            columns={[
              { title: 'Name', dataIndex: 'name' },
              { title: 'URL', dataIndex: 'inbound_url' },
              { title: 'Auth', render: (_, row) => row.require_api_key ? <Tag color="blue">API key</Tag> : <Tag>Public</Tag> },
              {
                title: '',
                width: 140,
                render: (_, row) => (
                  <Space size={6}>
                    <Button size="small" onClick={() => openInboundModal(row)} disabled={readOnly}>Edit</Button>
                    <Button size="small" danger onClick={() => deleteInbound(row)} disabled={readOnly}>Delete</Button>
                  </Space>
                ),
              },
            ]}
          />
        </SettingSection>
        <Modal
          title={editingOutbound ? 'Edit outgoing hook' : 'Add outgoing hook'}
          open={outboundModalOpen}
          onCancel={() => { setOutboundModalOpen(false); setEditingOutbound(null); outboundForm.resetFields(); }}
          onOk={submitOutbound}
          okText={editingOutbound ? 'Save' : 'Add'}
          okButtonProps={{ disabled: readOnly }}
        >
          <Form form={outboundForm} layout="vertical" disabled={readOnly}>
            <Form.Item label="Name" name="name" rules={HOOK_NAME_RULES}><Input placeholder="hook-name" /></Form.Item>
            <Form.Item label="Display name" name="display_name" rules={[{ required: true }]}><Input /></Form.Item>
            <Row gutter={16}>
              <Col xs={24} md={12}>
                <Form.Item label="Event" name="event" rules={[{ required: true }]}><Select options={['RUN_STARTED', 'RUN_COMPLETED', 'RUN_FAILED', 'RUN_CANCELLED', 'GATE_WAITING', 'GATE_DECIDED', 'PUBLISH_COMPLETED', 'PUBLISH_FAILED'].map((value) => ({ value, label: value }))} /></Form.Item>
              </Col>
              <Col xs={24} md={12}>
                <Form.Item label="Method" name="method" rules={[{ required: true }]}><Select options={['POST', 'GET', 'PUT'].map((value) => ({ value, label: value }))} /></Form.Item>
              </Col>
            </Row>
            <Form.Item label="URL" name="url" rules={[{ required: true }]}><Input /></Form.Item>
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
                      validator(_, value) {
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
                  <Input.Password placeholder={editingOutbound?.token_masked ? 'Leave empty to clear header value' : ''} />
                </Form.Item>
              </Col>
            </Row>
          </Form>
        </Modal>
        <Modal
          title={editingInbound ? 'Edit incoming hook' : 'Add incoming hook'}
          open={inboundModalOpen}
          onCancel={() => { setInboundModalOpen(false); setEditingInbound(null); inboundForm.resetFields(); }}
          onOk={submitInbound}
          okText={editingInbound ? 'Save' : 'Add'}
          okButtonProps={{ disabled: readOnly }}
        >
          <Form form={inboundForm} layout="vertical" disabled={readOnly}>
            <Form.Item label="Name" name="name" rules={HOOK_NAME_RULES}><Input placeholder="hook-name" /></Form.Item>
            <Form.Item label="Display name" name="display_name" rules={[{ required: true }]}><Input /></Form.Item>
            <Form.Item label="Require API key" name="require_api_key" valuePropName="checked"><Switch /></Form.Item>
          </Form>
        </Modal>
      </Space>
    </>
  );
}

export default function Settings() {
  const { user } = useAuth();
  const [activeSection, setActiveSection] = useState('Runtime Settings');
  const [form] = Form.useForm();
  const [providerForm] = Form.useForm();
  const { isDark } = useThemeMode();
  const monacoTheme = getMonacoThemeName(isDark);
  const [loading, setLoading] = useState(true);
  const [saving, setSaving] = useState(false);
  const [initialValues, setInitialValues] = useState(null);
  const [scmProviderOptions, setScmProviderOptions] = useState([]);
  const [scmProviderConfigs, setScmProviderConfigs] = useState([]);
  const [providerModalOpen, setProviderModalOpen] = useState(false);
  const [editingProvider, setEditingProvider] = useState(null);
  const [deleteProviderTarget, setDeleteProviderTarget] = useState(null);
  const [deleteProviderUsage, setDeleteProviderUsage] = useState({ projects: [], catalog: false });
  const [deleteProviderLoading, setDeleteProviderLoading] = useState(false);
  const [repairModalOpen, setRepairModalOpen] = useState(false);
  const [commandAgent, setCommandAgent] = useState(null);
  const [agentSettingsJsonValue, setAgentSettingsJsonValue] = useState('');
  const [agentSettingsJsonEnabledValue, setAgentSettingsJsonEnabledValue] = useState(false);
  const [codingAgentValue, setCodingAgentValue] = useState('qwen');
  const [acpStatus, setAcpStatus] = useState(null);
  const [apiKeyCreateOpen, setApiKeyCreateOpen] = useState(false);
  const isReadOnlySettings = !canEditSettings(user);
  const isReadOnlyMcpSettings = !canManageMcpSettings(user);
  const selectedProviderType = Form.useWatch('scm_provider', providerForm);
  const selectedProviderTypeOption = scmProviderOptions.find((option) => option.value === selectedProviderType);

  const load = async () => {
    setLoading(true);
    try {
      const data = await apiRequest('/settings/runtime');
      apiRequest('/runtime/acp/processes').then(setAcpStatus).catch(() => setAcpStatus(null));
      const configuredProviders = await apiRequest('/settings/scm-providers').catch(() => []);
      const providers = Array.isArray(data?.scm_providers) ? data.scm_providers : [];
      const selectedProvider = providers.find((provider) => provider.value === data?.scm_provider)
        || providers.find((provider) => provider.default_provider)
        || providers[0]
        || null;
      const nextAgentSettingsJson = typeof data?.agent_settings_json === 'string' ? data.agent_settings_json : '';
      const nextAgentSettingsJsonEnabled = Boolean(data?.agent_settings_json_enabled);
      const values = {
        workspace_root: data?.workspace_root || '/tmp/workspace',
        coding_agent: data?.coding_agent || 'qwen',
        ai_timeout_seconds: data?.ai_timeout_seconds ?? 900,
        acp_idle_timeout_seconds: data?.acp_idle_timeout_seconds ?? 1800,
        acp_gate_idle_timeout_seconds: data?.acp_gate_idle_timeout_seconds ?? 180,
        acp_max_live_processes: data?.acp_max_live_processes ?? 4,
        allow_parallel_runs: Boolean(data?.allow_parallel_runs),
        prompt_language: data?.prompt_language || 'en',
        agent_launch_command: data?.agent_launch_command || defaultAgentLaunchCommand(data?.coding_agent || 'qwen'),
        agent_settings_json: nextAgentSettingsJson,
        agent_settings_json_enabled: nextAgentSettingsJsonEnabled,
        agent_login_shell_enabled: data?.agent_login_shell_enabled ?? true,
        catalog_repo_url: data?.catalog_repo_url || DEFAULT_CATALOG_REPO_URL,
        catalog_default_branch: data?.catalog_default_branch || 'main',
        catalog_verify_checksum: data?.catalog_verify_checksum ?? true,
        catalog_scm_provider_id: data?.catalog_scm_provider_id || '',
        git_username: data?.git_username || '',
        scm_provider: data?.scm_provider || selectedProvider?.value || '',
        scm_api_base_url: data?.scm_api_base_url || selectedProvider?.default_api_base_url || '',
        scm_api_token: data?.scm_api_token || '',
        local_git_username: data?.local_git_username || '',
        local_git_email: data?.local_git_email || '',
      };
      setInitialValues(values);
      setScmProviderOptions(providers);
      setScmProviderConfigs(Array.isArray(configuredProviders) ? configuredProviders : []);
      setCommandAgent(values.coding_agent);
      setCodingAgentValue(values.coding_agent);
      setAgentSettingsJsonValue(nextAgentSettingsJson);
      setAgentSettingsJsonEnabledValue(nextAgentSettingsJsonEnabled);
      form.setFieldsValue(values);
    } catch (err) {
      message.errorFrom(err, 'Failed to load settings');
      const fallback = {
        workspace_root: '/tmp/workspace',
        coding_agent: 'qwen',
        ai_timeout_seconds: 900,
        acp_idle_timeout_seconds: 1800,
        acp_gate_idle_timeout_seconds: 180,
        acp_max_live_processes: 4,
        allow_parallel_runs: false,
        prompt_language: 'en',
        agent_launch_command: defaultAgentLaunchCommand('qwen'),
        agent_settings_json: '',
        agent_settings_json_enabled: false,
        agent_login_shell_enabled: true,
        catalog_repo_url: DEFAULT_CATALOG_REPO_URL,
        catalog_default_branch: 'main',
        catalog_verify_checksum: true,
        catalog_scm_provider_id: '',
        git_username: '',
        scm_provider: '',
        scm_api_base_url: '',
        scm_api_token: '',
        local_git_username: '',
        local_git_email: '',
      };
      setInitialValues(fallback);
      setScmProviderOptions([]);
      setScmProviderConfigs([]);
      setCommandAgent('qwen');
      setCodingAgentValue('qwen');
      setAgentSettingsJsonValue('');
      setAgentSettingsJsonEnabledValue(false);
      form.setFieldsValue(fallback);
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => { load(); }, []);

  useEffect(() => {
    let active = true;
    const loadAgentCommand = async () => {
      if (!codingAgentValue || !initialValues) return;
      if (codingAgentValue === commandAgent) return;
      try {
        const data = await apiRequest(`/settings/runtime/agent-command?coding_agent=${encodeURIComponent(codingAgentValue)}`);
        if (!active) return;
        const nextAgentSettingsJson = typeof data?.agent_settings_json === 'string' ? data.agent_settings_json : '';
        const nextAgentSettingsJsonEnabled = Boolean(data?.agent_settings_json_enabled);
        form.setFieldValue('agent_launch_command', data?.agent_launch_command || defaultAgentLaunchCommand(codingAgentValue));
        form.setFieldValue('agent_settings_json', nextAgentSettingsJson);
        form.setFieldValue('agent_settings_json_enabled', nextAgentSettingsJsonEnabled);
        setAgentSettingsJsonValue(nextAgentSettingsJson);
        setAgentSettingsJsonEnabledValue(nextAgentSettingsJsonEnabled);
        setCommandAgent(String(data?.coding_agent || codingAgentValue).trim().toLowerCase());
      } catch (err) {
        if (!active) return;
        form.setFieldValue('agent_launch_command', defaultAgentLaunchCommand(codingAgentValue));
        form.setFieldValue('agent_settings_json', '');
        form.setFieldValue('agent_settings_json_enabled', false);
        setAgentSettingsJsonValue('');
        setAgentSettingsJsonEnabledValue(false);
        setCommandAgent(String(codingAgentValue).trim().toLowerCase());
        message.errorFrom(err, 'Failed to load agent commands');
      }
    };
    loadAgentCommand();
    return () => { active = false; };
  }, [codingAgentValue, commandAgent, form, initialValues]);

  const handleSave = async () => {
    if (isReadOnlySettings) return;
    try {
      const values = await form.validateFields();
      const agent = values.coding_agent || 'qwen';
      const isRuntimeSection = activeSection === 'Runtime Settings';
      const isCatalogSection = activeSection === 'Catalog Settings' || activeSection === 'Git Settings';
      setSaving(true);
      if (isRuntimeSection) {
        await apiRequest('/settings/runtime', {
          method: 'PUT',
          body: JSON.stringify({
            workspace_root: values.workspace_root,
            coding_agent: agent,
            ai_timeout_seconds: values.ai_timeout_seconds,
            acp_idle_timeout_seconds: values.acp_idle_timeout_seconds,
            acp_gate_idle_timeout_seconds: values.acp_gate_idle_timeout_seconds,
            acp_max_live_processes: values.acp_max_live_processes,
            allow_parallel_runs: values.allow_parallel_runs ?? false,
            prompt_language: values.prompt_language,
            agent_launch_command: values.agent_launch_command ?? defaultAgentLaunchCommand(agent),
            agent_settings_json: agentSettingsJsonValue,
            agent_settings_json_enabled: agentSettingsJsonEnabledValue,
            agent_login_shell_enabled: values.agent_login_shell_enabled ?? true,
          }),
        });
      }
      if (isCatalogSection) {
        await apiRequest('/settings/catalog', {
          method: 'PUT',
          body: JSON.stringify({
            catalog_repo_url: values.catalog_repo_url,
            catalog_default_branch: values.catalog_default_branch,
            catalog_verify_checksum: values.catalog_verify_checksum ?? true,
            catalog_scm_provider_id: values.catalog_scm_provider_id || null,
            local_git_username: values.local_git_username,
            local_git_email: values.local_git_email,
          }),
        });
      }
      message.success('Settings saved');
    } catch (err) {
      if (err?.errorFields) return;
      message.errorFrom(err, 'Failed to save settings');
    } finally {
      setSaving(false);
    }
  };

  const runRepair = async (mode) => {
    if (isReadOnlySettings) return;
    try {
      setSaving(true);
      const result = await apiRequest('/settings/catalog/repair', {
        method: 'PUT',
        body: JSON.stringify({ mode }),
      });
      const summary = [
        `Status: ${result?.status || 'unknown'}`,
        `Mode: ${result?.mode || 'unknown'}`,
        `Scanned: skills=${result?.scanned_skills ?? 0}, subagents=${result?.scanned_subagents ?? 0}, flows=${result?.scanned_flows ?? 0}`,
        `Merge: inserted=${result?.inserted ?? 0}, updated=${result?.updated ?? 0}, skipped=${result?.skipped ?? 0}`,
      ];
      const status = String(result?.status || '').toLowerCase();
      const errors = Array.isArray(result?.errors) ? result.errors : [];
      setRepairModalOpen(false);
      if (status === 'failed') {
        message.error(result?.message || 'Catalog repair failed');
      } else if (errors.length > 0 || status === 'completed_with_errors') {
        const errorPreview = errors.slice(0, 20).map((e) => `- ${e.path}: ${e.message}`).join('\n');
        Modal.warning({
          title: 'Catalog repair completed with errors',
          width: 880,
          content: (
            <div>
              <div>{summary.join(' | ')}</div>
              <pre style={{ whiteSpace: 'pre-wrap', marginTop: 12, maxHeight: 320, overflow: 'auto' }}>{errorPreview}</pre>
              {errors.length > 20 && <Text type="secondary">Showing first 20 of {errors.length} errors.</Text>}
            </div>
          ),
        });
      } else if (status === 'running') {
        message.warning(result?.message || 'Catalog repair is already running');
      } else {
        message.success(result?.message || 'Catalog repair completed');
      }
    } catch (err) {
      message.errorFrom(err, 'Failed to repair catalog');
    } finally {
      setSaving(false);
    }
  };

  const openProviderModal = (provider = null) => {
    const defaultProviderType = scmProviderOptions.find((option) => option.default_provider)?.value
      || scmProviderOptions[0]?.value
      || '';
    const providerType = provider?.scm_provider || defaultProviderType;
    const defaultApiBaseUrl = scmProviderOptions.find((option) => option.value === providerType)?.default_api_base_url || '';
    setEditingProvider(provider);
    providerForm.setFieldsValue({
      name: provider?.name || '',
      scm_provider: providerType,
      api_base_url: provider?.api_base_url || defaultApiBaseUrl,
      username: provider?.username || '',
      api_token: provider?.token_masked ? '********' : '',
    });
    setProviderModalOpen(true);
  };

  const submitProvider = async () => {
    if (isReadOnlySettings) return;
    try {
      const values = await providerForm.validateFields();
      const payload = {
        name: values.name?.trim(),
        scm_provider: values.scm_provider,
        api_base_url: values.api_base_url?.trim() || '',
        username: values.username?.trim() || '',
        api_token: editingProvider?.token_masked && values.api_token === '********'
          ? null
          : values.api_token ?? null,
      };
      const saved = await apiRequest(
        editingProvider ? `/settings/scm-providers/${editingProvider.id}` : '/settings/scm-providers',
        {
          method: editingProvider ? 'PATCH' : 'POST',
          body: JSON.stringify(payload),
        },
      );
      setScmProviderConfigs((current) => {
        if (!editingProvider) {
          return [...current, saved].sort((a, b) => String(a.name).localeCompare(String(b.name)));
        }
        return current.map((item) => (item.id === saved.id ? saved : item))
          .sort((a, b) => String(a.name).localeCompare(String(b.name)));
      });
      if (!form.getFieldValue('catalog_scm_provider_id')) {
        form.setFieldValue('catalog_scm_provider_id', saved.id);
      }
      setProviderModalOpen(false);
      setEditingProvider(null);
      providerForm.resetFields();
      message.success('SCM provider saved');
    } catch (err) {
      if (err?.errorFields) return;
      message.errorFrom(err, 'Failed to save SCM provider');
    }
  };

  const openDeleteProviderModal = async (provider) => {
    if (isReadOnlySettings) return;
    setDeleteProviderTarget(provider);
    setDeleteProviderUsage({
      projects: [],
      catalog: form.getFieldValue('catalog_scm_provider_id') === provider.id,
    });
    setDeleteProviderLoading(true);
    try {
      const projects = await apiRequest('/projects');
      const usedProjects = Array.isArray(projects)
        ? projects.filter((project) => project?.scm_provider_id === provider.id)
        : [];
      setDeleteProviderUsage({
        projects: usedProjects,
        catalog: form.getFieldValue('catalog_scm_provider_id') === provider.id,
      });
    } catch (err) {
      message.errorFrom(err, 'Failed to load SCM provider usage');
    } finally {
      setDeleteProviderLoading(false);
    }
  };

  const cancelDeleteProvider = () => {
    setDeleteProviderTarget(null);
    setDeleteProviderUsage({ projects: [], catalog: false });
    setDeleteProviderLoading(false);
  };

  const confirmDeleteProvider = async () => {
    if (isReadOnlySettings || !deleteProviderTarget) return;
    try {
      setDeleteProviderLoading(true);
      await apiRequest(`/settings/scm-providers/${deleteProviderTarget.id}`, { method: 'DELETE' });
      setScmProviderConfigs((current) => current.filter((provider) => provider.id !== deleteProviderTarget.id));
      if (form.getFieldValue('catalog_scm_provider_id') === deleteProviderTarget.id) {
        form.setFieldValue('catalog_scm_provider_id', '');
      }
      message.success('SCM provider deleted');
      cancelDeleteProvider();
    } catch (err) {
      message.errorFrom(err, 'Failed to delete SCM provider');
    } finally {
      setDeleteProviderLoading(false);
    }
  };

  const isFormSection = activeSection === 'Runtime Settings' || activeSection === 'Catalog Settings' || activeSection === 'Git Settings';
  const sectionMeta = SETTINGS_SECTIONS.find((s) => s.key === activeSection);

  return (
    <div className="settings-page">
      <HeaderActionsPortal>
        {isFormSection && (
          <div className="page-header page-header-controls">
            <Space>
              {activeSection === 'Catalog Settings' && (
                <Button onClick={() => setRepairModalOpen(true)} loading={saving} disabled={isReadOnlySettings}>Repair Catalog</Button>
              )}
              {activeSection === 'Git Settings' && (
                <Button onClick={() => openProviderModal()} disabled={isReadOnlySettings}>Add SCM provider</Button>
              )}
              <Button type="primary" onClick={handleSave} loading={saving} disabled={isReadOnlySettings}>Save</Button>
            </Space>
          </div>
        )}
        {activeSection === 'API Keys Settings' && (
          <div className="page-header page-header-controls">
            <Button type="primary" onClick={() => setApiKeyCreateOpen(true)} disabled={isReadOnlySettings}>Generate API Key</Button>
          </div>
        )}
      </HeaderActionsPortal>

      <div className="settings-body">
        <nav className="settings-subnav">
          {SETTINGS_SECTIONS.map(({ key }) => (
            <div
              key={key}
              className={`settings-subnav-item${activeSection === key ? ' active' : ''}`}
              onClick={() => setActiveSection(key)}
            >
              {key}
            </div>
          ))}
        </nav>

        <div className="settings-content">
          <div className="settings-section-header">
            <h1>{activeSection}</h1>
            <p>{sectionMeta?.desc}</p>
          </div>

          {!loading && initialValues && (
            <Form form={form} initialValues={initialValues} component={false} disabled={isReadOnlySettings}>
              {activeSection === 'Runtime Settings' && (
                <>
                  <SettingSection title="Agent" desc="Coding agent selection and workspace path.">
                    <SettingRow label="Workspace root" hint="Absolute path on the server where runtime creates the run workspace">
                      <Form.Item name="workspace_root" noStyle rules={[{ required: true }]}>
                        <Input style={{ width: 280 }} placeholder="/tmp/workspace" />
                      </Form.Item>
                    </SettingRow>
                    <SettingRow label="Coding agent" hint="Must match the flow's coding_agent setting">
                      <Form.Item name="coding_agent" noStyle>
                        <Select
                          style={{ width: 180 }}
                          onChange={(val) => setCodingAgentValue(val)}
                          options={[
                            { value: 'qwen', label: 'qwen' },
                            { value: 'gigacode', label: 'gigacode' },
                            { value: 'claude', label: 'claude' },
                            { value: 'codex', label: 'codex' },
                            { value: 'opencode', label: 'opencode' },
                          ]}
                        />
                      </Form.Item>
                    </SettingRow>
                    <SettingRow label="Prompt language" hint="Language used for AI prompt headers and instructions">
                      <Form.Item name="prompt_language" noStyle>
                        <Select
                          style={{ width: 180 }}
                          options={[
                            { value: 'en', label: 'English' },
                            { value: 'ru', label: 'Russian' },
                          ]}
                        />
                      </Form.Item>
                    </SettingRow>
                  </SettingSection>

                  <SettingSection title="Execution" desc="Timeout and parallelism controls.">
                    <SettingRow label="AI timeout" hint="Maximum wait time for AI node and command execution (seconds)">
                      <Form.Item name="ai_timeout_seconds" noStyle>
                        <InputNumber min={10} max={14400} style={{ width: 120 }} placeholder="900" />
                      </Form.Item>
                    </SettingRow>
                    <SettingRow label="ACP idle timeout" hint="Seconds to keep an idle ACP process alive while a run waits at a human gate">
                      <Form.Item name="acp_idle_timeout_seconds" noStyle>
                        <InputNumber min={30} max={86400} style={{ width: 120 }} placeholder="1800" />
                      </Form.Item>
                    </SettingRow>
                    <SettingRow label="ACP gate idle timeout" hint="Seconds to keep an idle gate ACP process alive after the last chat message">
                      <Form.Item name="acp_gate_idle_timeout_seconds" noStyle>
                        <InputNumber min={30} max={86400} style={{ width: 120 }} placeholder="180" />
                      </Form.Item>
                    </SettingRow>
                    <SettingRow label="ACP live process limit" hint="Maximum live ACP server processes in this backend JVM">
                      <Space size={10}>
                        <Form.Item name="acp_max_live_processes" noStyle>
                          <InputNumber min={1} max={64} style={{ width: 100 }} placeholder="4" />
                        </Form.Item>
                        <Tag color={acpStatus ? 'processing' : 'default'}>
                          {acpStatus ? `${acpStatus.live_processes}/${acpStatus.max_live_processes} live` : 'status unavailable'}
                        </Tag>
                      </Space>
                    </SettingRow>
                    <SettingRow label="Allow parallel runs" hint="If enabled, multiple runs can execute simultaneously (may cause merge conflicts)">
                      <Form.Item name="allow_parallel_runs" noStyle valuePropName="checked">
                        <Switch checkedChildren="On" unCheckedChildren="Off" />
                      </Form.Item>
                    </SettingRow>
                  </SettingSection>

                  <div style={{ borderTop: '1px solid color-mix(in oklab, var(--danger) 30%, transparent)', paddingTop: 20 }}>
                    <h3 style={{ margin: '0 0 4px', fontSize: 14, fontWeight: 600, color: 'var(--danger)' }}>Danger Zone</h3>
                    <p style={{ margin: '0 0 16px', color: 'var(--text-muted)', fontSize: 12.5 }}>
                      Override agent launch commands and settings file. Misconfiguration here will break all runs.
                    </p>
                    <div style={{ display: 'flex', flexDirection: 'column', gap: 24 }}>
                      <div>
                        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 10 }}>
                          <div>
                            <div style={{ fontSize: 13, fontWeight: 600 }}>Agent Commands</div>
                            <div style={{ fontSize: 11.5, color: 'var(--text-muted)', marginTop: 2 }}>Shell commands used to launch the coding agent</div>
                          </div>
                          <Button
                            type="primary"
                            size="small"
                            disabled={isReadOnlySettings}
                            onClick={() => {
                              form.setFieldValue('agent_launch_command', defaultAgentLaunchCommand(codingAgentValue || 'qwen'));
                            }}
                          >
                            Load Defaults
                          </Button>
                        </div>
                        <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
                          <SettingRow label="Load login profile" hint="On: use `bash -lc` (loads login profile). Off: use `bash -c` only.">
                            <Form.Item name="agent_login_shell_enabled" noStyle valuePropName="checked">
                              <Switch checkedChildren="On" unCheckedChildren="Off" />
                            </Form.Item>
                          </SettingRow>
                          <SettingRowExpanded
                            label="Launch command"
                            hint="ACP server command; prompt and model are sent through ACP, not shell placeholders"
                          >
                            <Form.Item name="agent_launch_command" noStyle trigger="onChange" getValueFromEvent={(v) => v ?? ''} getValueProps={(v) => ({ value: v ?? '' })}>
                              <Editor height="90px" language="shell" beforeMount={configureMonacoThemes} theme={monacoTheme} options={{ ...BASE_EDITOR_OPTIONS, readOnly: isReadOnlySettings }} />
                            </Form.Item>
                          </SettingRowExpanded>
                        </div>
                      </div>
                    </div>
                  </div>
                </>
              )}

              {activeSection === 'Catalog Settings' && (
                <SettingSection title="Repository" desc="Remote git repository used for catalog synchronization." last>
                  <SettingRow label="SCM provider" required>
                    <Form.Item
                      name="catalog_scm_provider_id"
                      rules={[{ required: true, message: 'Select SCM provider' }]}
                      style={{ marginBottom: 0 }}
                    >
                      <Select
                        style={{ width: 260 }}
                        placeholder="Select provider"
                        options={scmProviderConfigs.map((provider) => ({
                          value: provider.id,
                          label: provider.name,
                        }))}
                      />
                    </Form.Item>
                  </SettingRow>
                  <SettingRowExpanded label="Repository URL" hint="Remote git repository that stores published catalog versions">
                    <Form.Item name="catalog_repo_url" noStyle>
                      <Input placeholder="git@github.com:org/catalog.git" />
                    </Form.Item>
                  </SettingRowExpanded>
                  <SettingRow label="Default branch" hint="Branch used for catalog synchronization and publication">
                    <Form.Item name="catalog_default_branch" noStyle>
                      <Input style={{ width: 180 }} placeholder="main" />
                    </Form.Item>
                  </SettingRow>
                  <SettingRow label="Verify checksum" hint="If off, checksum mismatches are ignored during catalog repair">
                    <Form.Item name="catalog_verify_checksum" noStyle valuePropName="checked">
                      <Switch checkedChildren="On" unCheckedChildren="Off" />
                    </Form.Item>
                  </SettingRow>
                </SettingSection>
              )}

              {activeSection === 'Git Settings' && (
                <>
                  <SettingSection
                    title="SCM Providers"
                    desc="Reusable provider credentials for projects and catalog publication."
                  >
                    {scmProviderConfigs.length === 0 ? (
                      <div className="card-muted">No SCM providers configured.</div>
                    ) : scmProviderConfigs.map((provider) => {
                      const providerLabel = scmProviderOptions.find((option) => option.value === provider.scm_provider)?.label || provider.scm_provider;
                      return (
                        <details key={provider.id} style={{ border: '1px solid var(--border)', borderRadius: 6, background: 'var(--surface)', padding: '10px 12px' }}>
                          <summary style={{ display: 'flex', alignItems: 'center', gap: 10, cursor: 'pointer' }}>
                            <span style={{ fontWeight: 600, minWidth: 0 }}>{provider.name}</span>
                            <Tag>{providerLabel}</Tag>
                            <span className="mono" style={{ color: 'var(--text-muted)', overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                              {provider.api_base_url || '—'}
                            </span>
                            <Space size={6} style={{ marginLeft: 'auto' }}>
                              <Button
                                size="small"
                                onClick={(event) => {
                                  event.preventDefault();
                                  openProviderModal(provider);
                                }}
                                disabled={isReadOnlySettings}
                              >
                                Edit
                              </Button>
                              <Button
                                size="small"
                                danger
                                onClick={(event) => {
                                  event.preventDefault();
                                  openDeleteProviderModal(provider);
                                }}
                                disabled={isReadOnlySettings}
                              >
                                Delete
                              </Button>
                            </Space>
                          </summary>
                          <Descriptions size="small" column={1} style={{ marginTop: 10 }}>
                            <Descriptions.Item label="API base URL">{provider.api_base_url || '—'}</Descriptions.Item>
                            <Descriptions.Item label="SCM username">{provider.username || '—'}</Descriptions.Item>
                            <Descriptions.Item label="API token">{provider.token_masked ? '********' : '—'}</Descriptions.Item>
                          </Descriptions>
                        </details>
                      );
                    })}
                  </SettingSection>

                  <SettingSection title="Local Git" desc="Identity used for local git commits." last>
                    <SettingRow label="Username">
                      <Form.Item name="local_git_username" noStyle>
                        <Input style={{ width: 240 }} placeholder="hgsdlc" />
                      </Form.Item>
                    </SettingRow>
                    <SettingRow label="Email">
                      <Form.Item name="local_git_email" noStyle>
                        <Input style={{ width: 240 }} placeholder="hgsdlc@email.com" />
                      </Form.Item>
                    </SettingRow>
                  </SettingSection>
                </>
              )}
            </Form>
          )}

          {loading && (
            <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
              {[1, 2, 3].map((i) => (
                <div key={i} style={{ height: 44, background: 'var(--surface)', border: '1px solid var(--border)', borderRadius: 6, opacity: 0.5 }} />
              ))}
            </div>
          )}

          {!isFormSection && !loading && activeSection === 'API Keys Settings' && (
            <ApiKeysSection
              readOnly={isReadOnlySettings}
              createOpen={apiKeyCreateOpen}
              onCloseCreate={() => setApiKeyCreateOpen(false)}
            />
          )}

          {!isFormSection && !loading && activeSection === 'System Cleanup' && (
            <CleanupSection readOnly={isReadOnlySettings} />
          )}

          {!isFormSection && !loading && activeSection === 'Webhooks Settings' && (
            <WebhooksSection readOnly={isReadOnlySettings} />
          )}

          {!isFormSection && !loading && activeSection === 'MCP Servers' && (
            <McpServersSection readOnly={isReadOnlyMcpSettings} monacoTheme={monacoTheme} />
          )}

          {!isFormSection && !loading && activeSection !== 'API Keys Settings' && activeSection !== 'System Cleanup' && activeSection !== 'Webhooks Settings' && activeSection !== 'MCP Servers' && (
            <div className="settings-stub">{activeSection} · coming soon</div>
          )}
        </div>
      </div>

      <RepairCatalogModal
        open={repairModalOpen}
        onClose={() => setRepairModalOpen(false)}
        onRepair={runRepair}
        loading={saving}
        readOnly={isReadOnlySettings}
      />
      <Modal
        title={editingProvider ? 'Edit SCM provider' : 'Add SCM provider'}
        open={providerModalOpen}
        onCancel={() => {
          setProviderModalOpen(false);
          setEditingProvider(null);
          providerForm.resetFields();
        }}
        onOk={submitProvider}
        okText={editingProvider ? 'Save' : 'Add'}
        okButtonProps={{ disabled: isReadOnlySettings }}
      >
        <Form form={providerForm} layout="vertical" disabled={isReadOnlySettings}>
          <Form.Item label="Name" name="name" rules={[{ required: true, message: 'Enter provider name' }]}>
            <Input placeholder="GitHub Enterprise" />
          </Form.Item>
          <Form.Item label="SCM provider" name="scm_provider" rules={[{ required: true, message: 'Select SCM provider' }]}>
            <Select
              options={scmProviderOptions.map((provider) => ({
                value: provider.value,
                label: provider.label,
              }))}
              onChange={(value) => {
                const nextProvider = scmProviderOptions.find((provider) => provider.value === value);
                providerForm.setFieldValue('api_base_url', nextProvider?.default_api_base_url || '');
              }}
            />
          </Form.Item>
          <Form.Item label="API base URL" name="api_base_url">
            <Input placeholder={selectedProviderTypeOption?.default_api_base_url || 'https://api.github.com'} />
          </Form.Item>
          <Form.Item label="SCM username" name="username">
            <Input placeholder="git-bot" />
          </Form.Item>
          <Form.Item label="API token" name="api_token">
            <Input.Password
              placeholder={editingProvider?.token_masked ? 'Saved token' : 'API token'}
              visibilityToggle={!editingProvider}
            />
          </Form.Item>
        </Form>
      </Modal>
      <Modal
        title="Delete SCM provider"
        open={Boolean(deleteProviderTarget)}
        onCancel={cancelDeleteProvider}
        onOk={confirmDeleteProvider}
        okText="Delete"
        okButtonProps={{ danger: true, loading: deleteProviderLoading, disabled: isReadOnlySettings }}
        cancelText="Cancel"
        confirmLoading={deleteProviderLoading}
      >
        <div style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
          <Text>
            Delete SCM provider <Text strong>{deleteProviderTarget?.name}</Text>?
          </Text>
          <Text type="warning">
            After deletion, assign another provider before running affected projects or publishing the catalog.
          </Text>
          {deleteProviderUsage.projects.length > 0 && (
            <div>
              <Text strong>Projects using this provider:</Text>
              <ul style={{ margin: '6px 0 0 18px', padding: 0 }}>
                {deleteProviderUsage.projects.map((project) => (
                  <li key={project.id}>{project.name || project.id}</li>
                ))}
              </ul>
            </div>
          )}
          {deleteProviderUsage.catalog && (
            <Text>Catalog Settings uses this provider.</Text>
          )}
          {!deleteProviderLoading && deleteProviderUsage.projects.length === 0 && !deleteProviderUsage.catalog && (
            <Text type="secondary">No projects or catalog settings currently use this provider.</Text>
          )}
        </div>
      </Modal>
    </div>
  );
}
