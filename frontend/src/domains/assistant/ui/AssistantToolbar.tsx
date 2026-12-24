import { Select, Spin } from 'antd';
import { useTranslation } from 'react-i18next';
import { TESTIDS } from '@shared/index';
import { normalizeModelOptions, normalizeSessionOptions } from '@domains/runtime/gate';
import type { UseAssistantChat } from '../hooks';

interface Props {
  chat: UseAssistantChat;
  disabled: boolean;
}

// Both selectors apply to the next question. The model lives in the composer,
// while the Gate's agent session belongs next to the recipient underneath.
export function AssistantModelSelect({ chat, disabled, isGate }: Props & { isGate: boolean }) {
  const { t } = useTranslation();
  return (
    <Select
      className="assistant-model"
      variant="borderless"
      popupMatchSelectWidth={264}
      placement="topRight"
      allowClear={isGate}
      showSearch
      aria-label={t('assistant.default_model')}
      data-testid={TESTIDS.assistant.modelSelect}
      value={chat.model || undefined}
      onChange={(value) => chat.setModel(value || '')}
      placeholder={t('assistant.default_model')}
      disabled={disabled || !chat.selectorsReady}
      optionFilterProp="label"
      notFoundContent={
        chat.selectorsReady
          ? t(isGate ? 'assistant.no_models_acp' : 'assistant.no_models_chat')
          : <Spin size="small" />
      }
      options={normalizeModelOptions(chat.modelOptions, chat.model)}
    />
  );
}

export function AssistantSessionSelect({ chat, disabled }: Props) {
  const { t } = useTranslation();
  return (
    <Select
      className="assistant-session"
      variant="borderless"
      popupMatchSelectWidth={280}
      placement="topRight"
      allowClear={chat.dedicatedSession}
      showSearch
      aria-label={t('assistant.session_placeholder')}
      data-testid={TESTIDS.assistant.sessionSelect}
      title={chat.contextHint}
      value={chat.session || undefined}
      onChange={(value) => chat.setSession(value || '')}
      placeholder={t(chat.dedicatedSession ? 'assistant.gateDedicatedSession' : 'assistant.session_placeholder')}
      disabled={disabled || !chat.selectorsReady}
      optionFilterProp="label"
      notFoundContent={chat.selectorsReady ? t('assistant.no_sessions') : <Spin size="small" />}
      options={normalizeSessionOptions(chat.sessionOptions, chat.session)}
    />
  );
}
