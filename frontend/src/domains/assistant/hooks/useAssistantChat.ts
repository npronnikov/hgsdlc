import { useCallback, useEffect, useRef, useState } from 'react';
import type { ConversationSummary } from '../api';
import type { ChatMessage, DerivedPageContext } from '../model';
import type { ChatModelOption, ChatSessionOption } from '@domains/runtime/gate';
import type { AssistantMode } from './useAssistantMode';
import type { ServerFeedback } from '@shared/index';
import type { AssistantScope } from './useAssistantThreads';
import { readDraft, removeDraft, threadKey, writeDraft } from './assistantThreadStore';
import { useGateChat } from './useGateChat';
import { useAssistantThreads } from './useAssistantThreads';

export interface UseAssistantChatArgs {
  mode: AssistantMode;
  gateId: string | null;
  runId: string | null;
  resolving: boolean;
  /** URL-derived page context, folded into the flat DTO on every chat send. */
  pageCtx: DerivedPageContext;
  /** Привязка списка чатов к странице (scope 'context'). */
  contextKey: string | null;
  scope: AssistantScope;
  /** Селектор чатов виден (run-страницы держат список живым в gate-режиме строки). */
  listEnabled: boolean;
}

export interface UseAssistantChat {
  messages: ChatMessage[];
  isTyping: boolean;
  error: string | null;
  send: (text: string) => void;
  clear: () => void;
  /** Per-thread draft (chat input), persisted to sessionStorage (#19). */
  draft: string;
  setDraft: (value: string) => void;
  /** Selectors: model from the active engine (gate fetch / chat conversation session); session is gate-only. */
  model: string;
  session: string;
  modelOptions: ChatModelOption[];
  sessionOptions: ChatSessionOption[];
  setModel: (value: string) => void;
  setSession: (value: string) => void;
  selectorsReady: boolean;
  contextHint: string;
  /** Multi-thread switcher (chat mode only). In gate mode conversations is []
   *  and activeConversationId is null. */
  conversations: ConversationSummary[];
  activeConversationId: string | null;
  conversationsLoading: boolean;
  /** A next page of conversations exists on the server (#18). */
  hasMoreConversations: boolean;
  loadingMoreConversations: boolean;
  loadMoreConversations: () => void;
  /** Older message pages remain on the server for the active conversation (LC-3). */
  hasMoreMessages: boolean;
  loadingMoreMessages: boolean;
  loadMoreMessages: () => void;
  /** False while the active conversation is being resolved (disables send). */
  ready: boolean;
  selectConversation: (id: string) => void;
  newChat: () => void;
  /** Owner-checked rename of a conversation; updates the local list. */
  renameConversation: (id: string, title: string) => Promise<boolean>;
  /** Персистентная обратная связь отказа rename (server reason вместо generic). */
  renameFeedback: ServerFeedback;
  /** Active thread key (gate:<id> | conversationId); changes on thread switch. */
  activeThreadKey: string;
}

// Facade over useGateChat (gate) and useAssistantThreads (chat); routes send/clear/ready by mode.
export function useAssistantChat({
  mode,
  gateId,
  runId,
  resolving,
  pageCtx,
  contextKey,
  scope,
  listEnabled,
}: UseAssistantChatArgs): UseAssistantChat {
  const [messages, setMessages] = useState<ChatMessage[]>([]);
  const [isTyping, setIsTyping] = useState(false);
  const [error, setError] = useState<string | null>(null);

  // In-memory message cache: keyed by conversationId (chat) or `gate:${gateId}` (gate).
  const threadsRef = useRef<Map<string, ChatMessage[]>>(new Map());

  // Per-thread draft cache (#19). Mirrored to sessionStorage for window-close survival.
  const draftsRef = useRef<Map<string, string>>(new Map());

  // Multi-thread state (chat mode). Owned here because threadKey + draft depend on it.
  const [activeConversationId, setActiveConversationId] = useState<string | null>(null);

  // Draft for the active thread (#19).
  const [draft, setDraftState] = useState('');

  // Closure-race guard (#19): the thread the UI currently shows; a switched-away stream updates only its own cache.
  const activeThreadKeyRef = useRef<string>(threadKey(mode, gateId, activeConversationId));
  useEffect(() => {
    activeThreadKeyRef.current = threadKey(mode, gateId, activeConversationId);
  }, [mode, gateId, activeConversationId]);

  const abortRef = useRef<AbortController | null>(null);
  useEffect(() => () => abortRef.current?.abort(), []);

  const setIsTypingSafe = useCallback((v: boolean) => setIsTyping(v), []);
  const setErrorSafe = useCallback((e: string | null) => setError(e), []);
  // Ref синхронно: ленивое создание в send переключает выбор под ногами стрима —
  // рендер-эффект успел бы только после прилёта первых чанков.
  const setActiveConversationIdSafe = useCallback(
    (id: string | null) => {
      activeThreadKeyRef.current = threadKey('chat', null, id);
      setActiveConversationId(id);
    },
    [],
  );

  const gate = useGateChat({
    mode,
    gateId,
    runId,
    resolving,
    isTyping,
    threadsRef,
    abortRef,
    activeThreadKeyRef,
    setMessages,
    setIsTyping: setIsTypingSafe,
    setError: setErrorSafe,
  });

  // setDraft is needed by the chat engine (clears the input on send); defined
  // here because the draft store is shared across modes.
  const setDraft = useCallback(
    (value: string) => {
      setDraftState(value);
      const key = threadKey(mode, gateId, activeConversationId);
      draftsRef.current.set(key, value);
      writeDraft(key, value);
    },
    [mode, gateId, activeConversationId],
  );

  const threads = useAssistantThreads({
    mode,
    resolving,
    isTyping,
    pageCtx,
    contextKey,
    scope,
    listEnabled,
    activeConversationId,
    setActiveConversationId: setActiveConversationIdSafe,
    setDraft,
    threadsRef,
    abortRef,
    activeThreadKeyRef,
    setMessages,
    setIsTyping: setIsTypingSafe,
    setError: setErrorSafe,
  });

  // ───────── Draft (#19): load on thread switch, persist on change ─────────
  useEffect(() => {
    const key = threadKey(mode, gateId, activeConversationId);
    const fromMap = draftsRef.current.get(key);
    const fromStorage = readDraft(key);
    setDraftState(fromMap ?? fromStorage ?? '');
  }, [mode, gateId, activeConversationId]);

  const send = useCallback(
    (text: string) => {
      if (mode === 'gate') {
        void gate.send(text);
        return;
      }
      void threads.send(text);
    },
    [mode, gate, threads],
  );

  const clear = useCallback(async () => {
    if (mode === 'gate') {
      gate.clear();
      return;
    }
    // Evict the draft only after the delete is confirmed (must not lose input on failure).
    const deletedId = activeConversationId;
    const ok = await threads.clear();
    if (ok && deletedId) {
      draftsRef.current.delete(deletedId);
      removeDraft(deletedId);
    }
  }, [mode, gate, threads, activeConversationId]);

  const ready = mode === 'gate' ? gate.ready : threads.ready;

  const activeThreadKey = threadKey(mode, gateId, activeConversationId);

  return {
    messages,
    isTyping,
    error,
    send,
    clear,
    draft,
    setDraft,
    model: mode === 'gate' ? gate.model : threads.model,
    session: gate.session,
    modelOptions: mode === 'gate' ? gate.modelOptions : threads.modelOptions,
    sessionOptions: gate.sessionOptions,
    setModel: mode === 'gate' ? gate.setModel : threads.setModel,
    setSession: gate.setSession,
    selectorsReady: mode === 'gate' ? gate.selectorsReady : threads.modelsReady,
    contextHint: gate.contextHint,
    conversations: threads.conversations,
    activeConversationId,
    conversationsLoading: threads.conversationsLoading,
    hasMoreConversations: threads.hasMoreConversations,
    loadingMoreConversations: threads.loadingMoreConversations,
    loadMoreConversations: threads.loadMoreConversations,
    hasMoreMessages: threads.hasMoreMessages,
    loadingMoreMessages: threads.loadingMoreMessages,
    loadMoreMessages: threads.loadMoreMessages,
    ready,
    selectConversation: threads.selectConversation,
    newChat: threads.newChat,
    renameConversation: threads.renameConversation,
    renameFeedback: threads.renameFeedback,
    activeThreadKey,
  };
}
