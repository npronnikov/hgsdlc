import { useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { ApiRequestError, formatErrorMessage } from '@shared/index';
import {
  getAgentLaunchCommand, saveFirstRunModel, updateAgentRuntimeSettings, type FirstRunStatus,
} from '../api/settingsApi';
import { useCodingAgentCheck, useCodingAgentModels } from '../hooks';
import { defaultAgentLaunchCommand, getAgentConfiguration } from '../lib';
import type { RuntimeSettingsData } from '../model';

function configuration(data: RuntimeSettingsData) {
  return getAgentConfiguration({
    coding_agent: data.coding_agent,
    agent_launch_command: data.agent_launch_command,
    agent_login_shell_enabled: data.agent_login_shell_enabled,
    agent_settings_json: data.agent_settings_json,
    agent_settings_json_enabled: data.agent_settings_json_enabled ?? false,
  });
}

export function useFirstRunAgent(
  runtime: RuntimeSettingsData,
  onConfigurationSaved: (runtime: RuntimeSettingsData) => void,
  onModelSaved: (runtime: RuntimeSettingsData, status: FirstRunStatus) => void,
) {
  const { t } = useTranslation();
  const [draft, setDraft] = useState(runtime);
  const [saved, setSaved] = useState(runtime);
  const [loadingCommand, setLoadingCommand] = useState(false);
  const [saving, setSaving] = useState(false);
  const [startCheck, setStartCheck] = useState(false);
  const [readModels, setReadModels] = useState(false);
  const [checkOpen, setCheckOpen] = useState(false);
  const [model, setModel] = useState<string>();
  const [formError, setFormError] = useState<string>();
  const commandRequest = useRef(0);

  const agent = draft.coding_agent || 'qwen';
  const launchCommand = draft.agent_launch_command ?? defaultAgentLaunchCommand(agent);
  const savedConfiguration = configuration(saved);
  const dirty = configuration(draft)?.key !== savedConfiguration?.key;
  const key = savedConfiguration?.key ?? null;
  const models = useCodingAgentModels(!dirty && readModels ? savedConfiguration?.codingAgent ?? null : null, key);
  const check = useCodingAgentCheck(key, models.reload);

  const checkSavedAgent = check.start;
  useEffect(() => {
    if (!startCheck || !key) return;
    setStartCheck(false);
    void checkSavedAgent();
  }, [startCheck, key, checkSavedAgent]);

  async function selectAgent(codingAgent: string) {
    const request = ++commandRequest.current;
    setFormError(undefined);
    setReadModels(false);
    setModel(undefined);
    setLoadingCommand(true);
    setDraft({
      ...saved,
      coding_agent: codingAgent,
      agent_launch_command: defaultAgentLaunchCommand(codingAgent),
      agent_settings_json: '',
      agent_settings_json_enabled: false,
      agent_settings_json_template: '',
    });
    try {
      const configured = await getAgentLaunchCommand(codingAgent);
      if (request === commandRequest.current) setDraft((current) => ({ ...current, ...configured }));
    } catch (error) {
      if (request === commandRequest.current) {
        setFormError(formatErrorMessage(t('settingsPage.failedLoadAgentCommands'), error));
      }
    } finally {
      if (request === commandRequest.current) setLoadingCommand(false);
    }
  }

  function changeCommand(command: string) {
    setFormError(undefined);
    setDraft((current) => ({ ...current, agent_launch_command: command }));
    setReadModels(false);
    setModel(undefined);
  }

  async function saveAndCheck() {
    setSaving(true);
    setFormError(undefined);
    try {
      const updated = await updateAgentRuntimeSettings({
        coding_agent: agent,
        agent_launch_command: launchCommand.trim(),
        default_coding_model: dirty ? '' : undefined,
      });
      setSaved(updated);
      setDraft(updated);
      onConfigurationSaved(updated);
      setModel(undefined);
      setReadModels(true);
      setStartCheck(true);
      setCheckOpen(true);
    } catch (error) {
      setFormError(formatErrorMessage(t('settingsPage.failedSaveSettings'), error));
    } finally {
      setSaving(false);
    }
  }

  const modelReady = readModels && !dirty && check.status?.state === 'SUCCEEDED'
    && models.modelOptions.some((option) => option.value === model);

  async function saveModel() {
    if (!modelReady || !model || !check.status) return;
    setSaving(true);
    setFormError(undefined);
    try {
      const status = await saveFirstRunModel(check.status.check_id, model);
      onModelSaved({ ...saved, default_coding_model: model }, status);
    } catch (error) {
      if (error instanceof ApiRequestError && error.status === 409) {
        setReadModels(false);
        setModel(undefined);
        setFormError(t('firstRun.checkAgain'));
      } else {
        setFormError(formatErrorMessage(t('settingsPage.failedSaveSettings'), error));
      }
    } finally {
      setSaving(false);
    }
  }

  return {
    agent, launchCommand, template: draft.agent_settings_json_template,
    loadingCommand, saving, model, modelReady, models, check, checkOpen, setCheckOpen, formError,
    checked: readModels && !dirty && check.status?.state === 'SUCCEEDED',
    selectAgent, changeCommand, saveAndCheck, setModel, saveModel,
  };
}
