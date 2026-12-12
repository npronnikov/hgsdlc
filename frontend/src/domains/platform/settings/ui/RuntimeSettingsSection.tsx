/**
 * RuntimeSettingsSection — блок Runtime Settings (порт из pages/Settings.jsx).
 * Form.Item'ы завязаны на родительский <Form form={form}> из SettingsPage.
 *
 * Язык интерфейса меняется в меню профиля AppShell и не является серверной настройкой.
 */

import { Button, Form, Input, InputNumber, Select, Space, Switch, Typography } from 'antd';
import { MonacoEditor as Editor } from '@shared/ui/MonacoEditor';
import { useTranslation } from 'react-i18next';
import { configureMonacoThemes } from '@shared/index';
import { BASE_EDITOR_OPTIONS, getAgentConfiguration, type AgentConfiguration } from '../lib';
import { useCodingAgentCheck, useCodingAgentModels } from '../hooks';
import type { WorkerSelection } from '../hooks/useWorkerSelection';
import { SettingRow, SettingRowExpanded, SettingSection } from './SettingSection';

interface RuntimeSettingsSectionProps {
  readOnly: boolean;
  saving: boolean;
  savedAgentConfiguration: AgentConfiguration | null;
  codingAgentValue: string;
  onCodingAgentChange: (value: string) => void;
  workerSelection: WorkerSelection;
  agentSettingsDefaults: string;
  monacoTheme: string;
  onLoadAgentCommandDefaults: () => void;
  onLoadAgentSettingsDefaults: () => void;
}

export function RuntimeSettingsSection({
  readOnly,
  saving,
  savedAgentConfiguration,
  codingAgentValue,
  onCodingAgentChange,
  workerSelection,
  agentSettingsDefaults,
  monacoTheme,
  onLoadAgentCommandDefaults,
  onLoadAgentSettingsDefaults,
}: RuntimeSettingsSectionProps): JSX.Element {
  const { t } = useTranslation();
  void agentSettingsDefaults;

  const savedConfigurationKey = savedAgentConfiguration?.key ?? null;
  const currentConfiguration = Form.useWatch(getAgentConfiguration, { preserve: true });
  const agentConfigurationDirty = savedConfigurationKey === null || currentConfiguration?.key !== savedConfigurationKey;
  const catalogAgent = savedAgentConfiguration?.codingAgent === codingAgentValue ? codingAgentValue : null;
  const { modelOptions, modelsLoading, modelsUnavailable, reload } = useCodingAgentModels(catalogAgent, savedConfigurationKey);
  const check = useCodingAgentCheck(savedConfigurationKey, reload);

  function checkStatusText(): string {
    const { status } = check;
    if (check.error) return t('settingsPage.agentCheck.requestFailed');
    if (!status) return check.busy ? t('settingsPage.agentCheck.requesting') : '';
    if (status.state === 'FAILED' && status.error_code) {
      return t(`settingsPage.agentCheck.failure.${status.error_code}`, {
        defaultValue: t('settingsPage.agentCheck.state.FAILED'),
      });
    }
    return t(`settingsPage.agentCheck.state.${status.state}`, { count: status.model_count });
  }
  const { workers, executionSettingsRevision, workerDirectoryLoaded, workerDiscoveryFailed } = workerSelection;
  const onlineWorkers = workers.filter((worker) => worker.online);
  const workspaceRoots = [...new Set(onlineWorkers
    .filter((worker) => worker.state === 'READY')
    .flatMap((worker) => worker.workspace_root ? [worker.workspace_root] : []))];
  const workspaceValue = workspaceRoots.length > 1 ? t('settingsPage.workspaceRootsDiffer')
    : workspaceRoots[0] ?? (workerDirectoryLoaded ? t('settingsPage.workspaceRootPending') : '—');
  const workspaceLabel = t('settingsPage.workspaceRoot');
  const appliedWorkers = onlineWorkers.filter((worker) => worker.settings_applied_revision === executionSettingsRevision).length;

  return (
    <>
      <SettingSection title={t('settingsPage.agentTitle')} desc={t('settingsPage.agentDesc')}>
        <SettingRow label={workspaceLabel} hint={t('settingsPage.workspaceRootHint')}>
          {workspaceRoots.length === 1 && !workerDiscoveryFailed ? (
            <Input
              aria-label={workspaceLabel}
              disabled
              value={workspaceValue}
              title={workspaceValue}
              style={{ width: '27%', maxWidth: 252 }}
            />
          ) : (
            <Typography.Text>
              {workerDiscoveryFailed ? t('settingsPage.serverState.workersFailed') : workspaceValue}
            </Typography.Text>
          )}
        </SettingRow>
        <SettingRow label={t('settingsPage.codingAgent')} hint={t('settingsPage.codingAgentHint')}>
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
        <SettingRow label={t('settingsPage.defaultCodingModel')} hint={t('settingsPage.defaultCodingModelHint')}>
          <Form.Item name="default_coding_model" noStyle>
            <Select
              style={{ width: 280 }}
              allowClear
              showSearch
              optionFilterProp="label"
              loading={modelsLoading}
              options={modelOptions}
              notFoundContent={modelsUnavailable ? t('settingsPage.agentCheck.catalogUnavailable') : undefined}
            />
          </Form.Item>
        </SettingRow>
        <SettingRow label={t('settingsPage.promptLanguage')} hint={t('settingsPage.promptLanguageHint')}>
          <Form.Item name="prompt_language" noStyle>
            <Select
              style={{ width: 180 }}
              options={[
                { value: 'en', label: t('settingsPage.langEnglish') },
                { value: 'ru', label: t('settingsPage.langRussian') },
              ]}
            />
          </Form.Item>
        </SettingRow>
      </SettingSection>

      <SettingSection title={t('settingsPage.executionTitle')} desc={t('settingsPage.executionDesc')}>
        <SettingRow label={t('settingsPage.aiTimeout')} hint={t('settingsPage.aiTimeoutHint')}>
          <Form.Item name="ai_timeout_seconds" noStyle>
            <InputNumber min={10} max={14400} style={{ width: 120 }} placeholder="900" />
          </Form.Item>
        </SettingRow>
        <SettingRow label={t('settingsPage.acpIdleTimeout')} hint={t('settingsPage.acpIdleTimeoutHint')}>
          <Form.Item name="acp_idle_timeout_seconds" noStyle>
            <InputNumber min={30} max={86400} style={{ width: 120 }} placeholder="1800" />
          </Form.Item>
        </SettingRow>
        <SettingRow label={t('settingsPage.allowParallelRuns')} hint={t('settingsPage.allowParallelRunsHint')}>
          <Form.Item name="allow_parallel_runs" noStyle valuePropName="checked">
            <Switch checkedChildren={t('settingsPage.switchOn')} unCheckedChildren={t('settingsPage.switchOff')} />
          </Form.Item>
        </SettingRow>
      </SettingSection>

      <SettingSection title={t('settingsPage.workerLimitsTitle')} desc={t('settingsPage.workerLimitsDescription')}>
        <SettingRow label={t('settingsPage.acpLiveProcessLimit')} hint={t('settingsPage.acpLiveProcessLimitHint')}>
          <Form.Item name="acp_max_live_processes" noStyle>
            <InputNumber min={1} max={64} style={{ width: 100 }} placeholder="4" />
          </Form.Item>
        </SettingRow>
        <SettingRow label={t('settings.assistantMaxSessionsLabel')} hint={t('settings.assistantMaxSessionsHint')}>
          <Form.Item name="assistant_max_sessions" noStyle>
            <InputNumber min={0} max={64} style={{ width: 100 }} placeholder="2" />
          </Form.Item>
        </SettingRow>
        <SettingRow label={t('settings.benchmarkMaxSessionsLabel')} hint={t('settings.benchmarkMaxSessionsHint')}>
          <Form.Item name="benchmark_max_sessions" noStyle>
            <InputNumber min={0} max={64} style={{ width: 100 }} placeholder="1" />
          </Form.Item>
        </SettingRow>
        {!workerDiscoveryFailed && executionSettingsRevision != null && onlineWorkers.length > 0 && (
          <Typography.Text type="secondary">
            {t('settingsPage.workerSettingsApplied', { applied: appliedWorkers, total: onlineWorkers.length })}
          </Typography.Text>
        )}
      </SettingSection>

      <SettingSection title={t('settingsPage.assistantTitle')}>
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
      </SettingSection>

      <div
        style={{
          borderTop: '1px solid color-mix(in oklab, var(--danger) 30%, transparent)',
          paddingTop: 20,
        }}
      >
        <h3 style={{ margin: '0 0 4px', fontSize: 14, fontWeight: 600, color: 'var(--danger)' }}>
          {t('settingsPage.dangerZone')}
        </h3>
        <p style={{ margin: '0 0 16px', color: 'var(--text-muted)', fontSize: 12.5 }}>
          {t('settingsPage.dangerZoneDesc')}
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
                <div style={{ fontSize: 13, fontWeight: 600 }}>{t('settingsPage.agentCommands')}</div>
                <div style={{ fontSize: 11.5, color: 'var(--text-muted)', marginTop: 2 }}>
                  {t('settingsPage.agentCommandsHint')}
                </div>
              </div>
              <Space wrap>
                <Button
                  htmlType="button"
                  size="small"
                  disabled={readOnly || saving || agentConfigurationDirty}
                  loading={check.busy}
                  onClick={() => void check.start()}
                  aria-describedby="coding-agent-check-status"
                >
                  {t('settingsPage.checkAgent')}
                </Button>
                <Button
                  type="primary"
                  size="small"
                  disabled={readOnly}
                  onClick={onLoadAgentCommandDefaults}
                >
                  {t('settingsPage.loadDefaults')}
                </Button>
              </Space>
            </div>
            <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
              <SettingRow label={t('settingsPage.loadLoginProfile')} hint={t('settingsPage.loadLoginProfileHint')}>
                <Form.Item name="agent_login_shell_enabled" noStyle valuePropName="checked">
                  <Switch checkedChildren={t('settingsPage.switchOn')} unCheckedChildren={t('settingsPage.switchOff')} />
                </Form.Item>
              </SettingRow>
              <SettingRowExpanded
                label={t('settingsPage.launchCommand')}
                hint={t('settingsPage.launchCommandHint')}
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
              <Typography.Text
                id="coding-agent-check-status"
                role="status"
                data-testid="coding-agent-check-status"
                type={check.error || check.status?.state === 'FAILED' ? 'danger' : 'secondary'}
              >
                {checkStatusText()}
              </Typography.Text>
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
                <div style={{ fontSize: 13, fontWeight: 600 }}>{t('settingsPage.agentSettingsJson')}</div>
                <div style={{ fontSize: 11.5, color: 'var(--text-muted)', marginTop: 2 }}>
                  {t('settingsPage.agentSettingsJsonHint')}
                </div>
              </div>
              <Button
                type="primary"
                size="small"
                disabled={readOnly}
                onClick={onLoadAgentSettingsDefaults}
              >
                {t('settingsPage.loadDefaults')}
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
              <SettingRow label={t('settingsPage.enableSettingsInit')} hint={t('settingsPage.enableSettingsInitHint')}>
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
