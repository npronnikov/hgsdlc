import { Select, Spin, theme } from 'antd';
import { useTranslation } from 'react-i18next';
import { TESTIDS } from '@shared/index';
import type { ChatModelOption, ChatSessionOption } from '@domains/runtime/gate';
import { normalizeModelOptions, normalizeSessionOptions } from '@domains/runtime/gate';
import type { AssistantMode } from '../hooks/useAssistantMode';

interface Props {
  compact?: boolean;
  mode: AssistantMode;
  model: string;
  modelOptions: ChatModelOption[];
  onModelChange: (value: string) => void;
  session: string;
  sessionOptions: ChatSessionOption[];
  dedicatedSession: boolean;
  onSessionChange: (value: string) => void;
  selectorsReady: boolean;
  contextHint: string;
  disabled: boolean;
}

// Selector row: model always shown (gate: run session models; chat: conversation agent
// session models); session only in gate mode. Switching retargets the next question only.
export function AssistantToolbar({
  compact,
  mode,
  model,
  modelOptions,
  onModelChange,
  session,
  sessionOptions,
  dedicatedSession,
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
    <div className={compact ? 'simple-models' : undefined} style={compact ? undefined : { padding: '8px 12px', borderTop: `1px solid ${token.colorBorderSecondary}` }}>
      <div style={{ display: 'flex', gap: 8 }}>
        {isGate && (
          <Select
            allowClear={dedicatedSession}
            showSearch
            variant={compact ? 'borderless' : undefined}
            aria-label={t('assistant.session_placeholder')}
            data-testid={TESTIDS.assistant.sessionSelect}
            value={session || undefined}
            onChange={(value) => onSessionChange(value || '')}
            placeholder={t(dedicatedSession ? 'assistant.gateDedicatedSession' : 'assistant.session_placeholder')}
            disabled={selectDisabled}
            optionFilterProp="label"
            notFoundContent={selectorsReady ? t('assistant.no_sessions') : <Spin size="small" />}
            style={{ flex: 1, minWidth: 0 }}
            options={normalizeSessionOptions(sessionOptions, session)}
          />
        )}
        <Select
          allowClear={isGate}
          showSearch
          variant={compact ? 'borderless' : undefined}
          aria-label={t('assistant.default_model')}
          data-testid={TESTIDS.assistant.modelSelect}
          value={model || undefined}
          onChange={(value) => onModelChange(value || '')}
          placeholder={t('assistant.default_model')}
          disabled={selectDisabled}
          optionFilterProp="label"
          notFoundContent={
            selectorsReady
              ? t(isGate ? 'assistant.no_models_acp' : 'assistant.no_models_chat')
              : <Spin size="small" />
          }
          style={{ flex: 1, minWidth: 0 }}
          options={normalizeModelOptions(modelOptions, model)}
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
