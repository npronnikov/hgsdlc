import { useCallback, useEffect, useState, type Dispatch, type MutableRefObject, type SetStateAction } from 'react';
import { useTranslation } from 'react-i18next';
import { v4 as uuidv4 } from 'uuid';
import { askGate, fetchGateChat, fetchGateChatModels } from '../api';
import type { ChatMessage } from '../model';
import type { ChatModelOption, ChatSessionOption } from '@domains/runtime/gate';
import type { AssistantMode } from './useAssistantMode';
import { isAbort, threadKey } from './assistantThreadStore';

// «gate-ask завершён» → useRunGateRows рефетчит список строк (ход создаёт
// GATE-разговор: label/conversationId строк устаревают).
export type GateAskListener = () => void;
const gateAskListeners = new Set<GateAskListener>();

export function subscribeGateAskSettled(listener: GateAskListener): () => void {
  gateAskListeners.add(listener);
  return () => {
    gateAskListeners.delete(listener);
  };
}

export function notifyGateAskSettled(): void {
  gateAskListeners.forEach((listener) => listener());
}

// Gate-mode engine: hydrates gate chat + selectors, sends via askGate. Shared state owned by the facade.
export interface UseGateChatArgs {
  mode: AssistantMode;
  gateId: string | null;
  runId: string | null;
  resolving: boolean;
  isTyping: boolean;
  threadsRef: MutableRefObject<Map<string, ChatMessage[]>>;
  abortRef: MutableRefObject<AbortController | null>;
  activeThreadKeyRef: MutableRefObject<string>;
  setMessages: Dispatch<SetStateAction<ChatMessage[]>>;
  setIsTyping: (v: boolean) => void;
  setError: (e: string | null) => void;
}

export interface UseGateChat {
  model: string;
  session: string;
  modelOptions: ChatModelOption[];
  sessionOptions: ChatSessionOption[];
  dedicatedSession: boolean;
  setModel: (value: string) => void;
  setSession: (value: string) => void;
  selectorsReady: boolean;
  contextHint: string;
  send: (text: string) => Promise<void>;
  clear: () => void;
  ready: boolean;
}

export function useGateChat({
  mode,
  gateId,
  runId,
  resolving,
  isTyping,
  threadsRef,
  abortRef,
  activeThreadKeyRef,
  setMessages,
  setIsTyping,
  setError,
}: UseGateChatArgs): UseGateChat {
  const { t } = useTranslation();
  const [model, setModel] = useState('');
  const [session, setSession] = useState('');
  const [dedicatedSession, setDedicatedSession] = useState(false);
  const [modelOptions, setModelOptions] = useState<ChatModelOption[]>([]);
  const [sessionOptions, setSessionOptions] = useState<ChatSessionOption[]>([]);
  const [selectorsReady, setSelectorsReady] = useState(false);

  // ───────── GATE mode: lazily hydrate gate chat history on key change ─────────
  useEffect(() => {
    if (mode !== 'gate') return;
    const k = threadKey(mode, gateId, null);
    // Чужой (чатовый) стрим не рвём: авто-выбор гейт-строки не должен убивать
    // идущий ответ — чанки и так пишутся в кэш своего треда (#19).
    setError(null);
    setIsTyping(false);

    const cached = threadsRef.current.get(k);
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
          threadsRef.current.set(k, history);
          setMessages(history);
        })
        .catch((e) => {
          if (active && !isAbort(e)) setError(t('assistant.failedToLoadChatHistory'));
        })
        .finally(() => {
          if (active) setIsTyping(false);
        });
      return () => {
        active = false;
        controller.abort();
      };
    }
    threadsRef.current.set(k, []);
    setMessages([]);
  }, [mode, gateId, abortRef, threadsRef, setMessages, setIsTyping, setError, t]);

  // Смена гейт-строки обнуляет model/session (у каждого гейта своя сессия
  // агента): иначе ask уходит с моделью предыдущего гейта.
  useEffect(() => {
    setModel('');
    setSession('');
    setDedicatedSession(false);
  }, [gateId]);

  // Load selectors when entering gate mode.
  useEffect(() => {
    if (mode !== 'gate' || !gateId) {
      setModelOptions([]);
      setSessionOptions([]);
      setDedicatedSession(false);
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
        setDedicatedSession(data.dedicated_session === true);
        setModel((prev) => prev || data.current_model_id || '');
        setSession((prev) => prev || data.current_session_id || '');
        setSelectorsReady(true);
      })
      .catch((e) => {
        if (active && !isAbort(e)) {
          setError(t('assistant.failedToLoadModelsSessions'));
          setSelectorsReady(true);
        }
      });
    return () => {
      active = false;
      controller.abort();
    };
  }, [mode, gateId, setError, t]);

  const send = useCallback(
    async (text: string) => {
      const trimmed = text.trim();
      if (!trimmed || isTyping || resolving) return;
      if (mode !== 'gate' || !gateId) return;

      setError(null);
      const userMsg: ChatMessage = { id: uuidv4(), role: 'user', text: trimmed };
      const k = threadKey(mode, gateId, null);
      setMessages((prev) => {
        const next = [...prev, userMsg];
        threadsRef.current.set(k, next);
        return next;
      });
      setIsTyping(true);

      const controller = new AbortController();
      abortRef.current = controller;
      try {
        const reply = await askGate(
          gateId,
          { question: trimmed, model: model || undefined, sessionId: session || undefined },
          controller.signal,
        );
        const replyMsg: ChatMessage = { id: uuidv4(), role: 'assistant', text: reply };
        if (activeThreadKeyRef.current === k) {
          setMessages((prev) => {
            const next = [...prev, replyMsg];
            threadsRef.current.set(k, next);
            return next;
          });
        } else {
          const cached = threadsRef.current.get(k) ?? [];
          threadsRef.current.set(k, [...cached, replyMsg]);
        }
      } catch (e) {
        if (!isAbort(e)) setError((e as Error)?.message ?? t('assistant.requestFailed'));
      } finally {
        // Only the still-active thread owns the shared typing flag (#19).
        if (activeThreadKeyRef.current === k) setIsTyping(false);
        if (abortRef.current === controller) abortRef.current = null;
        // The turn may have lazily created the GATE conversation → rows refresh.
        notifyGateAskSettled();
      }
    },
    [isTyping, resolving, mode, gateId, model, session, threadsRef, abortRef, activeThreadKeyRef, setMessages, setIsTyping, setError, t],
  );

  const clear = useCallback(() => {
    if (mode !== 'gate') return;
    // Gate mode: clear local view only (no server-side delete).
    abortRef.current?.abort();
    const k = threadKey(mode, gateId, null);
    threadsRef.current.set(k, []);
    setMessages([]);
    setError(null);
    setIsTyping(false);
  }, [mode, gateId, abortRef, threadsRef, setMessages, setError, setIsTyping]);

  const contextHint = (() => {
    if (mode !== 'gate') return '';
    const runPart = runId ? t('assistant.gateContextRunPrefix', { runId }) : '';
    if (!session) return `${runPart}${t(dedicatedSession ? 'assistant.gateDedicatedSession' : 'assistant.gateContextNoSession')}`;
    const so = sessionOptions.find(
      (o) => (o.session_id || o.sessionId || o.value) === session,
    );
    const node = so?.node_id || so?.nodeId || 'ai';
    const attempt = so?.attempt_no || so?.attemptNo || 1;
    return `${runPart}${t('assistant.gateContextNodeAttempt', { node, attempt })}`;
  })();

  const ready = !resolving;

  return {
    model,
    session,
    modelOptions,
    sessionOptions,
    dedicatedSession,
    setModel,
    setSession,
    selectorsReady,
    contextHint,
    send,
    clear,
    ready,
  };
}
