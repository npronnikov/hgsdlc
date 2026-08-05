import { useCallback, useEffect, useRef, useState } from 'react';
import { v4 as uuidv4 } from 'uuid';
import {
  streamAssistantMessage,
  fetchGateChatModels,
  fetchGateChat,
  askGate,
} from '../api';
import type { ChatMessage } from '../model';
import type { ChatModelOption, ChatSessionOption } from '@domains/runtime/gate';
import type { AssistantMode } from './useAssistantMode';

/** Keep the "typing" indicator visible briefly even for instant stub replies. */
const MIN_DELAY_MS = 400;

const delay = (ms: number): Promise<void> => new Promise((resolve) => setTimeout(resolve, ms));

export interface UseAssistantChatArgs {
  mode: AssistantMode;
  gateId: string | null;
  runId: string | null;
  resolving: boolean;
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
}

/** conversationKey = gate mode ? `gate:${gateId}` : 'global'. */
function threadKey(mode: AssistantMode, gateId: string | null): string {
  return mode === 'gate' && gateId ? `gate:${gateId}` : 'global';
}

export function useAssistantChat({
  mode,
  gateId,
  runId,
  resolving,
}: UseAssistantChatArgs): UseAssistantChat {
  const key = threadKey(mode, gateId);

  const [messages, setMessages] = useState<ChatMessage[]>([]);
  const [isTyping, setIsTyping] = useState(false);
  const [error, setError] = useState<string | null>(null);

  // Persist every thread in-memory so navigating gate<->stub keeps the global one.
  const threadsRef = useRef<Map<string, ChatMessage[]>>(new Map());

  // Selectors state (gate mode).
  const [model, setModel] = useState('');
  const [session, setSession] = useState('');
  const [modelOptions, setModelOptions] = useState<ChatModelOption[]>([]);
  const [sessionOptions, setSessionOptions] = useState<ChatSessionOption[]>([]);
  const [selectorsReady, setSelectorsReady] = useState(false);

  const abortRef = useRef<AbortController | null>(null);
  useEffect(() => () => abortRef.current?.abort(), []);

  // Switch the active thread on key change; lazily hydrate gate history.
  useEffect(() => {
    abortRef.current?.abort();
    setError(null);
    setIsTyping(false);

    const cached = threadsRef.current.get(key);
    if (cached) {
      setMessages(cached);
      return;
    }
    if (mode === 'gate' && gateId) {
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
          if (active && (e as Error)?.name !== 'AbortError') setError('Failed to load chat history');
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
  }, [key, mode, gateId]);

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
        if (active && (e as Error)?.name !== 'AbortError') {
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
      const k = threadKey(mode, gateId);

      setError(null);
      const userMsg: ChatMessage = { id: uuidv4(), role: 'user', text: trimmed };
      setMessages((prev) => {
        const next = [...prev, userMsg];
        threadsRef.current.set(k, next);
        return next;
      });
      setIsTyping(true);

      const controller = new AbortController();
      abortRef.current = controller;
      const startedAt = Date.now();

      let assistantPlaceholderId: string | null = null;
      try {
        if (mode === 'gate' && gateId) {
          const reply = await askGate(
            gateId,
            { question: trimmed, model: model || undefined, sessionId: session || undefined },
            controller.signal,
          );
          if (Date.now() - startedAt < MIN_DELAY_MS) {
            await delay(MIN_DELAY_MS - (Date.now() - startedAt));
          }
          // Append only if still on the same thread (user may have switched).
          if (threadKey(mode, gateId) === k) {
            setMessages((prev) => {
              const replyMsg: ChatMessage = { id: uuidv4(), role: 'assistant', text: reply };
              const next = [...prev, replyMsg];
              threadsRef.current.set(k, next);
              return next;
            });
          }
        } else {
          // STUB mode теперь стримит через /api/assistant/chat/stream (NDJSON).
          // Создаём оптимистичное user-сообщение (уже добавлено выше) и пустой
          // assistant-плейсхолд, в который накапливаем чанки; isTyping=true крутит
          // индикатор. gate-режим (askGate) выше оставлен без изменений.
          assistantPlaceholderId = uuidv4();
          const placeholderId = assistantPlaceholderId;
          setMessages((prev) => {
            const next = [
              ...prev,
              { id: placeholderId, role: 'assistant', text: '' } as ChatMessage,
            ];
            threadsRef.current.set(k, next);
            return next;
          });

          // Выводим каждый чанк сразу, как пришёл — рвано, без сглаживания
          // (без typewriter/батчинга). Переключение треда отменяет контроллер —
          // чанки не должны попасть в новый тред.
          await streamAssistantMessage(trimmed, controller.signal, (event) => {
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
            // снимается в outer finally.
          });
        }
      } catch (e) {
        if ((e as Error)?.name !== 'AbortError') {
          setError((e as Error)?.message ?? 'request failed');
        } else if (assistantPlaceholderId) {
          // Убираем пустой плейсхолд, оставленный отменённым стримом.
          const placeholderId = assistantPlaceholderId;
          setMessages((prev) => {
            const next = prev.filter((m) => !(m.id === placeholderId && m.text === ''));
            if (next.length !== prev.length) threadsRef.current.set(k, next);
            return next;
          });
        }
      } finally {
        if (threadKey(mode, gateId) === k) setIsTyping(false);
        abortRef.current = null;
      }
    },
    [isTyping, resolving, mode, gateId, model, session],
  );

  const clear = useCallback(() => {
    abortRef.current?.abort();
    threadsRef.current.set(threadKey(mode, gateId), []);
    setMessages([]);
    setError(null);
    setIsTyping(false);
  }, [mode, gateId]);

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
  };
}
