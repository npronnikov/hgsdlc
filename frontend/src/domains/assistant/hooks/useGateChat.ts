import { useCallback, useEffect, useLayoutEffect, useRef, useState, type Dispatch, type MutableRefObject, type SetStateAction } from 'react';
import { useTranslation } from 'react-i18next';
import { v4 as uuidv4 } from 'uuid';
import { askGate, fetchGateChat, fetchGateChatModels } from '../api';
import type { ChatMessage } from '../model';
import type { ChatModelOption, ChatSessionOption } from '@domains/runtime/gate';
import type { AssistantMode } from './useAssistantMode';
import { accessDenied, isAbort, threadKey } from './assistantThreadStore';

// «gate-ask завершён» → useRunGateRows рефетчит список строк (ход создаёт
// GATE-разговор: label/conversationId строк устаревают).
export type GateAskListener = (runId: string | null) => void;
const gateAskListeners = new Set<GateAskListener>();

export function subscribeGateAskSettled(listener: GateAskListener): () => void {
  gateAskListeners.add(listener);
  return () => {
    gateAskListeners.delete(listener);
  };
}

export function notifyGateAskSettled(runId: string | null = null): void {
  gateAskListeners.forEach((listener) => listener(runId));
}

// Gate-mode engine: hydrates gate chat + selectors, sends via askGate. Shared state owned by the facade.
export interface UseGateChatArgs {
  mode: AssistantMode;
  gateId: string | null;
  runId: string | null;
  resolving: boolean;
  isTyping: boolean;
  threadsRef: MutableRefObject<Map<string, ChatMessage[]>>;
  activeThreadKeyRef: MutableRefObject<string>;
  setMessages: Dispatch<SetStateAction<ChatMessage[]>>;
  setIsTyping: (v: boolean) => void;
  setDraft: (text: string) => void;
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
  activeThreadKeyRef,
  setMessages,
  setIsTyping,
  setError,
  setDraft,
}: UseGateChatArgs): UseGateChat {
  const { t } = useTranslation();
  const [model, setModel] = useState('');
  const [session, setSession] = useState('');
  const [dedicatedSession, setDedicatedSession] = useState(false);
  const [modelOptions, setModelOptions] = useState<ChatModelOption[]>([]);
  const [sessionOptions, setSessionOptions] = useState<ChatSessionOption[]>([]);
  const [historyReady, setHistoryReady] = useState(false);
  const pending = useRef(new Map<string, AbortController>());
  useEffect(() => {
    const requests = pending.current;
    return () => requests.forEach(request => request.abort());
  }, []);
  const [selectorsReady, setSelectorsReady] = useState(false);

  const clearSelectors = useCallback(() => {
    setModelOptions([]);
    setSessionOptions([]);
    setDedicatedSession(false);
    setModel('');
    setSession('');
    setSelectorsReady(false);
  }, []);

  // History and selectors belong to one Gate. Never let a late success of
  // either request repopulate the panel after the other has reported denial.
  useLayoutEffect(() => {
    clearSelectors();
    setHistoryReady(false);
    setMessages([]);
    setIsTyping(false);
    setError(null);
    if (mode !== 'gate' || !gateId) return;

    const k = threadKey(mode, gateId, null);
    const controller = new AbortController();
    const { signal } = controller;
    const fail = (error: unknown, message: string) => {
      if (signal.aborted || isAbort(error)) return;
      if (accessDenied(error)) {
        controller.abort();
        threadsRef.current.delete(k);
        clearSelectors();
        setHistoryReady(false);
        setMessages([]);
        setIsTyping(false);
      }
      setError(message);
    };

    const cached = threadsRef.current.get(k);
    if (cached) {
      setIsTyping(pending.current.has(k));
    } else {
      setIsTyping(true);
      void fetchGateChat(gateId, signal)
        .then((history) => {
          if (signal.aborted) return;
          threadsRef.current.set(k, history);
          setMessages(history);
          setHistoryReady(true);
        })
        .catch(error => fail(error, t('assistant.failedToLoadChatHistory')))
        .finally(() => {
          if (!signal.aborted) setIsTyping(false);
        });
    }

    void fetchGateChatModels(gateId, undefined, signal)
      .then((data) => {
        if (signal.aborted) return;
        // Reopening a cached thread still requires a successful Gate access check.
        const current = threadsRef.current.get(k);
        if (cached && !current) return;
        if (cached && current) {
          setMessages(current);
          setHistoryReady(true);
        }
        setModelOptions(data.available_models ?? []);
        setSessionOptions(data.available_sessions ?? []);
        setDedicatedSession(data.dedicated_session === true);
        setModel(data.current_model_id || '');
        setSession(data.current_session_id || '');
        setSelectorsReady(true);
      })
      .catch(error => fail(error, t('assistant.failedToLoadModelsSessions')));

    return () => controller.abort();
  }, [mode, gateId, clearSelectors, threadsRef, setMessages, setIsTyping, setError, t]);

  const ready = mode === 'gate' && !!gateId && historyReady && selectorsReady && !resolving;
  const send = useCallback(
    async (text: string) => {
      const trimmed = text.trim();
      if (!trimmed || isTyping || !ready || !gateId) return;
      const k = threadKey(mode, gateId, null);
      if (pending.current.has(k)) return;
      const previous = threadsRef.current.get(k);
      if (!previous) return;

      const controller = new AbortController();
      pending.current.set(k, controller);
      const userMsg: ChatMessage = { id: uuidv4(), role: 'user', text: trimmed };
      const turn = [...previous, userMsg];
      threadsRef.current.set(k, turn);
      setMessages(turn);
      setDraft('');
      setError(null);
      setIsTyping(true);
      try {
        const reply = await askGate(
          gateId,
          { question: trimmed, model: model || undefined, sessionId: session || undefined },
          controller.signal,
        );
        if (controller.signal.aborted || !threadsRef.current.has(k)) return;
        const replyMsg: ChatMessage = { id: uuidv4(), role: 'assistant', text: reply };
        const complete = [...turn, replyMsg];
        threadsRef.current.set(k, complete);
        if (activeThreadKeyRef.current === k) setMessages(complete);
      } catch (error) {
        if (!isAbort(error) && !controller.signal.aborted) {
          const denied = accessDenied(error) || !threadsRef.current.has(k);
          if (denied) threadsRef.current.delete(k);
          else threadsRef.current.set(k, previous);
          setDraft(text);
          if (activeThreadKeyRef.current === k) {
            setMessages(denied ? [] : previous);
            if (denied) {
              setHistoryReady(false);
              clearSelectors();
            }
            setError((error as Error)?.message ?? t('assistant.requestFailed'));
          }
        }
      } finally {
        if (pending.current.get(k) === controller) {
          pending.current.delete(k);
          if (activeThreadKeyRef.current === k) setIsTyping(false);
          if (!controller.signal.aborted) notifyGateAskSettled(runId);
        }
      }
    },
    [ready, isTyping, mode, gateId, runId, model, session, threadsRef, activeThreadKeyRef,
      clearSelectors, setDraft, setMessages, setIsTyping, setError, t],
  );

  const clear = useCallback(() => {
    if (mode !== 'gate' || !historyReady) return;
    // Gate mode: clear local view only (no server-side delete).
    const k = threadKey(mode, gateId, null);
    pending.current.get(k)?.abort();
    pending.current.delete(k);
    threadsRef.current.set(k, []);
    setMessages([]);
    setError(null);
    setIsTyping(false);
  }, [mode, gateId, historyReady, threadsRef, setMessages, setError, setIsTyping]);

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
