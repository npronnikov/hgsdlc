import { useCallback, useEffect, useRef, useState } from 'react';
import { Alert, Button, Empty, Spin, theme } from 'antd';
import { ArrowDownOutlined, DownOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { TESTIDS } from '@shared/index';
import type { ChatMessage } from '../model';

/** Within this distance (px) of the bottom we consider the user "pinned". */
const STICK_THRESHOLD_PX = 80;

interface Props {
  messages: ChatMessage[];
  isTyping: boolean;
  error: string | null;
  /** Active thread key; changing it (thread switch) re-pins to the bottom. */
  activeThreadKey: string;
  /** Newer message pages remain on the server (#18). When true (and onLoadMore
   *  provided) a "Load more" control is rendered at the bottom of the list. */
  hasMore?: boolean;
  loadingMore?: boolean;
  onLoadMore?: () => void;
}

export function AssistantMessageList({
  messages,
  isTyping,
  error,
  activeThreadKey,
  hasMore = false,
  loadingMore = false,
  onLoadMore,
}: Props): JSX.Element {
  const { t } = useTranslation();
  const scrollRef = useRef<HTMLDivElement>(null);
  const bottomRef = useRef<HTMLDivElement>(null);
  const [atBottom, setAtBottom] = useState(true);
  const [unread, setUnread] = useState(0);
  const prevLenRef = useRef(messages.length);
  const rafRef = useRef<number | null>(null);

  const scrollToBottom = useCallback((behavior: ScrollBehavior) => {
    if (rafRef.current != null) cancelAnimationFrame(rafRef.current);
    // rAF-batch (#19): coalesce scroll requests across a burst of streamed chunks
    // into one frame so we don't fight the user's scroll on every token.
    rafRef.current = requestAnimationFrame(() => {
      rafRef.current = null;
      bottomRef.current?.scrollIntoView({ behavior });
    });
  }, []);

  const handleScroll = useCallback(() => {
    const el = scrollRef.current;
    if (!el) return;
    const near = el.scrollHeight - el.scrollTop - el.clientHeight < STICK_THRESHOLD_PX;
    setAtBottom(near);
    if (near) setUnread(0);
  }, []);

  // Thread switch: always re-pin to the newest and clear any stale unread count.
  useEffect(() => {
    prevLenRef.current = messages.length;
    setAtBottom(true);
    setUnread(0);
    // Defer one frame so the new messages are painted before scrolling.
    scrollToBottom('auto');
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [activeThreadKey]);

  // New content in the SAME thread: stick to bottom if the user was pinned,
  // otherwise bump the "↓ N new" counter instead of hijacking scroll (#19).
  useEffect(() => {
    const delta = messages.length - prevLenRef.current;
    prevLenRef.current = messages.length;
    if (delta > 0 && !atBottom) {
      setUnread((u) => u + delta);
    }
    if (atBottom) {
      // 'auto' not 'smooth': smooth fires intermediate scroll events that stall autoscroll mid-stream (#19).
      scrollToBottom('auto');
    }
  }, [messages, isTyping, atBottom, scrollToBottom]);

  useEffect(
    () => () => {
      if (rafRef.current != null) cancelAnimationFrame(rafRef.current);
    },
    [],
  );

  const jumpToBottom = useCallback(() => {
    setUnread(0);
    setAtBottom(true);
    scrollToBottom('auto');
  }, [scrollToBottom]);

  if (messages.length === 0 && !isTyping && !error) {
    return (
      <div
        data-testid={TESTIDS.assistant.empty}
        style={{ flex: 1, display: 'grid', placeItems: 'center', padding: 16 }}
      >
        <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('assistant.empty')} />
      </div>
    );
  }

  return (
    <div style={{ position: 'relative', flex: 1, minHeight: 0, display: 'flex' }}>
      <div
        ref={scrollRef}
        onScroll={handleScroll}
        aria-live="polite"
        aria-label={t('assistant.title')}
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
        {hasMore && typeof onLoadMore === 'function' && (
          <div style={{ display: 'flex', justifyContent: 'center' }}>
            <Button
              size="small"
              type="link"
              data-testid="assistant-load-more-messages"
              icon={<DownOutlined />}
              loading={loadingMore}
              onClick={() => onLoadMore?.()}
            >
              {t('assistant.load_more')}
            </Button>
          </div>
        )}
        {isTyping && <TypingBubble />}
        {error && <Alert type="error" showIcon message={error} style={{ margin: 0 }} />}
        <div ref={bottomRef} />
      </div>
      {unread > 0 && (
        <div
          style={{
            position: 'absolute',
            bottom: 8,
            left: '50%',
            transform: 'translateX(-50%)',
          }}
        >
          <Button
            size="small"
            shape="round"
            type="primary"
            data-testid={TESTIDS.assistant.newMessages}
            icon={<ArrowDownOutlined />}
            aria-label={t('assistant.jump_to_new')}
            onClick={jumpToBottom}
          >
            {t('assistant.new_messages', { count: unread })}
          </Button>
        </div>
      )}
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
  const { t } = useTranslation();
  const { token } = theme.useToken();
  return (
    <div style={{ display: 'flex', justifyContent: 'flex-start' }}>
      <div
        data-testid={TESTIDS.assistant.typing}
        aria-busy="true"
        aria-label={t('assistant.typing')}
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
