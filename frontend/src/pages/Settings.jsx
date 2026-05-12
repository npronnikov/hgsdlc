import { useEffect, useState } from 'react';
import { Button, Form, Input, InputNumber, Modal, Select, Space, Switch, Typography, message } from 'antd';
import Editor from '@monaco-editor/react';
import HeaderActionsPortal from '../components/HeaderActionsPortal.jsx';
import { apiRequest } from '../api/request.js';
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
  { key: 'API Keys', desc: 'Programmatic access tokens for CI and service accounts.' },
  { key: 'Webhooks', desc: 'Outbound event notifications to external services.' },
];

function defaultAgentLaunchCommand(agent) {
  const n = String(agent || '').trim().toLowerCase();
  if (n === 'claude') return 'claude --dangerously-skip-permissions --output-format stream-json -p {{PROMPT}}';
  if (n === 'gigacode') return 'gigacode -p {{PROMPT}} --approval-mode auto-edit --output-format stream-json --include-partial-messages';
  return 'qwen --approval-mode yolo --channel CI --output-format stream-json --include-partial-messages {{PROMPT}}';
}

function defaultAgentInitCommand(agent) {
  const n = String(agent || '').trim().toLowerCase();
  if (n === 'claude') return 'claude -p "/init" --permission-mode acceptEdits';
  if (n === 'gigacode') return 'gigacode -p "/init" --approval-mode auto-edit';
  return 'qwen -p "/init" --approval-mode yolo';
}

function defaultAgentSettingsJsonTemplate(agent) {
  const n = String(agent || '').trim().toLowerCase();
  if (n === 'claude') return '{\n  "agent": "claude",\n  "dangerously_skip_permissions": true,\n  "output_format": "stream-json"\n}\n';
  if (n === 'gigacode') return '{\n  "agent": "gigacode",\n  "approval_mode": "auto-edit",\n  "output_format": "stream-json",\n  "include_partial_messages": true\n}\n';
  return '{\n  "agent": "qwen",\n  "approval_mode": "yolo",\n  "channel": "CI",\n  "output_format": "stream-json",\n  "include_partial_messages": true\n}\n';
}

function SettingSection({ title, desc, children, last }) {
  return (
    <div style={{ marginBottom: last ? 0 : 28, paddingBottom: last ? 0 : 24, borderBottom: last ? 'none' : '1px solid var(--border)' }}>
      <h3 style={{ margin: '0 0 4px', fontSize: 14, fontWeight: 600 }}>{title}</h3>
      {desc && <p style={{ margin: '0 0 14px', color: 'var(--text-muted)', fontSize: 12.5 }}>{desc}</p>}
      <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
        {children}
      </div>
    </div>
  );
}

function SettingRow({ label, hint, children }) {
  return (
    <div style={{ display: 'flex', alignItems: 'center', gap: 14, padding: '10px 12px', border: '1px solid var(--border)', borderRadius: 6, background: 'var(--surface)' }}>
      <div style={{ flex: '1 1 0%', minWidth: 0 }}>
        <div style={{ fontSize: 13, fontWeight: 500 }}>{label}</div>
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

function RepairCatalogModal({ open, onClose, onRepair, loading }) {
  const [mode, setMode] = useState('pull_remote');
  const descriptions = {
    pull_remote: 'Pulls latest versions from the remote git repository and merges them into the local catalog index.',
    full_repair: 'Deletes all local catalog items (team/non-remote), then rebuilds the index from the remote git mirror. This is a destructive operation.',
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

export default function Settings() {
  const [activeSection, setActiveSection] = useState('Runtime Settings');
  const [form] = Form.useForm();
  const { isDark } = useThemeMode();
  const monacoTheme = getMonacoThemeName(isDark);
  const [loading, setLoading] = useState(true);
  const [saving, setSaving] = useState(false);
  const [initialValues, setInitialValues] = useState(null);
  const [repairModalOpen, setRepairModalOpen] = useState(false);
  const [commandAgent, setCommandAgent] = useState(null);
  const [agentSettingsDefaults, setAgentSettingsDefaults] = useState(defaultAgentSettingsJsonTemplate('qwen'));
  const [codingAgentValue, setCodingAgentValue] = useState('qwen');

  const load = async () => {
    setLoading(true);
    try {
      const data = await apiRequest('/settings/runtime');
      const values = {
        workspace_root: data?.workspace_root || '/tmp/workspace',
        coding_agent: data?.coding_agent || 'qwen',
        ai_timeout_seconds: data?.ai_timeout_seconds ?? 900,
        allow_parallel_runs: Boolean(data?.allow_parallel_runs),
        prompt_language: data?.prompt_language || 'en',
        agent_launch_command: data?.agent_launch_command || defaultAgentLaunchCommand(data?.coding_agent || 'qwen'),
        agent_init_command: data?.agent_init_command || defaultAgentInitCommand(data?.coding_agent || 'qwen'),
        auto_init_when_no_rule: Boolean(data?.auto_init_when_no_rule),
        agent_settings_json: typeof data?.agent_settings_json === 'string' ? data.agent_settings_json : '',
        agent_settings_json_enabled: Boolean(data?.agent_settings_json_enabled),
        catalog_repo_url: data?.catalog_repo_url || DEFAULT_CATALOG_REPO_URL,
        catalog_default_branch: data?.catalog_default_branch || 'main',
        catalog_verify_checksum: data?.catalog_verify_checksum ?? true,
        git_username: data?.git_username || '',
        scm_provider: data?.scm_provider || 'github',
        scm_api_base_url: data?.scm_api_base_url || 'https://api.github.com',
        scm_api_token: data?.scm_api_token || '',
        local_git_username: data?.local_git_username || '',
        local_git_email: data?.local_git_email || '',
      };
      setInitialValues(values);
      setCommandAgent(values.coding_agent);
      setCodingAgentValue(values.coding_agent);
      setAgentSettingsDefaults(data?.agent_settings_json_template || defaultAgentSettingsJsonTemplate(values.coding_agent));
      form.setFieldsValue(values);
    } catch (err) {
      message.error(err.message || 'Failed to load settings');
      const fallback = {
        workspace_root: '/tmp/workspace',
        coding_agent: 'qwen',
        ai_timeout_seconds: 900,
        allow_parallel_runs: false,
        prompt_language: 'en',
        agent_launch_command: defaultAgentLaunchCommand('qwen'),
        agent_init_command: defaultAgentInitCommand('qwen'),
        auto_init_when_no_rule: false,
        agent_settings_json: '',
        agent_settings_json_enabled: false,
        catalog_repo_url: DEFAULT_CATALOG_REPO_URL,
        catalog_default_branch: 'main',
        catalog_verify_checksum: true,
        git_username: '',
        scm_provider: 'github',
        scm_api_base_url: 'https://api.github.com',
        scm_api_token: '',
        local_git_username: '',
        local_git_email: '',
      };
      setInitialValues(fallback);
      setCommandAgent('qwen');
      setCodingAgentValue('qwen');
      setAgentSettingsDefaults(defaultAgentSettingsJsonTemplate('qwen'));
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
        form.setFieldValue('agent_launch_command', data?.agent_launch_command || defaultAgentLaunchCommand(codingAgentValue));
        form.setFieldValue('agent_init_command', data?.agent_init_command || defaultAgentInitCommand(codingAgentValue));
        form.setFieldValue('auto_init_when_no_rule', Boolean(data?.auto_init_when_no_rule));
        form.setFieldValue('agent_settings_json', typeof data?.agent_settings_json === 'string' ? data.agent_settings_json : '');
        form.setFieldValue('agent_settings_json_enabled', Boolean(data?.agent_settings_json_enabled));
        setAgentSettingsDefaults(data?.agent_settings_json_template || defaultAgentSettingsJsonTemplate(codingAgentValue));
        setCommandAgent(String(data?.coding_agent || codingAgentValue).trim().toLowerCase());
      } catch (err) {
        if (!active) return;
        form.setFieldValue('agent_launch_command', defaultAgentLaunchCommand(codingAgentValue));
        form.setFieldValue('agent_init_command', defaultAgentInitCommand(codingAgentValue));
        form.setFieldValue('auto_init_when_no_rule', false);
        form.setFieldValue('agent_settings_json', '');
        form.setFieldValue('agent_settings_json_enabled', false);
        setAgentSettingsDefaults(defaultAgentSettingsJsonTemplate(codingAgentValue));
        setCommandAgent(String(codingAgentValue).trim().toLowerCase());
        message.error(err.message || 'Failed to load agent commands');
      }
    };
    loadAgentCommand();
    return () => { active = false; };
  }, [codingAgentValue, commandAgent, form, initialValues]);

  const handleSave = async () => {
    try {
      const values = await form.validateFields();
      const agent = values.coding_agent || 'qwen';
      setSaving(true);
      await apiRequest('/settings/runtime', {
        method: 'PUT',
        body: JSON.stringify({
          workspace_root: values.workspace_root,
          coding_agent: agent,
          ai_timeout_seconds: values.ai_timeout_seconds,
          allow_parallel_runs: values.allow_parallel_runs ?? false,
          prompt_language: values.prompt_language,
          agent_launch_command: values.agent_launch_command ?? defaultAgentLaunchCommand(agent),
          agent_init_command: values.agent_init_command ?? defaultAgentInitCommand(agent),
          auto_init_when_no_rule: values.auto_init_when_no_rule ?? null,
          agent_settings_json: values.agent_settings_json,
          agent_settings_json_enabled: values.agent_settings_json_enabled ?? null,
        }),
      });
      await apiRequest('/settings/catalog', {
        method: 'PUT',
        body: JSON.stringify({
          catalog_repo_url: values.catalog_repo_url,
          catalog_default_branch: values.catalog_default_branch,
          catalog_verify_checksum: values.catalog_verify_checksum ?? true,
          git_username: values.git_username,
          scm_provider: values.scm_provider,
          scm_api_base_url: values.scm_api_base_url,
          scm_api_token: values.scm_api_token,
          local_git_username: values.local_git_username,
          local_git_email: values.local_git_email,
        }),
      });
      message.success('Settings saved');
    } catch (err) {
      if (err?.errorFields) return;
      message.error(err.message || 'Failed to save settings');
    } finally {
      setSaving(false);
    }
  };

  const runRepair = async (mode) => {
    try {
      setSaving(true);
      const result = await apiRequest('/settings/catalog/repair', {
        method: 'PUT',
        body: JSON.stringify({ mode }),
      });
      const summary = [
        `Status: ${result?.status || 'unknown'}`,
        `Mode: ${result?.mode || 'unknown'}`,
        `Scanned: rules=${result?.scanned_rules ?? 0}, skills=${result?.scanned_skills ?? 0}, flows=${result?.scanned_flows ?? 0}`,
        `Merge: inserted=${result?.inserted ?? 0}, updated=${result?.updated ?? 0}, skipped=${result?.skipped ?? 0}`,
      ];
      const errors = Array.isArray(result?.errors) ? result.errors : [];
      setRepairModalOpen(false);
      if (errors.length > 0) {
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
      } else {
        message.success(result?.message || 'Catalog repair completed');
      }
    } catch (err) {
      message.error(err.message || 'Failed to repair catalog');
    } finally {
      setSaving(false);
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
                <Button onClick={() => setRepairModalOpen(true)} loading={saving}>Repair catalog</Button>
              )}
              <Button type="primary" onClick={handleSave} loading={saving}>Save</Button>
            </Space>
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
            <Form form={form} initialValues={initialValues} component={false}>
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
                        <InputNumber min={10} max={7200} style={{ width: 120 }} placeholder="900" />
                      </Form.Item>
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
                            onClick={() => {
                              form.setFieldValue('agent_launch_command', defaultAgentLaunchCommand(codingAgentValue || 'qwen'));
                              form.setFieldValue('agent_init_command', defaultAgentInitCommand(codingAgentValue || 'qwen'));
                            }}
                          >
                            Load Defaults
                          </Button>
                        </div>
                        <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
                          <SettingRowExpanded
                            label="Launch command"
                            hint="Placeholders: {{PROMPT}}, {{PROMPT_FILE}}"
                          >
                            <Form.Item name="agent_launch_command" noStyle trigger="onChange" getValueFromEvent={(v) => v ?? ''} getValueProps={(v) => ({ value: v ?? '' })}>
                              <Editor height="90px" language="shell" beforeMount={configureMonacoThemes} theme={monacoTheme} options={BASE_EDITOR_OPTIONS} />
                            </Form.Item>
                          </SettingRowExpanded>
                          <SettingRowExpanded
                            label="Init command"
                            hint="Bootstrap before launch when flow has no rules. Placeholders: {{PROMPT}}, {{PROJECT_ROOT}}"
                          >
                            <Form.Item name="agent_init_command" noStyle trigger="onChange" getValueFromEvent={(v) => v ?? ''} getValueProps={(v) => ({ value: v ?? '' })}>
                              <Editor height="65px" language="shell" beforeMount={configureMonacoThemes} theme={monacoTheme} options={BASE_EDITOR_OPTIONS} />
                            </Form.Item>
                          </SettingRowExpanded>
                          <SettingRow label="Auto init when flow has no rules" hint="Runs init command before launch only when flow.rule_refs is empty">
                            <Form.Item name="auto_init_when_no_rule" noStyle valuePropName="checked">
                              <Switch />
                            </Form.Item>
                          </SettingRow>
                        </div>
                      </div>

                      <div>
                        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 10 }}>
                          <div>
                            <div style={{ fontSize: 13, fontWeight: 600 }}>Agent Settings JSON</div>
                            <div style={{ fontSize: 11.5, color: 'var(--text-muted)', marginTop: 2 }}>Written to .qwen/settings.json or .claude/settings.json inside the run workspace</div>
                          </div>
                          <Button
                            type="primary"
                            size="small"
                            onClick={() => form.setFieldValue('agent_settings_json', agentSettingsDefaults || '')}
                          >
                            Load Defaults
                          </Button>
                        </div>
                        <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
                          <div style={{ border: '1px solid var(--border)', borderRadius: 6, overflow: 'hidden' }}>
                            <Form.Item name="agent_settings_json" noStyle trigger="onChange" getValueFromEvent={(v) => v ?? ''} getValueProps={(v) => ({ value: v ?? '' })}>
                              <Editor height="260px" language="json" beforeMount={configureMonacoThemes} theme={monacoTheme} options={BASE_EDITOR_OPTIONS} />
                            </Form.Item>
                          </div>
                          <SettingRow label="Enable settings.json initialization" hint="Copies agent settings to the run workspace on startup">
                            <Form.Item name="agent_settings_json_enabled" noStyle valuePropName="checked">
                              <Switch />
                            </Form.Item>
                          </SettingRow>
                        </div>
                      </div>
                    </div>
                  </div>
                </>
              )}

              {activeSection === 'Catalog Settings' && (
                <SettingSection title="Repository" desc="Remote git repository used for catalog synchronization." last>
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
                  <SettingSection title="Remote Authentication" desc="Credentials for SCM API access and HTTPS push.">
                    <SettingRow label="SCM provider">
                      <Form.Item name="scm_provider" noStyle>
                        <Select
                          style={{ width: 180 }}
                          options={[
                            { value: 'github', label: 'GitHub' },
                            { value: 'gitea', label: 'Gitea' },
                          ]}
                        />
                      </Form.Item>
                    </SettingRow>
                    <SettingRowExpanded label="API base URL" hint="e.g. https://api.github.com or https://gitea.example.com/api/v1">
                      <Form.Item name="scm_api_base_url" noStyle>
                        <Input placeholder="https://api.github.com" />
                      </Form.Item>
                    </SettingRowExpanded>
                    <SettingRow label="SCM username">
                      <Form.Item name="git_username" noStyle>
                        <Input style={{ width: 240 }} placeholder="git-bot" />
                      </Form.Item>
                    </SettingRow>
                    <SettingRow label="API token" hint="Used for PR creation and HTTPS push">
                      <Form.Item name="scm_api_token" noStyle>
                        <Input.Password style={{ width: 240 }} placeholder="API token" />
                      </Form.Item>
                    </SettingRow>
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

          {!isFormSection && !loading && (
            <div className="settings-stub">{activeSection} · coming soon</div>
          )}
        </div>
      </div>

      <RepairCatalogModal
        open={repairModalOpen}
        onClose={() => setRepairModalOpen(false)}
        onRepair={runRepair}
        loading={saving}
      />
    </div>
  );
}
