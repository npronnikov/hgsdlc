import { useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import type { Targets } from '../hooks/embeddedChat';
import { Alert, Button, Empty, Spin, theme } from 'antd';
import { ArrowDownOutlined, UpOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { MarkdownPreview, TESTIDS } from '@shared/index';
import type { AssistantProposal, ChatMessage } from '../model';
import { FLOW_EDIT_TYPE } from '../model';

/** Within this distance (px) of the bottom we consider the user "pinned". */
const STICK_THRESHOLD_PX = 80;

interface Props {
  embedded?: Targets['embedded'];
  messages: ChatMessage[];
  isTyping: boolean;
  error: string | null;
  /** Active thread key; changing it (thread switch) re-pins to the bottom. */
  activeThreadKey: string;
  readingPosition?: React.MutableRefObject<{ key: string; top: number } | undefined>;
  /** Older message pages remain on the server (LC-3). When true (and onLoadMore
   *  provided) a "Load more" control is rendered at the top of the list. */
  hasMore?: boolean;
  loadingMore?: boolean;
  onLoadMore?: () => void;
  /** PENDING assistant proposals of the active conversation (FEAT-1 cards). */
  proposals?: AssistantProposal[];
  /** Id of a proposal whose decide request is in flight (button spinner). */
  decidingProposalId?: string | null;
  onDecideProposal?: (id: string, action: 'accept' | 'decline') => void;
}

export function AssistantMessageList({
  embedded,
  messages,
  isTyping,
  error,
  activeThreadKey,
  readingPosition,
  hasMore = false,
  loadingMore = false,
  onLoadMore,
  proposals = [],
  decidingProposalId = null,
  onDecideProposal,
}: Props): JSX.Element {
  const { t } = useTranslation();
  const scrollRef = useRef<HTMLDivElement>(null);
  const feed = embedded?.feed;
  const atBottom = useRef(readingPosition?.current?.key !== activeThreadKey);
  const [unread, setUnread] = useState(0);
  const prevLenRef = useRef(messages.length);
  // Prepend (LC-3) detection: the previous top message is still present, but no
  // longer first — plus the scrollHeight delta needed to anchor the viewport.
  const prevFirstIdRef = useRef<string | null>(messages[0]?.id ?? null);
  const prevHeightRef = useRef(0);
  const lastMutationRef = useRef<'prepend' | 'append' | 'none'>('none');
  const rafRef = useRef<number | null>(null);

  const scrollToBottom = useCallback(() => {
    if (rafRef.current != null) cancelAnimationFrame(rafRef.current);
    // rAF-batch (#19): coalesce scroll requests across a burst of streamed chunks
    // into one frame so we don't fight the user's scroll on every token.
    rafRef.current = requestAnimationFrame(() => {
      rafRef.current = null;
      const list = feed ?? scrollRef.current;
      if (list && scrollRef.current && atBottom.current && !scrollRef.current.closest('[hidden]')) {
        list.scrollTop = list.scrollHeight;
      }
    });
  }, [feed]);

  const handleScroll = useCallback(() => {
    const el = feed ?? scrollRef.current;
    if (!el || !scrollRef.current || scrollRef.current.closest('[hidden]')) return;
    const near = el.scrollHeight - el.scrollTop - el.clientHeight < STICK_THRESHOLD_PX;
    if (readingPosition) readingPosition.current = near ? undefined : { key: activeThreadKey, top: el.scrollTop };
    atBottom.current = near;
    if (near) setUnread(0);
  }, [activeThreadKey, readingPosition, feed]);

  useLayoutEffect(() => {
    if (!feed) return;
    feed.addEventListener('scroll', handleScroll);
    return () => feed.removeEventListener('scroll', handleScroll);
  }, [feed, handleScroll]);

  // Keep the latest reply visible when the side pane is resized or shown again.
  const sidePane = !!embedded && !feed;
  const empty = messages.length === 0 && !isTyping && !error && proposals.length === 0;
  useLayoutEffect(() => {
    const list = scrollRef.current;
    if (!sidePane || !list) return;
    const observer = new ResizeObserver(() => {
      if (atBottom.current && list.clientHeight) scrollToBottom();
    });
    observer.observe(list);
    return () => observer.disconnect();
  }, [sidePane, empty, scrollToBottom]);

  // A portal switch remounts this list while the conversation is still open.
  useLayoutEffect(() => {
    if (readingPosition?.current?.key === activeThreadKey && scrollRef.current) {
      scrollRef.current.scrollTop = readingPosition.current.top;
      return;
    }
    if (readingPosition) readingPosition.current = undefined;
    prevLenRef.current = messages.length;
    prevFirstIdRef.current = messages[0]?.id ?? null;
    atBottom.current = true;
    setUnread(0);
    // The Run owns its reading position, including when a portal remounts.
    if (feed) handleScroll();
    else scrollToBottom();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [activeThreadKey, feed]);

  // Before paint: keep the viewport anchored when an older page is prepended
  // (otherwise the whole list visually jumps to a different message).
  useLayoutEffect(() => {
    const el = feed ?? scrollRef.current;
    const firstId = messages[0]?.id ?? null;
    const prevFirstId = prevFirstIdRef.current;
    const isPrepend =
      el != null && firstId !== prevFirstId && prevFirstId != null
      && messages.some((m) => m.id === prevFirstId);
    if (el) {
      if (isPrepend) {
        const delta = el.scrollHeight - prevHeightRef.current;
        // When the Run summary is in view, adding history below it must not move it.
        const readingChat = !feed || (scrollRef.current &&
          scrollRef.current.getBoundingClientRect().top <= feed.getBoundingClientRect().top);
        if (readingChat && delta > 0) el.scrollTop += delta;
        lastMutationRef.current = 'prepend';
      } else {
        lastMutationRef.current =
          firstId === prevFirstId && messages.length === prevLenRef.current ? 'none' : 'append';
      }
      prevHeightRef.current = el.scrollHeight;
    }
    prevFirstIdRef.current = firstId;
  }, [messages, feed]);

  // New content in the SAME thread: stick to bottom if the user was pinned,
  // otherwise bump the "↓ N new" counter instead of hijacking scroll (#19).
  // Prepended history pages are not "new" content — no counter, no jump.
  useEffect(() => {
    const delta = messages.length - prevLenRef.current;
    const initialHistory = prevLenRef.current === 0 && !isTyping;
    prevLenRef.current = messages.length;
    if (lastMutationRef.current === 'prepend') return;
    // Gate history also uses the typing indicator while the first page loads.
    if (feed && (!messages.length || initialHistory || (!isTyping && delta === 0))) {
      handleScroll();
      return;
    }
    if (delta > 0 && !atBottom.current) {
      setUnread((u) => u + delta);
    }
    if (atBottom.current) {
      // 'auto' not 'smooth': smooth fires intermediate scroll events that stall autoscroll mid-stream (#19).
      scrollToBottom();
    }
  }, [messages, isTyping, feed, handleScroll, scrollToBottom]);

  useEffect(
    () => () => {
      if (rafRef.current != null) cancelAnimationFrame(rafRef.current);
    },
    [],
  );

  const jumpToBottom = useCallback(() => {
    setUnread(0);
    atBottom.current = true;
    scrollToBottom();
  }, [scrollToBottom]);

  if (empty) {
    return (
      <div
        className="assistant-empty" data-testid={TESTIDS.assistant.empty}
        style={{ flex: 1, display: 'grid', placeItems: 'center', padding: 16 }}
      >
        <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('assistant.empty')} />
      </div>
    );
  }

  const jump = unread > 0 && (
    <div
      style={{
        position: 'absolute',
        bottom: embedded ? '100%' : 8,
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
  );

  return (
    <div style={{ position: 'relative', flex: 1, minHeight: 0, display: 'flex' }}>
      <div
        ref={scrollRef}
        className="assistant-messages"
        data-has-messages={messages.length > 0 || undefined}
        data-testid={TESTIDS.assistant.messages}
        onScroll={feed ? undefined : handleScroll}
        aria-live="polite"
        aria-label={t('assistant.title')}
        style={{
          flex: 1,
          overflowY: feed ? 'visible' : 'auto',
          padding: '12px 12px calc(12px + var(--assistant-input-overlap, 0px))',
          display: 'flex',
          flexDirection: 'column',
          gap: 8,
        }}
      >
        {hasMore && typeof onLoadMore === 'function' && (
          <div style={{ display: 'flex', justifyContent: 'center' }}>
            <Button
              size="small"
              type="link"
              data-testid="assistant-load-more-messages"
              icon={<UpOutlined />}
              loading={loadingMore}
              onClick={() => onLoadMore?.()}
            >
              {t('assistant.load_more')}
            </Button>
          </div>
        )}
        {messages.map((m) => (
          <Bubble key={m.id} role={m.role} text={m.text} />
        ))}
        {proposals.map((p) => (
          <ProposalCard
            key={p.id}
            proposal={p}
            deciding={decidingProposalId === p.id}
            onDecide={onDecideProposal}
          />
        ))}
        {isTyping && <TypingBubble />}
        {error && (
          <Alert
            type="error"
            showIcon
            message={error}
            // Вторая строка (detail от агента) должна переноситься, а не склеиваться в одну.
            style={{ margin: 0, whiteSpace: 'pre-line' }}
          />
        )}
      </div>
      {embedded && jump ? createPortal(jump, embedded.input) : jump}
    </div>
  );
}

function Bubble({ role, text }: { role: ChatMessage['role']; text: string }): JSX.Element {
  const { token } = theme.useToken();
  const isUser = role === 'user';
  return (
    <div style={{ display: 'flex', justifyContent: isUser ? 'flex-end' : 'flex-start' }}>
      <div
        className={isUser ? 'assistant-user-message' : 'assistant-reply'}
        data-testid={TESTIDS.assistant.bubble(role)}
        style={{
          maxWidth: '80%',
          padding: '8px 12px',
          borderRadius: token.borderRadiusLG,
          whiteSpace: isUser ? 'pre-wrap' : 'normal',
          wordBreak: 'break-word',
          background: isUser ? token.colorPrimaryBg : token.colorBgContainer,
          border: `1px solid ${isUser ? token.colorPrimaryBorder : token.colorBorderSecondary}`,
          color: token.colorText,
        }}
      >
        {isUser ? text : (
          <MarkdownPreview markdown={text} className="assistant-message-markdown" />
        )}
      </div>
    </div>
  );
}

// FEAT-1: in-thread card for a PENDING assistant proposal with Accept/Decline.
function ProposalCard({
  proposal,
  deciding,
  onDecide,
}: {
  proposal: AssistantProposal;
  deciding: boolean;
  onDecide?: (id: string, action: 'accept' | 'decline') => void;
}): JSX.Element {
  const { t } = useTranslation();
  const { token } = theme.useToken();
  return (
    <div style={{ display: 'flex', justifyContent: 'flex-start' }}>
      <div
        data-testid={TESTIDS.assistant.proposalCard(proposal.id)}
        style={{
          maxWidth: '85%',
          padding: '8px 12px',
          borderRadius: token.borderRadiusLG,
          background: token.colorWarningBg,
          border: `1px solid ${token.colorWarningBorder}`,
          display: 'flex',
          flexDirection: 'column',
          gap: 6,
        }}
      >
        <div style={{ fontSize: token.fontSizeSM, color: token.colorTextTertiary }}>
          {t('assistant.proposalBadge')}
          {proposal.type === FLOW_EDIT_TYPE ? ` · ${t('assistant.proposalTypeFlowEdit')}` : ''}
        </div>
        <div style={{ fontWeight: 600, color: token.colorText }}>{proposal.title}</div>
        {proposal.description && (
          <div style={{ whiteSpace: 'pre-wrap', color: token.colorText }}>{proposal.description}</div>
        )}
        <div style={{ display: 'flex', gap: 8 }}>
          <Button
            size="small"
            type="primary"
            data-testid={TESTIDS.assistant.proposalAccept(proposal.id)}
            loading={deciding}
            disabled={!onDecide}
            onClick={() => onDecide?.(proposal.id, 'accept')}
          >
            {t('assistant.proposalAccept')}
          </Button>
          <Button
            size="small"
            danger
            data-testid={TESTIDS.assistant.proposalDecline(proposal.id)}
            loading={deciding}
            disabled={!onDecide}
            onClick={() => onDecide?.(proposal.id, 'decline')}
          >
            {t('assistant.proposalDecline')}
          </Button>
        </div>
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
