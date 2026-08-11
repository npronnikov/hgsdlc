import { useState } from 'react';
import { Button, Input, theme } from 'antd';
import { SendOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { TESTIDS } from '@shared/index';

interface Props {
  onSend: (text: string) => void;
  disabled: boolean;
}

/** Messenger-style input: textarea on the left, Send button to its right. */
export function AssistantInput({ onSend, disabled }: Props): JSX.Element {
  const { t } = useTranslation();
  const { token } = theme.useToken();
  const [value, setValue] = useState('');

  const submit = () => {
    const trimmed = value.trim();
    if (!trimmed || disabled) return;
    onSend(value);
    setValue('');
  };

  return (
    <div
      style={{
        display: 'flex',
        gap: 8,
        alignItems: 'flex-end',
        padding: 12,
        borderTop: `1px solid ${token.colorBorderSecondary}`,
      }}
    >
      <Input.TextArea
        data-testid={TESTIDS.assistant.input}
        value={value}
        onChange={(e) => setValue(e.target.value)}
        placeholder={t('assistant.placeholder')}
        autoSize={{ minRows: 1, maxRows: 6 }}
        disabled={disabled}
        onKeyDown={(e) => {
          if (e.key === 'Enter' && !e.shiftKey) {
            e.preventDefault();
            submit();
          }
        }}
        style={{ flex: 1, resize: 'none' }}
      />
      <Button
        type="primary"
        data-testid={TESTIDS.assistant.send}
        icon={<SendOutlined />}
        onClick={submit}
        disabled={disabled || !value.trim()}
      >
        {t('assistant.send')}
      </Button>
    </div>
  );
}
