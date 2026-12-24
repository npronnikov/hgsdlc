import type { ReactNode } from 'react';
import { Button, Input } from 'antd';
import { ArrowUpOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { TESTIDS } from '@shared/index';

interface Props {
  modelSelect: ReactNode;
  onSend: (text: string) => void;
  disabled: boolean;
  /** Per-thread draft, owned by the hook so it survives thread switches and
   *  sidebar close (sessionStorage) — #19. */
  draft: string;
  onDraftChange: (value: string) => void;
}

export function AssistantInput({ onSend, disabled, draft, onDraftChange, modelSelect }: Props): JSX.Element {
  const { t } = useTranslation();

  const submit = () => {
    const trimmed = draft.trim();
    if (!trimmed || disabled) return;
    // Only the engine that accepts this turn can clear its draft.
    onSend(draft);
  };

  return (
    <div className="assistant-composer">
      <Input.TextArea
        variant="borderless"
        data-testid={TESTIDS.assistant.input}
        value={draft}
        onChange={(e) => onDraftChange(e.target.value)}
        aria-label={t('assistant.placeholder')}
        placeholder={t('assistant.placeholder')}
        autoSize={{ minRows: 1, maxRows: 6 }}
        // Focus the input when the sidebar opens so the user can type at once (#23).
        autoFocus
        disabled={disabled}
        onKeyDown={(e) => {
          if (e.key === 'Enter' && !e.shiftKey && !e.nativeEvent.isComposing) {
            e.preventDefault();
            submit();
          }
        }}
      />
      <div className="assistant-compose-tools">
        {modelSelect}
        <Button
          className="assistant-send"
          data-testid={TESTIDS.assistant.send}
          aria-label={t('assistant.send')}
          title={t('assistant.send')}
          type="text"
          shape="circle"
          icon={<ArrowUpOutlined />}
          onClick={submit}
          disabled={disabled || !draft.trim()}
        />
      </div>
    </div>
  );
}
