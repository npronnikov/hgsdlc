import { Select, Spin, theme } from 'antd';
import { useTranslation } from 'react-i18next';
import { TESTIDS } from '@shared/index';
import type { ChatModelOption, ChatSessionOption } from '@domains/runtime/gate';
import { normalizeModelOptions, normalizeSessionOptions } from '@domains/runtime/gate';
import type { AssistantMode } from '../hooks/useAssistantMode';

interface Props {
  mode: AssistantMode;
  model: string;
  modelOptions: ChatModelOption[];
  onModelChange: (value: string) => void;
  session: string;
  sessionOptions: ChatSessionOption[];
  onSessionChange: (value: string) => void;
  selectorsReady: boolean;
  contextHint: string;
  disabled: boolean;
}

// Selector row: model always shown; session only in gate mode. Switching retargets the next question only — never wipes the thread.
export function AssistantToolbar({
  mode,
  model,
  modelOptions,
  onModelChange,
  session,
  sessionOptions,
  onSessionChange,
  selectorsReady,
  contextHint,
  disabled,
}: Props): JSX.Element {
  const { t } = useTranslation();
  const { token } = theme.useToken();
  const isGate = mode === 'gate';
  const selectDisabled = disabled || !selectorsReady;

  return (
    <div style={{ padding: '8px 12px', borderTop: `1px solid ${token.colorBorderSecondary}` }}>
      <div style={{ display: 'flex', gap: 8 }}>
        {isGate && (
          <Select
            showSearch
            data-testid={TESTIDS.assistant.sessionSelect}
            value={session || undefined}
            onChange={(value) => onSessionChange(value || '')}
            placeholder={t('assistant.session_placeholder')}
            disabled={selectDisabled}
            optionFilterProp="label"
            notFoundContent={selectorsReady ? t('assistant.no_sessions') : <Spin size="small" />}
            style={{ flex: 1, minWidth: 0 }}
            options={normalizeSessionOptions(sessionOptions, session)}
          />
        )}
        <Select
          allowClear
          showSearch
          data-testid={TESTIDS.assistant.modelSelect}
          value={model || undefined}
          onChange={(value) => onModelChange(value || '')}
          placeholder={t('assistant.default_model')}
          disabled={selectDisabled}
          optionFilterProp="label"
          notFoundContent={
            isGate
              ? selectorsReady
                ? t('assistant.no_models_acp')
                : <Spin size="small" />
              : t('assistant.no_models_chat')
          }
          style={{ flex: 1, minWidth: 0 }}
          options={isGate ? normalizeModelOptions(modelOptions, model) : []}
        />
      </div>
      {isGate && contextHint && (
        <div style={{ marginTop: 4, fontSize: token.fontSizeSM, color: token.colorTextTertiary }}>
          {contextHint}
        </div>
      )}
    </div>
  );
}
