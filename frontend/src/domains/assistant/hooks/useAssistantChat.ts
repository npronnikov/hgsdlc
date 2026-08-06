import { useCallback, useEffect, useRef, useState } from 'react';
import { v4 as uuidv4 } from 'uuid';
import {
  streamAssistantMessage,
  buildChatContext,
  fetchGateChatModels,
  fetchGateChat,
  askGate,
  listConversations,
  createConversation,
  fetchConversationMessages,
  deleteConversation,
} from '../api';
import type { ConversationSummary } from '../api';
import type { ChatMessage, DerivedPageContext } from '../model';
import type { ChatModelOption, ChatSessionOption } from '@domains/runtime/gate';
import type { AssistantMode } from './useAssistantMode';

/** Keep the "typing" indicator visible briefly even for instant stub replies. */
const MIN_DELAY_MS = 400;

const delay = (ms: number): Promise<void> => new Promise((resolve) => setTimeout(resolve, ms));

const nowIso = (): string => new Date().toISOString();

const isAbort = (e: unknown): boolean => (e as Error)?.name === 'AbortError';

export interface UseAssistantChatArgs {
  mode: AssistantMode;
  gateId: string | null;
  runId: string | null;
  resolving: boolean;
  /** URL-derived page context, folded into the flat DTO on every stub send. */
  pageCtx: DerivedPageContext;
}

export interface UseAssistantChat {
  messages: ChatMessage[];
  isTyping: boolean;
  error: string | null;
  send: (text: string) => void;
  clear: () => void;
  /** Selectors (gate mode only; empty/disabled in stub mode). */
  model: string;
  session: string;
  modelOptions: ChatModelOption[];
  sessionOptions: ChatSessionOption[];
  setModel: (value: string) => void;
  setSession: (value: string) => void;
  selectorsReady: boolean;
  contextHint: string;
  /** Multi-thread switcher (stub mode only). In gate mode conversations is []
   *  and activeConversationId is null. */
  conversations: ConversationSummary[];
  activeConversationId: string | null;
  conversationsLoading: boolean;
  /** False while the active conversation is being resolved (disables send). */
  ready: boolean;
  selectConversation: (id: string) => void;
  newChat: () => void;
}

/** gate thread cache key; stub threads are keyed by conversationId directly. */
function gateThreadKey(gateId: string | null): string {
  return gateId ? `gate:${gateId}` : 'gate:__none__';
}

export function useAssistantChat({
  mode,
  gateId,
  runId,
  resolving,
  pageCtx,
}: UseAssistantChatArgs): UseAssistantChat {
  const [messages, setMessages] = useState<ChatMessage[]>([]);
  const [isTyping, setIsTyping] = useState(false);
  const [error, setError] = useState<string | null>(null);

  // In-memory message cache: keyed by conversationId (stub) or `gate:${gateId}` (gate).
  const threadsRef = useRef<Map<string, ChatMessage[]>>(new Map());

  // Multi-thread state (stub mode).
  const [conversations, setConversations] = useState<ConversationSummary[]>([]);
  const [activeConversationId, setActiveConversationId] = useState<string | null>(null);
  const [conversationsLoading, setConversationsLoading] = useState(false);

  // Selectors state (gate mode).
  const [model, setModel] = useState('');
  const [session, setSession] = useState('');
  const [modelOptions, setModelOptions] = useState<ChatModelOption[]>([]);
  const [sessionOptions, setSessionOptions] = useState<ChatSessionOption[]>([]);
  const [selectorsReady, setSelectorsReady] = useState(false);

  const abortRef = useRef<AbortController | null>(null);
  useEffect(() => () => abortRef.current?.abort(), []);

  // ───────── STUB mode: load conversation list, pick/create the active one ─────────
  // Runs whenever we (re-)enter stub mode. Picks the most-recent conversation
  // (list is server-sorted by updated_at desc) or creates one if none exist.
  // Per-conversation message hydration is deferred to the effect below.
  useEffect(() => {
    if (mode !== 'stub') return;
    let active = true;
    const controller = new AbortController();
    setConversationsLoading(true);
    setError(null);
    void (async () => {
      try {
        const list = await listConversations(controller.signal);
        if (!active) return;
        setConversations(list);
        if (list.length === 0) {
          const created = await createConversation(controller.signal);
          if (!active) return;
          const fresh: ConversationSummary = {
            id: created.id,
            title: null,
            updated_at: nowIso(),
          };
          setConversations([fresh]);
          threadsRef.current.set(created.id, []);
          setActiveConversationId(created.id);
          setMessages([]);
        } else {
          // Newest first; message hydration handled by the dedicated effect.
          const newest = list[0];
          if (newest) setActiveConversationId(newest.id);
        }
      } catch (e) {
        if (active && !isAbort(e)) setError('Failed to load conversations');
      } finally {
        if (active) setConversationsLoading(false);
      }
    })();
    return () => {
      active = false;
      controller.abort();
    };
  }, [mode]);

  // ───────── STUB mode: hydrate the active conversation's messages ─────────
  // Fires on activeConversationId change (incl. when the list-loader picks one).
  // Uses the in-memory cache when available (e.g. freshly created, or revisiting).
  useEffect(() => {
    if (mode !== 'stub' || !activeConversationId) return;
    abortRef.current?.abort();
    setError(null);
    setIsTyping(false);

    const cached = threadsRef.current.get(activeConversationId);
    if (cached) {
      setMessages(cached);
      return;
    }
    let active = true;
    const controller = new AbortController();
    setIsTyping(true);
    void fetchConversationMessages(activeConversationId, controller.signal)
      .then((history) => {
        if (!active) return;
        threadsRef.current.set(activeConversationId, history);
        setMessages(history);
      })
      .catch((e) => {
        if (active && !isAbort(e)) setError('Failed to load chat history');
      })
      .finally(() => {
        if (active) setIsTyping(false);
      });
    return () => {
      active = false;
      controller.abort();
    };
  }, [mode, activeConversationId]);

  // ───────── GATE mode: lazily hydrate gate chat history on key change ─────────
  useEffect(() => {
    if (mode !== 'gate') return;
    const key = gateThreadKey(gateId);
    abortRef.current?.abort();
    setError(null);
    setIsTyping(false);

    const cached = threadsRef.current.get(key);
    if (cached) {
      setMessages(cached);
      return;
    }
    if (gateId) {
      let active = true;
      const controller = new AbortController();
      setIsTyping(true);
      void fetchGateChat(gateId, controller.signal)
        .then((history) => {
          if (!active) return;
          threadsRef.current.set(key, history);
          setMessages(history);
        })
        .catch((e) => {
          if (active && !isAbort(e)) setError('Failed to load chat history');
        })
        .finally(() => {
          if (active) setIsTyping(false);
        });
      return () => {
        active = false;
        controller.abort();
      };
    }
    threadsRef.current.set(key, []);
    setMessages([]);
  }, [mode, gateId]);

  // Load selectors when entering gate mode.
  useEffect(() => {
    if (mode !== 'gate' || !gateId) {
      setModelOptions([]);
      setSessionOptions([]);
      setModel('');
      setSession('');
      setSelectorsReady(false);
      return;
    }
    let active = true;
    const controller = new AbortController();
    setSelectorsReady(false);
    void fetchGateChatModels(gateId, undefined, controller.signal)
      .then((data) => {
        if (!active) return;
        setModelOptions(data.available_models ?? []);
        setSessionOptions(data.available_sessions ?? []);
        setModel((prev) => prev || data.current_model_id || '');
        setSession((prev) => prev || data.current_session_id || '');
        setSelectorsReady(true);
      })
      .catch((e) => {
        if (active && !isAbort(e)) {
          setError('Failed to load models/sessions');
          setSelectorsReady(true);
        }
      });
    return () => {
      active = false;
      controller.abort();
    };
  }, [mode, gateId]);

  const send = useCallback(
    async (text: string) => {
      const trimmed = text.trim();
      if (!trimmed || isTyping || resolving) return;

      setError(null);
      const userMsg: ChatMessage = { id: uuidv4(), role: 'user', text: trimmed };

      if (mode === 'gate' && gateId) {
        // ───────── GATE mode (unchanged) ─────────
        const k = gateThreadKey(gateId);
        setMessages((prev) => {
          const next = [...prev, userMsg];
          threadsRef.current.set(k, next);
          return next;
        });
        setIsTyping(true);

        const controller = new AbortController();
        abortRef.current = controller;
        const startedAt = Date.now();
        try {
          const reply = await askGate(
            gateId,
            { question: trimmed, model: model || undefined, sessionId: session || undefined },
            controller.signal,
          );
          if (Date.now() - startedAt < MIN_DELAY_MS) {
            await delay(MIN_DELAY_MS - (Date.now() - startedAt));
          }
          if (gateThreadKey(gateId) === k) {
            setMessages((prev) => {
              const replyMsg: ChatMessage = { id: uuidv4(), role: 'assistant', text: reply };
              const next = [...prev, replyMsg];
              threadsRef.current.set(k, next);
              return next;
            });
          }
        } catch (e) {
          if (!isAbort(e)) setError((e as Error)?.message ?? 'request failed');
        } finally {
          if (gateThreadKey(gateId) === k) setIsTyping(false);
          abortRef.current = null;
        }
        return;
      }

      // ───────── STUB mode: stream over the active conversation ─────────
      if (!activeConversationId) {
        setError('No active conversation');
        return;
      }
      const conversationId = activeConversationId;
      const k = conversationId;
      setMessages((prev) => {
        const next = [...prev, userMsg];
        threadsRef.current.set(k, next);
        return next;
      });
      setIsTyping(true);

      const controller = new AbortController();
      abortRef.current = controller;
      const placeholderId = uuidv4();
      setMessages((prev) => {
        const next = [
          ...prev,
          { id: placeholderId, role: 'assistant', text: '' } as ChatMessage,
        ];
        threadsRef.current.set(k, next);
        return next;
      });

      try {
        // Выводим каждый чанк сразу, как пришёл; переключение треда отменяет
        // контроллер, поэтому чанки не должны попасть в другой тред.
        const ctx = buildChatContext(trimmed, pageCtx);
        await streamAssistantMessage(conversationId, ctx, controller.signal, (event) => {
          if (controller.signal.aborted) return;
          if (event.type === 'message' && typeof event.text === 'string') {
            const chunk = event.text;
            setMessages((prev) => {
              const next = prev.map((m) =>
                m.id === placeholderId ? { ...m, text: m.text + chunk } : m,
              );
              threadsRef.current.set(k, next);
              return next;
            });
          } else if (event.type === 'error') {
            setError(event.message || event.code || 'stream failed');
          }
          // 'ping' — heartbeat-keepalive, no-op.
          // 'done' — streamAssistantChat резолвится по терминалу; isTyping
          // снимается в finally.
        });
      } catch (e) {
        if (!isAbort(e)) {
          setError((e as Error)?.message ?? 'request failed');
        } else {
          // Убираем пустой плейсхолд, оставленный отменённым стримом.
          setMessages((prev) => {
            const next = prev.filter((m) => !(m.id === placeholderId && m.text === ''));
            if (next.length !== prev.length) threadsRef.current.set(k, next);
            return next;
          });
        }
      } finally {
        if (activeConversationId === k) setIsTyping(false);
        abortRef.current = null;
      }
    },
    [isTyping, resolving, mode, gateId, model, session, activeConversationId, pageCtx],
  );

  const selectConversation = useCallback(
    (id: string) => {
      if (mode !== 'stub') return;
      abortRef.current?.abort();
      setIsTyping(false);
      setError(null);
      setActiveConversationId(id);
      // Message hydration (cache or fetch) is handled by the dedicated effect.
    },
    [mode],
  );

  const newChat = useCallback(async () => {
    if (mode !== 'stub') return;
    abortRef.current?.abort();
    setIsTyping(false);
    setError(null);
    const controller = new AbortController();
    try {
      const created = await createConversation(controller.signal);
      const fresh: ConversationSummary = {
        id: created.id,
        title: null,
        updated_at: nowIso(),
      };
      setConversations((prev) => [fresh, ...prev]);
      threadsRef.current.set(created.id, []);
      setActiveConversationId(created.id);
      setMessages([]);
    } catch (e) {
      if (!isAbort(e)) setError('Failed to create conversation');
    }
  }, [mode]);

  const clear = useCallback(async () => {
    if (mode === 'gate') {
      // Gate mode: unchanged — clear local view only (no server-side delete).
      abortRef.current?.abort();
      threadsRef.current.set(gateThreadKey(gateId), []);
      setMessages([]);
      setError(null);
      setIsTyping(false);
      return;
    }
    // Stub mode: delete the active conversation, evict from cache, then pick
    // the next most-recent one — or create a fresh one if none remain.
    if (!activeConversationId) return;
    abortRef.current?.abort();
    setIsTyping(false);
    setError(null);
    const targetId = activeConversationId;
    const controller = new AbortController();
    try {
      await deleteConversation(targetId, controller.signal);
    } catch (e) {
      if (!isAbort(e)) {
        setError('Failed to delete conversation');
        return;
      }
      // Aborted mid-delete: still clean up locally so the UI is consistent.
    }
    threadsRef.current.delete(targetId);
    const remaining = conversations.filter((c) => c.id !== targetId);
    setConversations(remaining);
    if (remaining.length > 0) {
      const next = remaining[0];
      if (next) setActiveConversationId(next.id);
    } else {
      try {
        const created = await createConversation(controller.signal);
        const fresh: ConversationSummary = {
          id: created.id,
          title: null,
          updated_at: nowIso(),
        };
        setConversations([fresh]);
        threadsRef.current.set(created.id, []);
        setActiveConversationId(created.id);
        setMessages([]);
      } catch (e) {
        if (!isAbort(e)) setError('Failed to create conversation');
      }
    }
  }, [mode, gateId, activeConversationId, conversations]);

  const contextHint = (() => {
    if (mode !== 'gate') return '';
    const runPart = runId ? `Run ${runId} · ` : '';
    if (!session) return `${runPart}no session`;
    const so = sessionOptions.find(
      (o) => (o.session_id || o.sessionId || o.value) === session,
    );
    const node = so?.node_id || so?.nodeId || 'ai';
    const attempt = so?.attempt_no || so?.attemptNo || 1;
    return `${runPart}${node} · attempt ${attempt}`;
  })();

  // ready: gate mode true unless resolving; stub mode true once an active
  // conversation is selected and the list isn't mid-load.
  const ready =
    mode === 'gate' ? !resolving : activeConversationId !== null && !conversationsLoading;

  return {
    messages,
    isTyping,
    error,
    send,
    clear,
    model,
    session,
    modelOptions,
    sessionOptions,
    setModel,
    setSession,
    selectorsReady,
    contextHint,
    conversations,
    activeConversationId,
    conversationsLoading,
    ready,
    selectConversation,
    newChat,
  };
}
