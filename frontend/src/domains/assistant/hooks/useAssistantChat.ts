import { useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { v4 as uuid } from 'uuid';
import {
  askGate, createConversation, deleteConversation, fetchConversationMessages,
  fetchGateChat, listConversations, streamAssistantMessage,
} from '../api';
import {
  getAssistantProposals, markAssistantProposalDecided, prependOlderMessages, type ChatMessage,
} from '../model';
import { draftKey, readDraft, removeDraft, writeDraft } from './assistantThreadStore';
import { currentContext } from './useAssistantContext';
import { useAssistantModels } from './useAssistantModels';
import type { AssistantPage } from './useAssistantPage';

interface History {
  id: string | null;
  readOnly: boolean;
  messages: ChatMessage[];
  nextCursor: string | null;
  newSessionAt?: string | null;
}

const empty: History = { id: null, messages: [], nextCursor: null, readOnly: false };
const PAGE_SIZE = 20;

async function historyFor(key: string, gateId: string | null, signal: AbortSignal): Promise<History> {
  if (gateId) return fetchGateChat(gateId, signal);
  const { items } = await listConversations({ contextKey: key, signal });
  signal.throwIfAborted();
  const current = items.find(row => row.context_key === key && row.kind === 'ASSISTANT');
  if (!current) return empty;
  const page = await fetchConversationMessages(current.id, { signal, limit: PAGE_SIZE });
  return { id: current.id, newSessionAt: current.new_session_at, readOnly: false, messages: page.items, nextCursor: page.nextCursor };
}

function denied(error: unknown) {
  const status = (error as { status?: number })?.status;
  return status === 401 || status === 403 || status === 404 || status === 410;
}

// The enclosing window is keyed by user and canonical page. A close hides that window,
// while the turn can finish. Reopening must confirm access before rendering any cached data.
export function useAssistantChat(page: AssistantPage, visible: boolean) {
  const { t } = useTranslation();
  const { key, owner, gateId, onConversation } = page;
  const [history, setHistory] = useState(empty);
  const [ready, setReady] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [draft, setText] = useState('');
  const [selectedDiff, setDiff] = useState('');
  const [isTyping, setTyping] = useState(false);
  const [clearing, setClearing] = useState(false);
  const [loadingMore, setLoadingMore] = useState(false);
  const [revision, setRevision] = useState(0);
  const refresh = useCallback(() => setRevision(n => n + 1), []);
  const turn = useRef<AbortController>();
  const clearingRequest = useRef<AbortController>();
  const moreRequest = useRef<AbortController>();
  const currentId = useRef<string | null>(null);
  const loaded = useRef(false);
  const readOnly = history.readOnly || !!page.gateClosed;
  const models = useAssistantModels(gateId, history.id, visible && ready && !readOnly && !isTyping && !clearing);

  const setDraft = (value: string) => {
    const name = draftKey(owner, key, currentId.current);
    if (value) writeDraft(name, value);
    else removeDraft(name);
    setText(value);
  };

  const setSelectedDiff = (value: string) => {
    const name = draftKey(owner, key, currentId.current) + ':diff';
    if (value) writeDraft(name, value);
    else removeDraft(name);
    setDiff(value);
  };

  const forget = useCallback((id: string | null) => {
    const name = draftKey(owner, key, id);
    removeDraft(name);
    removeDraft(name + ':diff');
    if (!id) return;
    for (const proposal of getAssistantProposals()) {
      if (proposal.conversationId === id && proposal.status === 'PENDING') {
        markAssistantProposalDecided(proposal.id, 'DECLINED');
      }
    }
  }, [owner, key]);

  useLayoutEffect(() => () => {
    turn.current?.abort();
    clearingRequest.current?.abort();
    moreRequest.current?.abort();
  }, []);

  useEffect(() => {
    if (!visible) return;
    const onVisible = () => {
      if (!document.hidden && !turn.current && !clearingRequest.current) refresh();
    };
    document.addEventListener('visibilitychange', onVisible);
    return () => document.removeEventListener('visibilitychange', onVisible);
  }, [visible, refresh]);

  useLayoutEffect(() => {
    setReady(false);
    if (!visible) return;
    const controller = new AbortController();
    const { signal } = controller;
    setError(null);
    const active = turn.current;
    void historyFor(key, gateId, signal).then(next => {
      if (signal.aborted) return;
      if (active && currentId.current === next.id) {
        // A live stream already owns the tail. A persisted prefix must not replace it.
        if (next.readOnly) setHistory(previous => ({ ...previous, readOnly: true }));
        setReady(true);
        return;
      }
      if (active && !turn.current) { refresh(); return; }
      if (currentId.current && currentId.current !== next.id) {
        turn.current?.abort();
        forget(currentId.current);
      }
      const keepDraft = loaded.current && currentId.current === next.id;
      loaded.current = true;
      currentId.current = next.id;
      onConversation(next.id);
      if (!keepDraft) {
        const name = draftKey(owner, key, next.id);
        setText(readDraft(name) ?? '');
        setDiff(readDraft(name + ':diff') ?? '');
      }
      setHistory(previous => {
        if (previous.id !== next.id || gateId || !next.messages.length) return next;
        // Keep loaded pages and reading position if the head of the refreshed page still overlaps.
        const first = previous.messages.findIndex(row => row.id === next.messages[0]?.id);
        return first > 0 ? {
          ...next, messages: [...previous.messages.slice(0, first), ...next.messages], nextCursor: previous.nextCursor,
        } : next;
      });
      setReady(true);
    }).catch(() => {
      if (signal.aborted) return;
      turn.current?.abort();
      setHistory(empty);
      setError(t('assistant.failedToLoadChatHistory'));
    });
    return () => {
      controller.abort();
      moreRequest.current?.abort();
    };
  }, [key, gateId, owner, onConversation, visible, revision, refresh, forget, t]);

  const loadMore = async () => {
    const { id, nextCursor } = history;
    if (!ready || !id || !nextCursor || moreRequest.current) return;
    const controller = new AbortController();
    moreRequest.current = controller;
    setLoadingMore(true);
    try {
      const previous = await fetchConversationMessages(id, {
        signal: controller.signal, cursor: nextCursor, limit: PAGE_SIZE,
      });
      if (controller.signal.aborted) return;
      setHistory(live => live.id === id ? {
        ...live, messages: prependOlderMessages(live.messages, previous.items), nextCursor: previous.nextCursor,
      } : live);
    } catch (reason) {
      if (!controller.signal.aborted) {
        if (denied(reason)) refresh();
        else setError(t('assistant.failedToLoadMoreMessages'));
      }
    } finally {
      moreRequest.current = undefined;
      setLoadingMore(false);
    }
  };

  const clear = async (expected: string) => {
    if (expected !== currentId.current || !ready || readOnly || turn.current || clearingRequest.current) return;
    const controller = new AbortController();
    clearingRequest.current = controller;
    moreRequest.current?.abort();
    setClearing(true);
    setError(null);
    try {
      await deleteConversation(expected, gateId, controller.signal);
      if (controller.signal.aborted || currentId.current !== expected) return;
      forget(expected);
      forget(null);
      setText('');
      setDiff('');
      currentId.current = null;
      onConversation(null);
      setHistory(empty);
      models.setModel(models.model);
      refresh();
    } catch (reason) {
      if (controller.signal.aborted) return;
      if (denied(reason) || (reason as { status?: number }).status === 409) refresh();
      else setError(t('assistant.failedToDeleteConversation'));
    } finally {
      clearingRequest.current = undefined;
      setClearing(false);
    }
  };

  const send = async (text: string) => {
    if (!ready || readOnly || turn.current || clearingRequest.current || !text.trim()) return;
    const controller = new AbortController();
    const { signal } = controller;
    turn.current = controller;
    setError(null);
    setTyping(true);
    const question: ChatMessage = { id: uuid(), role: 'user', text, createdAt: new Date().toISOString() };
    const reply: ChatMessage = { id: uuid(), role: 'assistant', text: '' };
    const context = currentContext(page.context, text, models.model, page.selection);
    let answered = false;
    const append = (chunk: string) => {
      if (signal.aborted) return;
      answered = true;
      setHistory(previous => ({ ...previous, messages: previous.messages.map(item =>
        item.id === reply.id ? { ...item, text: item.text + chunk } : item) }));
    };
    try {
      let id = history.id;
      if (!id && !gateId) {
        const created = await createConversation(key, signal);
        signal.throwIfAborted();
        id = created.id;
        currentId.current = id;
        onConversation(id);
        forget(null);
      }
      setHistory(previous => ({ ...previous, id, messages: [...previous.messages, question, reply] }));
      setDraft('');
      setSelectedDiff('');
      if (gateId) {
        append(await askGate(gateId, {
          question: text, model: models.model || undefined, conversation_id: id ?? undefined,
          selected_diff: selectedDiff || undefined,
        }, signal));
        if (!id) refresh();
      } else {
        let failure: Error | undefined;
        const finished = await streamAssistantMessage(id!, context, signal, event => {
          if (event.type === 'message' && event.text) append(event.text);
          if (event.type === 'error') {
            failure = Object.assign(new Error([event.message || event.code, event.detail].filter(Boolean).join('\n')),
              { code: event.code });
          }
        });
        if (failure) throw failure;
        if (!finished) throw new Error(t('assistant.streamFailed'));
      }
      if (!signal.aborted) models.acceptModel();
    } catch (reason) {
      if (signal.aborted) return;
      const { message, code, status } = reason as { message?: string; code?: string; status?: number };
      if (gateId && !history.id && code?.startsWith('ACP_ASSISTANT_')) {
        // The first Gate question can create the personal session even when the answer fails.
        // Find its ID for Context and Clear without replaying the question.
        const current = await fetchGateChat(gateId, signal).catch(() => null);
        if (signal.aborted) return;
        if (current?.id) {
          currentId.current = current.id;
          onConversation(current.id);
          setHistory(current);
        }
      }
      setDraft(text);
      setSelectedDiff(selectedDiff);
      if (denied(reason)) { refresh(); return; }
      if (!answered) {
        setHistory(previous => ({ ...previous,
          messages: previous.messages.filter(row => row.id !== reply.id && row.id !== question.id) }));
      }
      if (code === 'ACP_ASSISTANT_SESSION_UNAVAILABLE') setError(t('assistant.restoreFailed'));
      else if (code === 'ACP_ASSISTANT_CHECKPOINT_FAILED') setError(t('assistant.uncertain'));
      else if (status === 413) setError(t('assistant.tooLarge'));
      else setError(message || t('assistant.requestFailed'));
    } finally {
      if (turn.current === controller) {
        turn.current = undefined;
        setTyping(false);
      }
    }
  };

  const stop = () => {
    if (!turn.current) return;
    turn.current.abort();
    turn.current = undefined;
    setTyping(false);
    refresh();
  };
  return {
    ...models, ...history, readOnly, ready, isTyping, loadingMore, error, clearing, draft, setDraft, selectedDiff, setSelectedDiff,
    send, clear, stop, refresh, loadMore,
  };
}

export type UseAssistantChat = ReturnType<typeof useAssistantChat>;
