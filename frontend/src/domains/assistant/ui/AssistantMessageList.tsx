import { useEffect, useRef } from 'react';
import { Alert, Empty, Spin, theme } from 'antd';
import { useTranslation } from 'react-i18next';
import { TESTIDS } from '@shared/index';
import type { ChatMessage } from '../model';

interface Props {
  messages: ChatMessage[];
  isTyping: boolean;
  error: string | null;
}

export function AssistantMessageList({ messages, isTyping, error }: Props): JSX.Element {
  const { t } = useTranslation();
  const bottomRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    bottomRef.current?.scrollIntoView({ behavior: 'smooth' });
  }, [messages, isTyping]);

  if (messages.length === 0 && !isTyping && !error) {
    return (
      <div data-testid={TESTIDS.assistant.empty} style={{ flex: 1, display: 'grid', placeItems: 'center', padding: 16 }}>
        <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('assistant.empty')} />
      </div>
    );
  }

  return (
    <div
      style={{
        flex: 1,
        overflowY: 'auto',
        padding: 12,
        display: 'flex',
        flexDirection: 'column',
        gap: 8,
      }}
    >
      {messages.map((m) => (
        <Bubble key={m.id} role={m.role} text={m.text} />
      ))}
      {isTyping && <TypingBubble />}
      {error && <Alert type="error" showIcon message={error} style={{ margin: 0 }} />}
      <div ref={bottomRef} />
    </div>
  );
}

function Bubble({ role, text }: { role: ChatMessage['role']; text: string }): JSX.Element {
  const { token } = theme.useToken();
  const isUser = role === 'user';
  return (
    <div style={{ display: 'flex', justifyContent: isUser ? 'flex-end' : 'flex-start' }}>
      <div
        data-testid={TESTIDS.assistant.bubble(role)}
        style={{
          maxWidth: '80%',
          padding: '8px 12px',
          borderRadius: token.borderRadiusLG,
          whiteSpace: 'pre-wrap',
          wordBreak: 'break-word',
          background: isUser ? token.colorPrimaryBg : token.colorBgContainer,
          border: `1px solid ${isUser ? token.colorPrimaryBorder : token.colorBorderSecondary}`,
          color: token.colorText,
        }}
      >
        {text}
      </div>
    </div>
  );
}

function TypingBubble(): JSX.Element {
  const { token } = theme.useToken();
  return (
    <div style={{ display: 'flex', justifyContent: 'flex-start' }}>
      <div
        data-testid={TESTIDS.assistant.typing}
        style={{
          padding: '10px 14px',
          borderRadius: token.borderRadiusLG,
          background: token.colorBgContainer,
          border: `1px solid ${token.colorBorderSecondary}`,
        }}
      >
        <Spin size="small" />
      </div>
    </div>
  );
}
