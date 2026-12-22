import { RunEventSessionContext } from '@shared/auth/RunEventSessionContext';
import { useCallback, useContext, useLayoutEffect, useEffect, useRef, useState } from 'react';
import type { ConversationSummary } from '../api';
import type { ChatMessage, DerivedPageContext } from '../model';
import type { ChatModelOption, ChatSessionOption } from '@domains/runtime/gate';
import type { AssistantMode } from './useAssistantMode';
import type { AssistantScope } from './useAssistantThreads';
import { readDraft, removeDraft, threadKey, writeDraft } from './assistantThreadStore';
import { useGateChat } from './useGateChat';
import { useAssistantThreads } from './useAssistantThreads';

export interface UseAssistantChatArgs {
  mode: AssistantMode;
  visible?: boolean;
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
  dedicatedSession: boolean;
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
  /** Active thread key (gate:<id> | conversationId); changes on thread switch. */
  activeThreadKey: string;
}

// Facade over useGateChat (gate) and useAssistantThreads (chat); routes send/clear/ready by mode.
export function useAssistantChat({
  mode,
  visible = true,
  gateId,
  runId,
  resolving,
  pageCtx,
  contextKey,
  scope,
  listEnabled,
}: UseAssistantChatArgs): UseAssistantChat {
  const sessionKey = useContext(RunEventSessionContext);
  const [gateMessages, setGateMessages] = useState<ChatMessage[]>([]);
  const [gateTyping, setGateTyping] = useState(false);
  const [gateError, setGateError] = useState<string | null>(null);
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
  const activeThreadKey = threadKey(mode, gateId, activeConversationId, contextKey);
  const draftKeyFor = useCallback(
    (thread: string) => JSON.stringify([sessionKey, runId, thread]),
    [sessionKey, runId],
  );
  const draftKey = draftKeyFor(activeThreadKey);
  const activeThreadKeyRef = useRef(activeThreadKey);
  activeThreadKeyRef.current = activeThreadKey;
  const modeRef = useRef(mode);
  modeRef.current = mode;

  const abortRef = useRef<AbortController | null>(null);
  useEffect(() => () => abortRef.current?.abort(), []);

  // Ref синхронно: ленивое создание в send переключает выбор под ногами стрима —
  // рендер-эффект успел бы только после прилёта первых чанков.
  const setActiveConversationIdSafe = useCallback(
    (id: string | null) => {
      if (modeRef.current === 'chat') activeThreadKeyRef.current = threadKey('chat', null, id, contextKey);
      setActiveConversationId(id);
    },
    [contextKey],
  );

  // The target is captured at submission. A late rejection must never replace
  // a draft typed in another conversation while the request was in flight.
  const saveDraft = useCallback((text: string, target: string) => {
    const key = draftKeyFor(target);
    draftsRef.current.set(key, text);
    if (text) writeDraft(key, text);
    else removeDraft(key);
    if (activeThreadKeyRef.current === target) setDraftState(text);
  }, [draftKeyFor]);
  const setDraft = useCallback((text: string) => saveDraft(text, activeThreadKey), [saveDraft, activeThreadKey]);

  const gate = useGateChat({
    mode,
    gateId,
    runId,
    resolving,
    isTyping: gateTyping,
    threadsRef,
    activeThreadKeyRef,
    setMessages: setGateMessages,
    setIsTyping: setGateTyping,
    setError: setGateError,
    setDraft,
  });

  const threads = useAssistantThreads({
    mode,
    visible,
    resolving,
    isTyping,
    pageCtx,
    contextKey,
    scope,
    listEnabled,
    activeConversationId,
    setActiveConversationId: setActiveConversationIdSafe,
    setDraft,
    restoreDraft: (text, id) => saveDraft(text, threadKey('chat', null, id, contextKey)),
    threadsRef,
    abortRef,
    activeThreadKeyRef,
    setMessages,
    setIsTyping,
    setError,
  });

  // ───────── Draft (#19): load on thread switch, persist on change ─────────
  useLayoutEffect(() => {
    const key = draftKey;
    const fromMap = draftsRef.current.get(key);
    const fromStorage = readDraft(key);
    setDraftState(fromMap ?? fromStorage ?? '');
  }, [draftKey]);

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
      draftsRef.current.delete(draftKey);
      removeDraft(draftKey);
    }
  }, [mode, gate, threads, activeConversationId, draftKey]);

  const ready = mode === 'gate' ? gate.ready : threads.ready;

  return {
    messages: mode === 'gate' ? gateMessages : messages,
    isTyping: mode === 'gate' ? gateTyping : isTyping,
    error: mode === 'gate' ? gateError : error,
    send,
    clear,
    draft,
    setDraft,
    model: mode === 'gate' ? gate.model : threads.model,
    session: gate.session,
    modelOptions: mode === 'gate' ? gate.modelOptions : threads.modelOptions,
    sessionOptions: gate.sessionOptions,
    dedicatedSession: gate.dedicatedSession,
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
    hasMoreMessages: mode === 'chat' && threads.hasMoreMessages,
    loadingMoreMessages: mode === 'chat' && threads.loadingMoreMessages,
    loadMoreMessages: threads.loadMoreMessages,
    ready,
    selectConversation: threads.selectConversation,
    newChat: threads.newChat,
    renameConversation: threads.renameConversation,
    activeThreadKey,
  };
}
