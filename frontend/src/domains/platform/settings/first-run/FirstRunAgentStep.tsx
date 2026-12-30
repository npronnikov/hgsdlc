import { useEffect } from 'react';
import { Button, Form, Input, Select, Space } from 'antd';
import { useTranslation } from 'react-i18next';
import type { FirstRunStatus } from '../api/settingsApi';
import type { RuntimeSettingsData } from '../model';
import { defaultAgentLaunchCommand } from '../lib';
import { CodingAgentCheckDialog } from '../ui/CodingAgentCheckDialog';
import { useFirstRunAgent } from './useFirstRunAgent';

const agents = [
  { value: 'qwen', label: 'Qwen Code' },
  { value: 'claude', label: 'Claude Code' },
  { value: 'codex', label: 'Codex' },
  { value: 'gigacode', label: 'GigaCode' },
];

export function FirstRunAgentStep({ runtime, onConfigurationSaved, onSaved, onBack, onBusyChange, onExit }: {
  runtime: RuntimeSettingsData;
  onConfigurationSaved: (runtime: RuntimeSettingsData) => void;
  onSaved: (model: string, status: FirstRunStatus) => void;
  onBack: () => void;
  onExit: () => void;
  onBusyChange: (busy: boolean) => void;
}): JSX.Element {
  const { t } = useTranslation();
  const agent = useFirstRunAgent(runtime, onConfigurationSaved, onSaved);
  const blocked = agent.saving || agent.check.busy;
  useEffect(() => {
    onBusyChange(blocked || agent.loadingCommand || agent.checkOpen);
  }, [agent.checkOpen, agent.loadingCommand, blocked, onBusyChange]);

  return (
    <>
      <Form layout="vertical">
        <Form.Item label={t('settingsPage.codingAgent')} htmlFor="first-run-agent">
          <Select
            id="first-run-agent"
            value={agent.agent}
            options={agents}
            disabled={blocked}
            onChange={(value) => void agent.selectAgent(value)}
          />
        </Form.Item>
        <Form.Item
          label={t('settingsPage.launchCommand')}
          htmlFor="first-run-command"
          extra={(
            <>
              {t('firstRun.commandHint')}
              <Button
                size="small"
                type="link"
                disabled={blocked || agent.loadingCommand}
                onClick={() => agent.changeCommand(defaultAgentLaunchCommand(agent.agent))}
              >
                {t('settingsPage.loadDefaults')}
              </Button>
            </>
          )}
        >
          <Input
            id="first-run-command"
            className="mono"
            value={agent.launchCommand}
            disabled={blocked || agent.loadingCommand}
            onChange={(event) => agent.changeCommand(event.target.value)}
          />
        </Form.Item>
        {agent.checked && (
          <Form.Item label={t('settingsPage.defaultCodingModel')} required htmlFor="first-run-model">
            <Select
              id="first-run-model"
              placeholder={t('firstRun.selectModel')}
              value={agent.model}
              onChange={agent.setModel}
              options={agent.models.modelOptions}
              loading={agent.models.modelsLoading}
              disabled={agent.saving}
              notFoundContent={agent.models.modelsUnavailable ? t('settingsPage.agentCheck.catalogUnavailable') : undefined}
            />
          </Form.Item>
        )}
        {agent.formError && <p className="first-run-error" role="alert">{agent.formError}</p>}
        {agent.checkFailed && <p role="alert">{t('firstRun.agentWarning')}</p>}
        <div className="first-run-actions">
          <Button className="first-run-back" disabled={blocked || agent.loadingCommand || agent.checkOpen} onClick={onBack}>
            {t('firstRun.back')}
          </Button>
          <Space wrap>
            <Button
              type={agent.checked ? 'default' : 'primary'}
              loading={blocked && !agent.checked}
              disabled={agent.loadingCommand || !agent.launchCommand.trim() || blocked}
              onClick={() => void agent.saveAndCheck()}
            >
              {t(agent.checkFailed ? 'common.retry' : 'settingsPage.checkAgent')}
            </Button>
            {agent.checkFailed && (
              <Button disabled={blocked || agent.loadingCommand} onClick={onExit}>{t('firstRun.skipAgent')}</Button>
            )}
            {agent.checked && (
              <Button type="primary" loading={agent.saving} disabled={!agent.modelReady} onClick={() => void agent.saveModel()}>
                {t('firstRun.saveModel')}
              </Button>
            )}
          </Space>
        </div>
      </Form>
      <CodingAgentCheckDialog
        {...agent.check}
        open={agent.checkOpen}
        launchCommand={agent.launchCommand}
        onClose={() => agent.setCheckOpen(false)}
      />
    </>
  );
}
