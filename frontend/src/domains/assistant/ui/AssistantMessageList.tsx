import { Fragment, useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react';
import { Alert, Button } from 'antd';
import { ArrowDownOutlined, BranchesOutlined, UpOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { MarkdownPreview, TESTIDS } from '@shared/index';
import type { AssistantProposal, ChatMessage } from '../model';
import { FLOW_EDIT_TYPE } from '../model';
import './assistantMessages.css';

/** Within this distance (px) of the bottom we consider the user "pinned". */
const STICK_THRESHOLD_PX = 80;

interface Props {
  messages: ChatMessage[];
  newSessionAt?: string | null;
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
  messages,
  newSessionAt,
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
      const list = scrollRef.current;
      if (list && atBottom.current && !list.closest('[hidden]')) {
        list.scrollTop = list.scrollHeight;
      }
    });
  }, []);

  const handleScroll = useCallback(() => {
    const el = scrollRef.current;
    if (!el || el.closest('[hidden]')) return;
    const near = el.scrollHeight - el.scrollTop - el.clientHeight < STICK_THRESHOLD_PX;
    if (readingPosition) readingPosition.current = near ? undefined : { key: activeThreadKey, top: el.scrollTop };
    atBottom.current = near;
    if (near) setUnread(0);
  }, [activeThreadKey, readingPosition]);

  // Keep the latest reply visible when the side pane is resized or shown again.
  const empty = messages.length === 0 && !isTyping && !error && proposals.length === 0;
  useLayoutEffect(() => {
    const list = scrollRef.current;
    if (!list) return;
    const observer = new ResizeObserver(() => {
      if (atBottom.current && list.clientHeight) scrollToBottom();
    });
    observer.observe(list);
    return () => observer.disconnect();
  }, [empty, scrollToBottom]);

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
    scrollToBottom();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [activeThreadKey]);

  // Before paint: keep the viewport anchored when an older page is prepended
  // (otherwise the whole list visually jumps to a different message).
  useLayoutEffect(() => {
    const el = scrollRef.current;
    const firstId = messages[0]?.id ?? null;
    const prevFirstId = prevFirstIdRef.current;
    const isPrepend =
      el != null && firstId !== prevFirstId && prevFirstId != null
      && messages.some((m) => m.id === prevFirstId);
    if (el) {
      if (isPrepend) {
        const delta = el.scrollHeight - prevHeightRef.current;
        if (delta > 0) el.scrollTop += delta;
        lastMutationRef.current = 'prepend';
      } else {
        lastMutationRef.current =
          firstId === prevFirstId && messages.length === prevLenRef.current ? 'none' : 'append';
      }
      prevHeightRef.current = el.scrollHeight;
    }
    prevFirstIdRef.current = firstId;
  }, [messages]);

  // New content in the SAME thread: stick to bottom if the user was pinned,
  // otherwise bump the "↓ N new" counter instead of hijacking scroll (#19).
  // Prepended history pages are not "new" content — no counter, no jump.
  useEffect(() => {
    const delta = messages.length - prevLenRef.current;
    prevLenRef.current = messages.length;
    if (lastMutationRef.current === 'prepend') return;
    if (delta > 0 && !atBottom.current) {
      setUnread((u) => u + delta);
    }
    if (atBottom.current) {
      // 'auto' not 'smooth': smooth fires intermediate scroll events that stall autoscroll mid-stream (#19).
      scrollToBottom();
    }
  }, [messages, isTyping, scrollToBottom]);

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
      <div className="assistant-empty" data-testid={TESTIDS.assistant.empty}>
        <div>
          <svg viewBox="0 0 58 48" aria-hidden="true" fill="none" stroke="currentColor"
            strokeWidth="2.25" strokeLinejoin="round" strokeLinecap="round">
            <path d="M37 9H16C9 9 5 13 5 20v8c0 6 4 10 10 10h2v6l10-6h10c7 0 11-4 11-11v-6" />
            <path d="m16 18 5 5-5 5m10 0h8M46 2q0 8-8 9 8 0 8 9 0-9 8-9-8-1-8-9Z" />
          </svg>
          <h2>{t('assistant.welcome')}</h2>
          <p>{t('assistant.empty')}</p>
        </div>
      </div>
    );
  }

  // The cutover is a boundary between turns. Wait until the older page is loaded if
  // all visible rows are newer than the boundary.
  const boundary = newSessionAt && Date.parse(newSessionAt);
  const firstNew = typeof boundary === 'number'
    ? messages.findIndex(row => row.createdAt && Date.parse(row.createdAt) >= boundary) : -1;
  const separator = newSessionAt && (
    <div role="separator" className="assistant-session-start">{t('assistant.sessionStart')}</div>
  );

  const jump = unread > 0 && (
    <Button
      className="assistant-jump"
      type="text"
      data-testid={TESTIDS.assistant.newMessages}
      icon={<ArrowDownOutlined />}
      aria-label={t('assistant.jump_to_new')}
      onClick={jumpToBottom}
    >
      {t('assistant.new_messages', { count: unread })}
    </Button>
  );

  return (
    <div className="assistant-feed">
      <div
        ref={scrollRef}
        className="assistant-messages"
        data-testid={TESTIDS.assistant.messages}
        onScroll={handleScroll}
        aria-live="polite"
        aria-label={t('assistant.title')}
      >
        {hasMore && typeof onLoadMore === 'function' && (
          <Button
            className="assistant-earlier"
            type="text"
            data-testid="assistant-load-more-messages"
            icon={<UpOutlined />}
            loading={loadingMore}
            onClick={() => onLoadMore?.()}
          >
            {t('assistant.load_more')}
          </Button>
        )}
        {messages.map((m, index) => (
          <Fragment key={m.id}>
            {index === firstNew && (index > 0 || !hasMore) && separator}
            <Bubble role={m.role} text={m.text} />
          </Fragment>
        ))}
        {firstNew < 0 && separator}
        {proposals.map((p) => (
          <ProposalCard
            key={p.id}
            proposal={p}
            deciding={decidingProposalId === p.id}
            onDecide={onDecideProposal}
          />
        ))}
        {isTyping && <TypingBubble />}
        {error && <Alert className="assistant-reply-error" type="error" showIcon message={error} />}
      </div>
      {jump}
    </div>
  );
}

function Bubble({ role, text }: { role: ChatMessage['role']; text: string }): JSX.Element {
  const isUser = role === 'user';
  return (
    <div className={isUser ? 'assistant-user-message' : 'assistant-reply'} data-testid={TESTIDS.assistant.bubble(role)}>
      {isUser ? text : (
        <MarkdownPreview markdown={text} className="assistant-message-markdown" />
      )}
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
  return (
    <div className="assistant-proposal" data-testid={TESTIDS.assistant.proposalCard(proposal.id)}>
      <div className="assistant-proposal-kind">
        <BranchesOutlined />
        <span>
          {t('assistant.proposalBadge')}
          {proposal.type === FLOW_EDIT_TYPE ? ` · ${t('assistant.proposalTypeFlowEdit')}` : ''}
        </span>
      </div>
      <strong>{proposal.title}</strong>
      {proposal.description && <div className="assistant-proposal-description">{proposal.description}</div>}
      <div className="assistant-decisions">
        <Button
          className="assistant-accept"
          type="text"
          data-testid={TESTIDS.assistant.proposalAccept(proposal.id)}
          loading={deciding}
          disabled={!onDecide}
          onClick={() => onDecide?.(proposal.id, 'accept')}
        >
          {t('assistant.proposalAccept')}
        </Button>
        <Button
          type="text"
          data-testid={TESTIDS.assistant.proposalDecline(proposal.id)}
          loading={deciding}
          disabled={!onDecide}
          onClick={() => onDecide?.(proposal.id, 'decline')}
        >
          {t('assistant.proposalDecline')}
        </Button>
      </div>
    </div>
  );
}

function TypingBubble(): JSX.Element {
  const { t } = useTranslation();
  return (
    <div className="assistant-typing" data-testid={TESTIDS.assistant.typing}
      aria-busy="true" aria-label={t('assistant.typing')}>
      {t('assistant.typing')}
    </div>
  );
}
