import { Select, Spin, theme } from 'antd';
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

/**
 * Selector row for the assistant window. Mirrors GateChat's [session|model] row:
 * model Select is always rendered (disabled+empty in stub mode); session Select
 * appears only in gate mode. Switching a selector retargets the NEXT question
 * only — it never wipes the thread (see useAssistantChat).
 */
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
            placeholder="Session"
            disabled={selectDisabled}
            optionFilterProp="label"
            notFoundContent={selectorsReady ? 'No upstream AI sessions' : <Spin size="small" />}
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
          placeholder="Default model"
          disabled={selectDisabled}
          optionFilterProp="label"
          notFoundContent={
            isGate
              ? selectorsReady
                ? 'ACP runtime did not report models'
                : <Spin size="small" />
              : 'No model (stub)'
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
