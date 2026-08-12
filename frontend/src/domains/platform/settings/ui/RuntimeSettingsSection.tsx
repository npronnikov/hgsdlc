/**
 * RuntimeSettingsSection — state-less блок Runtime Settings.
 * Дословный порт из pages/Settings.jsx (JSX-блок activeSection === 'Runtime Settings').
 * Form.Item'ы завязаны на родительский <Form form={form}> из SettingsPage.
 *
 * «Interface language» — v2-only: в v1 такого ряда нет. LanguageSwitcher не является
 * Form.Item'ом (язык интерфейса меняется немедленно через setLocale, не требует Save),
 * поэтому на него не распространяется disabled родительской формы при read-only.
 */

import { Button, Form, Input, InputNumber, Select, Space, Switch, Tag } from 'antd';
import Editor from '@monaco-editor/react';
import { useTranslation } from 'react-i18next';
import { configureMonacoThemes, LanguageSwitcher } from '@shared/index';
import { BASE_EDITOR_OPTIONS } from '../lib';
import type { AcpStatus } from '../model';
import { SettingRow, SettingRowExpanded, SettingSection } from './SettingSection';

interface RuntimeSettingsSectionProps {
  readOnly: boolean;
  codingAgentValue: string;
  onCodingAgentChange: (value: string) => void;
  acpStatus: AcpStatus | null;
  agentSettingsDefaults: string;
  monacoTheme: string;
  onLoadAgentCommandDefaults: () => void;
  onLoadAgentSettingsDefaults: () => void;
}

export function RuntimeSettingsSection({
  readOnly,
  codingAgentValue,
  onCodingAgentChange,
  acpStatus,
  agentSettingsDefaults,
  monacoTheme,
  onLoadAgentCommandDefaults,
  onLoadAgentSettingsDefaults,
}: RuntimeSettingsSectionProps): JSX.Element {
  const { t } = useTranslation();
  // codingAgentValue/agentSettingsDefaults — используются только для документации
  // влияния кнопок load-defaults (callback'и в SettingsPage выполняют реальный setFieldValue).
  void codingAgentValue;
  void agentSettingsDefaults;

  return (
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
              onChange={onCodingAgentChange}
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
        <SettingRow label="Interface language" hint="App interface language — applies immediately">
          <LanguageSwitcher />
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
        <SettingRow label="ACP live process limit" hint="Maximum live ACP server processes in this backend JVM">
          <Space size={10}>
            <Form.Item name="acp_max_live_processes" noStyle>
              <InputNumber min={1} max={64} style={{ width: 100 }} placeholder="4" />
            </Form.Item>
            <Tag color={acpStatus ? 'processing' : 'default'}>
              {acpStatus
                ? `${acpStatus.live_processes}/${acpStatus.max_live_processes} live`
                : 'status unavailable'}
            </Tag>
            {acpStatus?.assistant_live_sessions != null && (
              <Tag color="cyan" title="Live in-app assistant (chat) ACP sessions">
                assistant {acpStatus.assistant_live_sessions}
              </Tag>
            )}
          </Space>
        </SettingRow>
        <SettingRow label={t('settings.assistantMaxSessionsLabel')} hint={t('settings.assistantMaxSessionsHint')}>
          <Form.Item name="assistant_max_sessions" noStyle>
            <InputNumber min={1} max={64} style={{ width: 100 }} placeholder="2" />
          </Form.Item>
        </SettingRow>
        <SettingRow label={t('settings.assistantCharsPerTokenLabel')} hint={t('settings.assistantCharsPerTokenHint')}>
          <Form.Item name="assistant_chars_per_token" noStyle>
            <InputNumber min={1} max={20} style={{ width: 100 }} placeholder="3" />
          </Form.Item>
        </SettingRow>
        <SettingRow label={t('settings.assistantStalenessMarginLabel')} hint={t('settings.assistantStalenessMarginHint')}>
          <Form.Item name="assistant_staleness_margin_tokens" noStyle>
            <InputNumber min={1000} style={{ width: 120 }} placeholder="130000" />
          </Form.Item>
        </SettingRow>
        <SettingRow label="Allow parallel runs" hint="If enabled, multiple runs can execute simultaneously (may cause merge conflicts)">
          <Form.Item name="allow_parallel_runs" noStyle valuePropName="checked">
            <Switch checkedChildren="On" unCheckedChildren="Off" />
          </Form.Item>
        </SettingRow>
      </SettingSection>

      <div
        style={{
          borderTop: '1px solid color-mix(in oklab, var(--danger) 30%, transparent)',
          paddingTop: 20,
        }}
      >
        <h3 style={{ margin: '0 0 4px', fontSize: 14, fontWeight: 600, color: 'var(--danger)' }}>
          Danger Zone
        </h3>
        <p style={{ margin: '0 0 16px', color: 'var(--text-muted)', fontSize: 12.5 }}>
          Override agent launch commands and settings file. Misconfiguration here will break all runs.
        </p>
        <div style={{ display: 'flex', flexDirection: 'column', gap: 24 }}>
          <div>
            <div
              style={{
                display: 'flex',
                justifyContent: 'space-between',
                alignItems: 'center',
                marginBottom: 10,
              }}
            >
              <div>
                <div style={{ fontSize: 13, fontWeight: 600 }}>Agent Commands</div>
                <div style={{ fontSize: 11.5, color: 'var(--text-muted)', marginTop: 2 }}>
                  Shell commands used to launch the coding agent
                </div>
              </div>
              <Button
                type="primary"
                size="small"
                disabled={readOnly}
                onClick={onLoadAgentCommandDefaults}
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
                <Form.Item
                  name="agent_launch_command"
                  noStyle
                  trigger="onChange"
                  getValueFromEvent={(v: unknown) => (v ?? '') as string}
                  getValueProps={(v: unknown) => ({ value: (v ?? '') as string })}
                >
                  <Editor
                    height="90px"
                    language="shell"
                    beforeMount={configureMonacoThemes}
                    theme={monacoTheme}
                    options={{ ...BASE_EDITOR_OPTIONS, readOnly }}
                  />
                </Form.Item>
              </SettingRowExpanded>
            </div>
          </div>

          <div>
            <div
              style={{
                display: 'flex',
                justifyContent: 'space-between',
                alignItems: 'center',
                marginBottom: 10,
              }}
            >
              <div>
                <div style={{ fontSize: 13, fontWeight: 600 }}>Agent Settings JSON</div>
                <div style={{ fontSize: 11.5, color: 'var(--text-muted)', marginTop: 2 }}>
                  Written to .qwen/settings.json, .claude/settings.json, .gigacode/settings.json, .codex/settings.json, or opencode.json inside the run workspace
                </div>
              </div>
              <Button
                type="primary"
                size="small"
                disabled={readOnly}
                onClick={onLoadAgentSettingsDefaults}
              >
                Load Defaults
              </Button>
            </div>
            <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
              <div style={{ border: '1px solid var(--border)', borderRadius: 6, overflow: 'hidden' }}>
                <Form.Item
                  name="agent_settings_json"
                  noStyle
                  trigger="onChange"
                  getValueFromEvent={(v: unknown) => (v ?? '') as string}
                  getValueProps={(v: unknown) => ({ value: (v ?? '') as string })}
                >
                  <Editor
                    height="260px"
                    language="json"
                    beforeMount={configureMonacoThemes}
                    theme={monacoTheme}
                    options={{ ...BASE_EDITOR_OPTIONS, readOnly }}
                  />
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
  );
}
