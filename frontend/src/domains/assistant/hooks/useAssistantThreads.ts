import { useCallback, useEffect, useRef, useState, type Dispatch, type MutableRefObject, type SetStateAction } from 'react';
import { useTranslation } from 'react-i18next';
import { v4 as uuidv4 } from 'uuid';
import {
  streamAssistantMessage,
  buildChatContext,
  createConversation,
  deleteConversation,
  fetchAssistantChatModels,
  fetchConversationMessages,
  listConversations,
  renameConversation as renameConversationApi,
} from '../api';
import type { ConversationSummary } from '../api';
import type { ChatModelOption } from '@domains/runtime/gate';
import type { ChatMessage, DerivedPageContext } from '../model';
import { AssistantScreen, buildFlowEditorChanges, buildFlowDebugChanges, prependOlderMessages } from '../model';
import { buildBenchmarkChanges } from '../model/benchmarkLiveState';
import { readChatModels, writeChatModelOptions } from '../model/chatModelsCache';
import { prefetchChatModels } from './chatModelsPrefetch';
import type { AssistantMode } from './useAssistantMode';
import { isAbort, nowIso } from './assistantThreadStore';

/** 'context' — чаты текущего contextKey (null-ключ = общие); 'all' — все чаты юзера. */
export type AssistantScope = 'context' | 'all';

// Chat-mode engine: conversation list, message hydration, streaming send, new/select/delete. Gate-mode effects no-op.
export interface UseAssistantThreadsArgs {
  mode: AssistantMode;
  resolving: boolean;
  isTyping: boolean;
  pageCtx: DerivedPageContext;
  /** Привязка списка к странице (scope 'context'); null = общий чат. */
  contextKey: string | null;
  scope: AssistantScope;
  /** Селектор чатов виден (run-страницы держат список живым даже при выбранной гейт-строке). */
  listEnabled: boolean;
  activeConversationId: string | null;
  setActiveConversationId: (id: string | null) => void;
  setDraft: (value: string) => void;
  threadsRef: MutableRefObject<Map<string, ChatMessage[]>>;
  abortRef: MutableRefObject<AbortController | null>;
  activeThreadKeyRef: MutableRefObject<string>;
  setMessages: Dispatch<SetStateAction<ChatMessage[]>>;
  setIsTyping: (v: boolean) => void;
  setError: (e: string | null) => void;
}

export interface UseAssistantThreads {
  conversations: ConversationSummary[];
  conversationsLoading: boolean;
  /** A next page of conversations exists on the server (cursor-paginated, #18). */
  hasMoreConversations: boolean;
  loadingMoreConversations: boolean;
  /** Fetch the next (older) page of conversations and append. No-op at end. */
  loadMoreConversations: () => void;
  selectConversation: (id: string) => void;
  newChat: () => Promise<void>;
  send: (text: string) => Promise<void>;
  /** Older message pages remain on the server for the active conversation (LC-3). */
  hasMoreMessages: boolean;
  loadingMoreMessages: boolean;
  /** Fetch the next (older) page of messages and prepend (LC-3). No-op at end. */
  loadMoreMessages: () => void;
  // Returns true if deleted (server-confirmed or aborted-mid-delete); false if the delete failed.
  clear: () => Promise<boolean>;
  /** Owner-checked rename of a conversation; updates the local list. */
  renameConversation: (id: string, title: string) => Promise<boolean>;
  ready: boolean;
  /** Chat-mode model selector: list from the conversation's agent session. */
  model: string;
  setModel: (value: string) => void;
  modelOptions: ChatModelOption[];
  modelsReady: boolean;
}

export function useAssistantThreads({
  mode,
  resolving,
  isTyping,
  pageCtx,
  contextKey,
  scope,
  listEnabled,
  activeConversationId,
  setActiveConversationId,
  setDraft,
  threadsRef,
  abortRef,
  activeThreadKeyRef,
  setMessages,
  setIsTyping,
  setError,
}: UseAssistantThreadsArgs): UseAssistantThreads {
  const { t } = useTranslation();
  const [conversations, setConversations] = useState<ConversationSummary[]>([]);
  const [conversationsLoading, setConversationsLoading] = useState(false);

  // ─── Cursor pagination (#18) ───
  // Refs hold live cursors (read inside loadMore without re-creating the callback each page).
  const conversationsCursorRef = useRef<string | null>(null);
  const [hasMoreConversations, setHasMoreConversations] = useState(false);
  const [loadingMoreConversations, setLoadingMoreConversations] = useState(false);

  // Messages: first page = newest N (ascending, LC-3); the cursor leads into the
  // past. Per-conversation cursor in a ref Map preserves pagination across switches.
  const messageCursorsRef = useRef<Map<string, string | null>>(new Map());
  const [hasMoreMessages, setHasMoreMessages] = useState(false);
  const [loadingMoreMessages, setLoadingMoreMessages] = useState(false);

  // ─── Chat-mode model selector (#models): два источника. Общий каталог
  // (chatModelsCache, прогрет оверлеем при загрузке приложения) мгновенно даёт
  // селектору список — в т.ч. до выбора беседы и спавна её ACP-сессии; per-conversation
  // запрос (сессия спавнится лениво на первом ходу, поэтому рефетчится после каждого
  // завершённого turn'а: isTyping false→true→false) доуточняет authoritative
  // current_model_id. Выбор PER-CONVERSATION: не отправленный pick живёт в
  // modelPickRef до своего хода; pick ДО создания беседы (пустой контекст) живёт в
  // pendingModelRef и уезжает в лениво созданную беседу.
  const [model, setModelState] = useState('');
  const [modelOptions, setModelOptions] = useState<ChatModelOption[]>([]);
  const [modelsReady, setModelsReady] = useState(false);
  const modelPickRef = useRef<Map<string, string>>(new Map());
  const pendingModelRef = useRef('');
  // Потребление pre-create pick'а обеими точками создания (ленивый send / newChat).
  const adoptPendingPick = useCallback((conversationId: string) => {
    if (!pendingModelRef.current) return;
    modelPickRef.current.set(conversationId, pendingModelRef.current);
    pendingModelRef.current = '';
  }, []);
  const setModel = useCallback(
    (value: string) => {
      setModelState(value);
      if (!activeConversationId) {
        pendingModelRef.current = value;
        return;
      }
      if (value) modelPickRef.current.set(activeConversationId, value);
      else modelPickRef.current.delete(activeConversationId);
    },
    [activeConversationId],
  );
  useEffect(() => {
    if (mode !== 'chat') {
      setModelOptions([]);
      setModelState('');
      setModelsReady(false);
      return;
    }
    // Беседы нет (пустой контекст до ленивого создания): каталог уже даёт рабочий
    // селектор, фоновый prefetch доосвежает его.
    if (!activeConversationId) {
      const seeded = readChatModels();
      setModelOptions(seeded?.options ?? []);
      setModelState(pendingModelRef.current || seeded?.currentModelId || '');
      setModelsReady(true);
      let active = true;
      void prefetchChatModels().then(() => {
        if (!active) return;
        const fresh = readChatModels();
        if (!fresh) return;
        setModelOptions(fresh.options);
        if (!pendingModelRef.current) setModelState(fresh.currentModelId || '');
      });
      return () => {
        active = false;
      };
    }
    // Adopt this conversation's un-sent pick (if any) right away, so a switch
    // never flashes the previous conversation's model; без pick'а дефолт каталога
    // держит слот, пока не приедет current сессии.
    setModelState(modelPickRef.current.get(activeConversationId) ?? '');
    // Каталог (один агент рантайма -> одинаковый список у всех сессий) сидамит
    // селектор мгновенно; точный current сессии приезжает запросом ниже.
    const seeded = readChatModels();
    setModelOptions(seeded?.options ?? []);
    setModelsReady(seeded !== null);
    if (!modelPickRef.current.get(activeConversationId) && seeded?.currentModelId) {
      setModelState(seeded.currentModelId);
    }
    if (isTyping) return;
    let active = true;
    const controller = new AbortController();
    void fetchAssistantChatModels(activeConversationId, controller.signal)
      .then((data) => {
        if (!active) return;
        const options = data.available_models ?? [];
        setModelOptions(options);
        writeChatModelOptions(options);
        setModelState(modelPickRef.current.get(activeConversationId) || data.current_model_id || '');
        setModelsReady(true);
      })
      .catch((e) => {
        // Not fatal: the selector stays enabled with its empty hint.
        if (active && !isAbort(e)) setModelsReady(true);
      });
    return () => {
      active = false;
      controller.abort();
    };
  }, [mode, activeConversationId, isTyping]);

  // Refs guard "Load more" against double-fetch (the loadingMore* state is async, so two clicks in one cycle both pass).
  const loadingMoreConvRef = useRef(false);
  const loadingMoreMsgRef = useRef(false);
  // In-flight lazy create in send: a sync guard (isTyping re-renders too late to block a second send).
  const creatingRef = useRef(false);
  // Mirrors the load effect's active flag for loadMoreConversations (loadMoreMessages is guarded by activeThreadKeyRef).
  const mountedRef = useRef(true);
  useEffect(() => () => { mountedRef.current = false; }, []);

  // Live prop mirrors for post-await stale checks: a create/loadMore resolving after
  // the context or selection moved on must not hijack the panel (synced in render —
  // a post-render effect would land after the first chunks).
  const contextKeyRef = useRef(contextKey);
  contextKeyRef.current = contextKey;
  const activeConversationIdRef = useRef(activeConversationId);
  activeConversationIdRef.current = activeConversationId;
  const listFilterRef = useRef('');
  listFilterRef.current = scope === 'context' && contextKey ? contextKey : '';
  // The hydration effect reads the live typing flag through a ref: with isTyping
  // in its deps its own setIsTyping(true) would re-run it and double-fetch.
  const isTypingRef = useRef(isTyping);
  isTypingRef.current = isTyping;

  // ───────── CHAT mode: load the conversation list (context-filtered in scope 'context') ─────────
  useEffect(() => {
    if (!listEnabled) return;
    let active = true;
    const controller = new AbortController();
    setConversationsLoading(true);
    setError(null);
    // Смена scope/contextKey только рефетчит список: идущий ход живёт в своём кэше
    // (#19) и не рвётся навигацией; аборт делает только смена выбора треда.
    loadingMoreConvRef.current = false;
    setLoadingMoreConversations(false);
    const filter = scope === 'context' && contextKey ? { contextKey } : {};
    void (async () => {
      try {
        const page = await listConversations({ ...filter, signal: controller.signal });
        if (!active) return;
        const list = page.items;
        setConversations(list);
        conversationsCursorRef.current = page.nextCursor;
        setHasMoreConversations(page.nextCursor !== null);
        // Пустой список = пустая панель с живым input (чат создаётся лениво в send).
        if (scope === 'context') setActiveConversationId(list[0]?.id ?? null);
      } catch (e) {
        if (active && !isAbort(e)) setError(t('assistant.failedToLoadConversations'));
      } finally {
        if (active) setConversationsLoading(false);
      }
    })();
    return () => {
      active = false;
      controller.abort();
    };
  }, [listEnabled, scope, contextKey, threadsRef, setActiveConversationId, setError, t]);

  // ───────── CHAT mode: hydrate the active conversation's messages ─────────
  // hydratedKeyRef: сбросы (abort/error/typing) только при СМЕНЕ выбора; флаг
  // isTyping не драйвит эффект — конец хода не сбрасывает ошибку завершившегося turn'а.
  const hydratedKeyRef = useRef<string>('');
  useEffect(() => {
    const key = `chat:${activeConversationId ?? 'none'}`;
    if (mode !== 'chat') {
      hydratedKeyRef.current = '';
      return;
    }
    const selectionChanged = hydratedKeyRef.current !== key;
    hydratedKeyRef.current = key;
    // Навигация/ленивое создание переключает выбор ПОД идущим ходом (в т.ч. на
    // пустой контекст) — не рвём контроллер и не гасим typing; аборт делает
    // только явная смена выбора (selectConversation/newChat/clear).
    const turnInFlight = isTypingRef.current;
    if (selectionChanged && !turnInFlight) {
      abortRef.current?.abort();
      setError(null);
      setIsTyping(false);
    }
    // Нулевой выбор (пустой контекст/удаление последнего чата) — пустая панель.
    if (!activeConversationId) {
      setMessages([]);
      setHasMoreMessages(false);
      return;
    }

    const cached = threadsRef.current.get(activeConversationId);
    if (cached) {
      setMessages(cached);
      // Restore this thread's pagination position from the per-conversation cursor.
      setHasMoreMessages((messageCursorsRef.current.get(activeConversationId) ?? null) !== null);
      return;
    }
    let active = true;
    const controller = new AbortController();
    setIsTyping(true);
    // Page 1 = newest N, ascending; nextCursor leads into the past (LC-3).
    void fetchConversationMessages(activeConversationId, { signal: controller.signal })
      .then((page) => {
        if (!active) return;
        const history = page.items;
        threadsRef.current.set(activeConversationId, history);
        messageCursorsRef.current.set(activeConversationId, page.nextCursor);
        setMessages(history);
        setHasMoreMessages(page.nextCursor !== null);
      })
      .catch((e) => {
        if (active && !isAbort(e)) setError(t('assistant.failedToLoadChatHistory'));
      })
      .finally(() => {
        // Typing может принадлежать фоновому ходу другого треда — не гасим чужой.
        if (active && !turnInFlight) setIsTyping(false);
      });
    return () => {
      active = false;
      controller.abort();
    };
  }, [mode, activeConversationId, abortRef, threadsRef, activeThreadKeyRef, isTypingRef, setMessages, setIsTyping, setError, t]);

  // Apply a chunk to thread k's placeholder; a switched-away thread touches only its cache (#19).
  const appendChunk = useCallback(
    (k: string, placeholderId: string, chunk: string) => {
      if (activeThreadKeyRef.current === k) {
        setMessages((prev) => {
          const next = prev.map((m) =>
            m.id === placeholderId ? { ...m, text: m.text + chunk } : m,
          );
          threadsRef.current.set(k, next);
          return next;
        });
      } else {
        const cached = threadsRef.current.get(k) ?? [];
        threadsRef.current.set(
          k,
          cached.map((m) => (m.id === placeholderId ? { ...m, text: m.text + chunk } : m)),
        );
      }
    },
    [activeThreadKeyRef, threadsRef, setMessages],
  );

  /** Drop an empty placeholder left by an aborted/errored stream (#19). */
  const dropEmptyPlaceholder = useCallback(
    (k: string, placeholderId: string) => {
      if (activeThreadKeyRef.current === k) {
        setMessages((prev) => {
          const next = prev.filter((m) => !(m.id === placeholderId && m.text === ''));
          if (next.length !== prev.length) threadsRef.current.set(k, next);
          return next;
        });
      } else {
        const cached = threadsRef.current.get(k);
        if (!cached) return;
        const next = cached.filter((m) => !(m.id === placeholderId && m.text === ''));
        if (next.length !== cached.length) threadsRef.current.set(k, next);
      }
    },
    [activeThreadKeyRef, threadsRef, setMessages],
  );

  const send = useCallback(
    async (text: string) => {
      const trimmed = text.trim();
      if (!trimmed || isTyping || resolving || creatingRef.current) return;
      if (mode !== 'chat') return;
      // GATE conversations are read-only from the assistant surface; the input is
      // disabled for them, this is a defensive net against any stray invocation.
      const activeConv = conversations.find((c) => c.id === activeConversationId);
      if (activeConv?.kind === 'GATE') return;

      // Ленивое создание: пустой контекст → чат создаётся первым сообщением.
      let conversationId = activeConversationId;
      if (!conversationId) {
        creatingRef.current = true;
        const createController = new AbortController();
        // Как в newChat: смена выбора/действие панели могут отменить идущий create.
        abortRef.current = createController;
        setIsTyping(true);
        const ctxAtSend = contextKey;
        const selectionAtSend = activeConversationId;
        try {
          const created = await createConversation(contextKey ?? undefined, createController.signal);
          // Контекст или выбор ушли вперёд (навигация/newChat) — протухший create отбрасываем.
          if (contextKeyRef.current !== ctxAtSend || activeConversationIdRef.current !== selectionAtSend) {
            setIsTyping(false);
            return;
          }
          conversationId = created.id;
          // Pre-create pick уезжает в свежую беседу (modelPickRef), чтобы
          // post-turn refetch и следующие ходы её не потеряли.
          adoptPendingPick(conversationId);
          const fresh: ConversationSummary = {
            id: conversationId,
            title: null,
            kind: 'ASSISTANT',
            context_key: contextKey,
            updated_at: nowIso(),
          };
          setConversations((prev) => [fresh, ...prev]);
          threadsRef.current.set(conversationId, []);
          messageCursorsRef.current.set(conversationId, null);
          setActiveConversationId(conversationId);
        } catch (e) {
          // Серверное сообщение (например, кап 20) информативнее generic-строки.
          if (!isAbort(e)) setError((e as Error)?.message || t('assistant.failedToCreateConversation'));
          setIsTyping(false);
          return;
        } finally {
          creatingRef.current = false;
          if (abortRef.current === createController) abortRef.current = null;
        }
      }

      // ───────── CHAT mode: stream over the active conversation ─────────
      setError(null);
      const k = conversationId;
      const userMsg: ChatMessage = { id: uuidv4(), role: 'user', text: trimmed };
      setMessages((prev) => {
        const next = [...prev, userMsg];
        threadsRef.current.set(k, next);
        return next;
      });
      setDraft('');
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

      // Consumed only when the turn reached the agent (a chunk or {done}); a pre-agent failure keeps the pick.
      let turnReachedAgent = false;
      try {
        // Выводим каждый чанк сразу, как пришёл; переключение треда отменяет
        // контроллер, а ref-гард (#19) направляет чанки в правильный кэш.
        // Editor/debug snapshots are scoped to the current page at send time.
        const changes = pageCtx.screen === AssistantScreen.FlowEditor
          ? buildFlowEditorChanges()
          : pageCtx.screen === AssistantScreen.FlowDebug ? buildFlowDebugChanges(pageCtx)
            : pageCtx.screen === AssistantScreen.Benchmark ? buildBenchmarkChanges(pageCtx) : [];
        const ctx = buildChatContext(trimmed, pageCtx, changes, model || undefined);
        const finished = await streamAssistantMessage(conversationId, ctx, controller.signal, (event) => {
          if (controller.signal.aborted) return;
          if (event.type === 'message' && typeof event.text === 'string') {
            turnReachedAgent = true;
            appendChunk(k, placeholderId, event.text);
          } else if (event.type === 'done') {
            turnReachedAgent = true;
          } else if (event.type === 'error') {
            // Деталь от агента (например, "ACP agent error -32603: Internal error") —
            // второй строкой под нашим человекочитаемым сообщением.
            const base = event.message || event.code || t('assistant.streamFailed');
            setError(event.detail ? `${base}\n${event.detail}` : base);
            // Симметрично catch-abort: убираем пустой плейсхолдер (#19).
            dropEmptyPlaceholder(k, placeholderId);
          }
          // 'ping' = heartbeat keepalive (no-op); 'done' resolves streamAssistantChat, isTyping cleared in finally.
        });
        if (!controller.signal.aborted && !finished) {
          // Транспорт оборвался до {done}/{error} (прокси/таймаут на середине хода).
          setError(t('assistant.streamFailed'));
          dropEmptyPlaceholder(k, placeholderId);
        }
      } catch (e) {
        if (!isAbort(e)) {
          setError((e as Error)?.message ?? t('assistant.requestFailed'));
        }
        // All three error paths (abort / in-band error event / thrown error) drop
        // the empty placeholder symmetrically (#19); no-op if partial text arrived.
        dropEmptyPlaceholder(k, placeholderId);
      } finally {
        // A completed turn consumes the pick: the post-turn refetch adopts the
        // session's authoritative current model (self-heals a silently skipped one).
        if (turnReachedAgent) modelPickRef.current.delete(k);
        // The backward cursor (into the past) never re-fetches the optimistic
        // tail, so the pagination position survives a send (LC-3). A turn ending
        // in the background (panel moved to another context) still owns typing
        // until a later action replaced the controller.
        if (activeThreadKeyRef.current === k || abortRef.current === controller) {
          setIsTyping(false);
        }
        if (abortRef.current === controller) abortRef.current = null;
      }
    },
    [isTyping, resolving, mode, activeConversationId, contextKey, conversations, pageCtx, model, setDraft, threadsRef, abortRef, activeThreadKeyRef, setMessages, setIsTyping, setError, setActiveConversationId, appendChunk, dropEmptyPlaceholder, adoptPendingPick, t],
  );

  const selectConversation = useCallback(
    (id: string) => {
      if (!listEnabled) return;
      abortRef.current?.abort();
      setIsTyping(false);
      setError(null);
      setActiveConversationId(id);
      // Message hydration (cache or fetch) is handled by the dedicated effect.
    },
    [listEnabled, abortRef, setIsTyping, setError, setActiveConversationId],
  );

  const newChat = useCallback(async () => {
    if (!listEnabled) return;
    abortRef.current?.abort();
    setIsTyping(false);
    setError(null);
    const controller = new AbortController();
    // Register the create controller so a follow-up action can abort an in-flight create.
    abortRef.current = controller;
    try {
      const created = await createConversation(contextKey ?? undefined, controller.signal);
      // Как в ленивом send: pick из пустой панели до создания уезжает в новый чат.
      adoptPendingPick(created.id);
      const fresh: ConversationSummary = {
        id: created.id,
        title: null,
        kind: 'ASSISTANT',
        context_key: contextKey,
        updated_at: nowIso(),
      };
      setConversations((prev) => [fresh, ...prev]);
      threadsRef.current.set(created.id, []);
      messageCursorsRef.current.set(created.id, null);
      setActiveConversationId(created.id);
      setMessages([]);
    } catch (e) {
      // Серверное сообщение (например, кап 20) информативнее generic-строки.
      if (!isAbort(e)) setError((e as Error)?.message || t('assistant.failedToCreateConversation'));
    } finally {
      if (abortRef.current === controller) abortRef.current = null;
    }
  }, [listEnabled, contextKey, abortRef, threadsRef, setActiveConversationId, setMessages, setIsTyping, setError, adoptPendingPick, t]);

  const clear = useCallback(async (): Promise<boolean> => {
    if (mode !== 'chat') return false;
    // Delete the active conversation, evict from cache, stay in the current scope:
    // pick the first remaining, or an empty panel (the next send creates lazily).
    if (!activeConversationId) return false;
    abortRef.current?.abort();
    setIsTyping(false);
    setError(null);
    const targetId = activeConversationId;
    const controller = new AbortController();
    try {
      await deleteConversation(targetId, controller.signal);
    } catch (e) {
      if (!isAbort(e)) {
        setError(t('assistant.failedToDeleteConversation'));
        // Delete failed: conversation still exists server-side and in the list.
        return false;
      }
      // Aborted mid-delete: still clean up locally so the UI is consistent.
    }
    threadsRef.current.delete(targetId);
    messageCursorsRef.current.delete(targetId);
    const remaining = conversations.filter((c) => c.id !== targetId);
    setConversations(remaining);
    const next = remaining[0];
    setActiveConversationId(next ? next.id : null);
    return true;
  }, [mode, activeConversationId, conversations, abortRef, threadsRef, setActiveConversationId, setIsTyping, setError, t]);

  // Owner-checked rename; updates the local list in place. Returns true on success.
  const renameConversation = useCallback(
    async (id: string, title: string): Promise<boolean> => {
      if (mode !== 'chat') return false;
      const trimmed = title.trim();
      if (!trimmed) return false;
      const controller = new AbortController();
      try {
        const updated = await renameConversationApi(id, trimmed, controller.signal);
        setConversations((prev) =>
          prev.map((c) =>
            c.id === id
              ? { ...c, title: updated.title, kind: updated.kind ?? c.kind, updated_at: updated.updated_at ?? c.updated_at }
              : c,
          ),
        );
        return true;
      } catch (e) {
        if (!isAbort(e)) setError(t('assistant.rename_error'));
        return false;
      }
    },
    [mode, setError, t],
  );

  // Send is safe once the list has settled (lazy create covers a null selection).
  const ready = !conversationsLoading;

  // ─── Load more conversations (#18): append the next (older) page ───
  const loadMoreConversations = useCallback(() => {
    if (!listEnabled) return;
    const cursor = conversationsCursorRef.current;
    if (!cursor || loadingMoreConvRef.current) return;
    loadingMoreConvRef.current = true;
    setLoadingMoreConversations(true);
    const controller = new AbortController();
    // Страницу чужого фильтра (scope/contextKey сменились в полёте) не дописываем
    // и курсор нового контекста не затираем.
    const filterAtStart = listFilterRef.current;
    const stale = () => listFilterRef.current !== filterAtStart;
    const filter = scope === 'context' && contextKey ? { contextKey } : {};
    void listConversations({ ...filter, cursor, signal: controller.signal })
      .then((page) => {
        if (!mountedRef.current || stale()) return;
        // Conversations are newest-first; pages go older → append at the end.
        setConversations((prev) => {
          const seen = new Set(prev.map((c) => c.id));
          return [...prev, ...page.items.filter((c) => !seen.has(c.id))];
        });
        conversationsCursorRef.current = page.nextCursor;
        setHasMoreConversations(page.nextCursor !== null);
      })
      .catch((e) => {
        if (mountedRef.current && !stale() && !isAbort(e)) setError(t('assistant.failedToLoadMoreConversations'));
      })
      .finally(() => {
        // List-эффект нового фильтра уже сбросил флаги — не мешаем новому циклу.
        if (stale()) return;
        loadingMoreConvRef.current = false;
        if (mountedRef.current) setLoadingMoreConversations(false);
      });
  }, [listEnabled, scope, contextKey, setConversations, setError, t]);

  // ─── Load more messages (#18 + LC-3): prepend the next (older) page ───
  const loadMoreMessages = useCallback(() => {
    if (mode !== 'chat' || !activeConversationId) return;
    const cursor = messageCursorsRef.current.get(activeConversationId) ?? null;
    if (!cursor || loadingMoreMsgRef.current) return;
    loadingMoreMsgRef.current = true;
    setLoadingMoreMessages(true);
    const k = activeConversationId;
    const controller = new AbortController();
    void fetchConversationMessages(k, { cursor, signal: controller.signal })
      .then((page) => {
        // Messages are oldest-first; pages go older → prepend at the top.
        const cached = threadsRef.current.get(k) ?? [];
        const merged = prependOlderMessages(cached, page.items);
        threadsRef.current.set(k, merged);
        messageCursorsRef.current.set(k, page.nextCursor);
        // Only the still-active thread owns the visible messages + flag (#19
        // closure-race guard): a switched-away fetch still updates its cache.
        if (activeThreadKeyRef.current === k) {
          setMessages(merged);
          setHasMoreMessages(page.nextCursor !== null);
        }
      })
      .catch((e) => {
        if (!isAbort(e)) setError(t('assistant.failedToLoadMoreMessages'));
      })
      .finally(() => {
        loadingMoreMsgRef.current = false;
        setLoadingMoreMessages(false);
      });
  }, [mode, activeConversationId, activeThreadKeyRef, threadsRef, setMessages, setError, t]);

  return {
    conversations,
    conversationsLoading,
    hasMoreConversations,
    loadingMoreConversations,
    loadMoreConversations,
    selectConversation,
    newChat,
    send,
    hasMoreMessages,
    loadingMoreMessages,
    loadMoreMessages,
    clear,
    renameConversation,
    ready,
    model,
    setModel,
    modelOptions,
    modelsReady,
  };
}
