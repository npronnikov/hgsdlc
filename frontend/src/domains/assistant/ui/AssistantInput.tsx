import { Button, Input, theme } from 'antd';
import { ArrowUpOutlined, SendOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { TESTIDS } from '@shared/index';

interface Props {
  embedded?: boolean;
  tools?: React.ReactNode;
  placeholder?: string;
  onSend: (text: string) => void;
  disabled: boolean;
  /** Per-thread draft, owned by the hook so it survives thread switches and
   *  sidebar close (sessionStorage) — #19. */
  draft: string;
  onDraftChange: (value: string) => void;
}

/** Messenger-style input: textarea on the left, Send button to its right. */
export function AssistantInput({ embedded, tools, placeholder, onSend, disabled, draft, onDraftChange }: Props): JSX.Element {
  const { t } = useTranslation();
  const { token } = theme.useToken();

  const submit = () => {
    const trimmed = draft.trim();
    if (!trimmed || disabled) return;
    // Only the engine that accepts this turn can clear its draft.
    onSend(draft);
  };

  return (
    <div
      className={embedded ? 'simple-composer' : undefined}
      style={embedded ? undefined : {
        display: 'flex',
        gap: 8,
        alignItems: 'flex-end',
        padding: 12,
        borderTop: `1px solid ${token.colorBorderSecondary}`,
      }}
    >
      <Input.TextArea
        data-testid={TESTIDS.assistant.input}
        value={draft}
        onChange={(e) => onDraftChange(e.target.value)}
        aria-label={placeholder || t('assistant.placeholder')}
        placeholder={placeholder || t('assistant.placeholder')}
        variant={embedded ? 'borderless' : undefined}
        autoSize={{ minRows: 1, maxRows: 6 }}
        // Focus the input when the sidebar opens so the user can type at once (#23).
        autoFocus={!embedded}
        disabled={disabled}
        onKeyDown={(e) => {
          if (e.key === 'Enter' && !e.shiftKey && !e.nativeEvent.isComposing) {
            e.preventDefault();
            submit();
          }
        }}
        style={{ flex: 1, resize: 'none' }}
      />
      {tools}
      <Button
        className={embedded ? 'simple-send' : undefined}
        shape={embedded ? 'circle' : 'default'}
        type={embedded ? 'text' : 'primary'}
        data-testid={TESTIDS.assistant.send}
        aria-label={t('assistant.send')}
        icon={embedded ? <ArrowUpOutlined /> : <SendOutlined />}
        onClick={submit}
        disabled={disabled || !draft.trim()}
      >
        {!embedded && t('assistant.send')}
      </Button>
    </div>
  );
}
