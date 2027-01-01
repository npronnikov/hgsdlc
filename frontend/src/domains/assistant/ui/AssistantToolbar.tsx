import { Select, Spin } from 'antd';
import { useTranslation } from 'react-i18next';
import { TESTIDS } from '@shared/index';
import { normalizeModelOptions } from '@domains/runtime/gate';
import type { UseAssistantChat } from '../hooks';

interface Props {
  chat: UseAssistantChat;
  disabled: boolean;
}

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
