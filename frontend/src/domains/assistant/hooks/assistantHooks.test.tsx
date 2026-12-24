// Слитный сьют: 7 исходных файлов (рецепт merge-suites v2 + канонический мок-харнесс).

import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { DRAFT_PREFIX, readDraft, removeDraft, threadKey, writeDraft } from './assistantThreadStore';
import { act, renderHook, waitFor, render } from '@testing-library/react';
import { fetchCurrentGateId, fetchPendingProposals, fetchProposals, createConversation, deleteConversation, fetchAssistantChatModelCatalog, fetchAssistantChatModels, fetchConversationMessages, listConversations, streamAssistantMessage, askGate, fetchGateChat, fetchGateChatModels, fetchRunGates } from '../api';
import type { ConversationCreated, ConversationSummary, RunGateSummary } from '../api';
import { detectGateContext, useAssistantMode } from './useAssistantMode';
import type { AssistantMode } from './useAssistantMode';
import type { MockInstance } from 'vitest';
import { streamAssistantEvents, unauthorizedError, type AssistantSseEvent } from '@shared/index';
import { getAssistantProposals, resetAssistantProposals, upsertAssistantProposal, type AssistantProposal, derivePageContext } from '../model';
import type { ChatMessage, DerivedPageContext } from '../model';
import { useAssistantProposalEvents } from './useAssistantProposalEvents';
import { useCallback, useState, useRef } from 'react';
import { useAssistantChat } from './useAssistantChat';
import { useAssistantThreads } from './useAssistantThreads';
import type { UseAssistantThreads } from './useAssistantThreads';
import type { ChatModelsResponse } from '@domains/runtime/gate';
import { subscribeGateAskSettled, useGateChat, notifyGateAskSettled } from './useGateChat';
import type { UseGateChat } from './useGateChat';
import { buildGateRows, isGateOpenForChat, useRunGateRows } from './useRunGateRows';
import type { UseRunGateRows } from './useRunGateRows';
import { setFlowDebugLiveState, setFlowDebugDraftState } from '../model/flowDebugLiveState';
import { resetChatModelsCache } from '../model/chatModelsCache';
import { prefetchChatModels } from './chatModelsPrefetch';

// Канонический мок-харнесс assistant-хуков (рецепт gate-домена): '../api' и
// '@shared/index' — importActual-spread (union-граф: один голодный мок '../api'
// с единственным fetchPendingProposals ломал бы остальные хуки), перегружаются
// только те функции, которые мокал хоть один исходник. Делегирования реалу по
// умолчанию нет: ни один исходник не звал настоящие реализации перегруженных
// функций — каждый описывает свою семантику через mockResolvedValue/mockImplementation.
vi.mock('../api', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../api')>()),
  fetchCurrentGateId: vi.fn(),
  fetchPendingProposals: vi.fn(),
  fetchProposals: vi.fn(),
  fetchRunGates: vi.fn(),
  listConversations: vi.fn(),
  createConversation: vi.fn(),
  deleteConversation: vi.fn(),
  fetchConversationMessages: vi.fn(),
  fetchAssistantChatModelCatalog: vi.fn(),
  fetchAssistantChatModels: vi.fn(),
  streamAssistantMessage: vi.fn(),
  askGate: vi.fn(),
  fetchGateChat: vi.fn(),
  fetchGateChatModels: vi.fn(),
}));

// '@shared/index': реальными остаются message/TESTIDS/…, перегружается только
// SSE-стрим (useAssistantProposalEvents).
vi.mock('@shared/index', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@shared/index')>();
  return { ...actual, streamAssistantEvents: vi.fn() };
});

// Дубль useRunPolling: захватывает fetcher (TDZ-безопасно через vi.hoisted),
// describe useAssistantMode сбрасывает и дёргает его вручную в tick().
const pollingMock = vi.hoisted(() => ({
  fetcher: null as null | ((signal: AbortSignal) => Promise<void>),
}));
vi.mock('@shared/lib/useRunPolling', () => ({
  useRunPolling: (fetcher: (signal: AbortSignal) => Promise<void>) => {
    pollingMock.fetcher = fetcher;
  },
}));

// Фиксированный location: useLocation читает только useAssistantMode (остальные
// исходники графа react-router-dom не импортируют — проверено grep'ом).
vi.mock('react-router-dom', () => ({
  useLocation: () => ({ pathname: '/run-console', search: '?runId=r-1' }),
}));

describe('assistantThreadStore.test', () => {
afterEach(() => {
  sessionStorage.clear();
});

describe('threadKey', () => {
  it('returns the bare conversationId for an existing chat', () => {
    expect(threadKey('chat', null, 'c1')).toBe('c1');
  });

  it('namespaces the empty panel by the window context', () => {
    expect(threadKey('chat', null, null, 'run:r1')).toBe('chat:none@run:r1');
  });

  it('falls back to a shared key without a context', () => {
    expect(threadKey('chat', null, null)).toBe('chat:none@global');
  });

  it('keeps the gate branch context-free', () => {
    expect(threadKey('gate', 'g1', null, 'run:r1')).toBe('gate:g1');
    expect(threadKey('gate', null, null)).toBe('gate:__none__');
  });
});

describe('empty-panel draft', () => {
  it('does not leak from one screen context into another', () => {
    writeDraft(threadKey('chat', null, null, 'run:r1'), 'question about run A');

    expect(readDraft(threadKey('chat', null, null, 'flow-editor:f-1'))).toBeNull();

    expect(readDraft(threadKey('chat', null, null, 'run:r1'))).toBe('question about run A');
    expect(sessionStorage.getItem(`${DRAFT_PREFIX}chat:none@run:r1`)).toBe('question about run A');
  });

  it('removeDraft evicts the namespaced key', () => {
    const key = threadKey('chat', null, null, 'run:r1');
    writeDraft(key, 'draft');
    removeDraft(key);
    expect(readDraft(key)).toBeNull();
  });
});
});

describe('useAssistantMode.test', () => {
describe('detectGateContext (pure)', () => {
  it('dedicated gate page with gateId -> forced gate mode, no run fetches', () => {
    expect(detectGateContext('/human-gate', '?runId=r&gateId=g')).toEqual({
      kind: 'gate-page',
      gateId: 'g',
      runId: 'r',
    });
  });

  it('dedicated gate page without gateId -> chat', () => {
    expect(detectGateContext('/gate-approval', '?runId=r')).toEqual({
      kind: 'gate-page',
      gateId: null,
      runId: 'r',
    });
  });

  it('run-console with runId -> gate tab (selector + gate rows, no forced gate mode)', () => {
    expect(detectGateContext('/run-console', '?runId=r')).toEqual({
      kind: 'gate-tab',
      gateId: null,
      runId: 'r',
    });
  });

  it('flow-debug with runId -> gate tab', () => {
    expect(detectGateContext('/flow-debug', '?runId=r')).toEqual({
      kind: 'gate-tab',
      gateId: null,
      runId: 'r',
    });
  });

  it('gate tab without runId -> plain chat', () => {
    expect(detectGateContext('/run-console', '')).toEqual({
      kind: 'chat',
      gateId: null,
      runId: null,
    });
  });

  it('unrelated route -> chat', () => {
    expect(detectGateContext('/overview', '')).toEqual({
      kind: 'chat',
      gateId: null,
      runId: null,
    });
  });
});

async function tick(): Promise<void> {
  await act(async () => {
    await pollingMock.fetcher?.(new AbortController().signal);
  });
}

describe('useAssistantMode gate-tab polling', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    pollingMock.fetcher = null;
  });

  it('requires a fresh Gate lookup when the sidebar reopens after a polling pause', async () => {
    vi.mocked(fetchCurrentGateId).mockResolvedValueOnce('first');
    const { result, rerender } = renderHook((visible: boolean) => useAssistantMode(null, visible), { initialProps: true });
    await tick();
    expect(result.current.resolving).toBe(false);
    rerender(false);
    rerender(true);
    expect(result.current.resolving).toBe(true);
    vi.mocked(fetchCurrentGateId).mockRejectedValueOnce(new Error('offline'));
    await tick();
    expect(result.current.resolving).toBe(true);
    vi.mocked(fetchCurrentGateId).mockResolvedValueOnce('second');
    await tick();
    expect(result.current).toMatchObject({ currentGateId: 'second', resolving: false });
  });

  it('a failed poll tick keeps the last gate; only a confirmed close clears it', async () => {
    vi.mocked(fetchCurrentGateId).mockResolvedValueOnce('g-1');
    const { result } = renderHook(() => useAssistantMode());
    await tick();
    expect(result.current.currentGateId).toBe('g-1');
    expect(result.current.resolving).toBe(false);

    vi.mocked(fetchCurrentGateId).mockRejectedValueOnce(new Error('500'));
    await tick();
    expect(result.current.currentGateId).toBe('g-1');

    vi.mocked(fetchCurrentGateId).mockResolvedValueOnce(null);
    await tick();
    expect(result.current.currentGateId).toBeNull();
  });
});
});

describe('useAssistantProposalEvents.test', () => {
// F16 reconcile: the (re)connect rehydrate treats the owner-wide PENDING list as
// authoritative — a record decided in another tab while the socket was down must
// disappear (its Accept/Decline would 409), while a frame racing the fetch and
// locally decided records must survive.





const streamMock = vi.mocked(streamAssistantEvents);
const fetchMock = vi.mocked(fetchPendingProposals);

let onEvent: ((event: AssistantSseEvent) => void) | undefined;

let seq = 0;

function proposal(id: string, status: AssistantProposal['status'] = 'PENDING'): AssistantProposal {
  seq += 1;
  return {
    id,
    conversationId: 'conv-1',
    type: 'flow_edit',
    title: `Edit ${id}`,
    description: null,
    payload: { flowId: 'flow-a', yaml: `yaml-${id}` },
    status,
    createdAt: `2026-01-01T00:00:${String(seq).padStart(2, '0')}Z`,
  };
}

beforeEach(() => {
  resetAssistantProposals();
  onEvent = undefined;
  // Never-resolving stream: the loop stays in its first iteration (no reconnect timer).
  streamMock.mockImplementation(({ onEvent: cb }) => {
    onEvent = cb;
    return new Promise<void>(() => undefined);
  });
});

describe('useAssistantProposalEvents (rehydrate reconcile)', () => {
  beforeEach(() => {
    fetchMock.mockReset();
    vi.mocked(fetchProposals).mockReset();
  });

  it('keeps proposals disconnected in chat-only mode', () => {
    streamMock.mockClear();

    renderHook(() => useAssistantProposalEvents(false));

    expect(streamMock).not.toHaveBeenCalled();
    expect(fetchMock).not.toHaveBeenCalled();
  });

  // A proposal missing from the PENDING list was decided elsewhere — typically in
  // another tab while this one was hidden and held no stream. Its decision frame is
  // gone, so the final status is looked up: the Flow Editor reverts a declined
  // preview only on that status, dropping the record would leave the edit applied.
  it('applies the decision made elsewhere instead of dropping the record', async () => {
    const stale = proposal('p-stale');
    upsertAssistantProposal(stale);
    upsertAssistantProposal(proposal('p-done', 'DECLINED'));
    fetchMock.mockResolvedValue([proposal('p-live')]);
    vi.mocked(fetchProposals).mockResolvedValue([{ ...stale, status: 'DECLINED' }]);

    renderHook(() => useAssistantProposalEvents());

    await waitFor(() => {
      const byId = Object.fromEntries(getAssistantProposals().map((p) => [p.id, p.status]));
      expect(byId).toEqual({ 'p-stale': 'DECLINED', 'p-done': 'DECLINED', 'p-live': 'PENDING' });
    });
  });

  it('treats a proposal whose conversation is gone as declined', async () => {
    upsertAssistantProposal(proposal('p-orphan'));
    fetchMock.mockResolvedValue([]);
    vi.mocked(fetchProposals).mockResolvedValue([]);

    renderHook(() => useAssistantProposalEvents());

    await waitFor(() => expect(getAssistantProposals().find((p) => p.id === 'p-orphan')?.status).toBe('DECLINED'));
  });

  it('looks the status up once per conversation', async () => {
    upsertAssistantProposal(proposal('p-1'));
    upsertAssistantProposal(proposal('p-2'));
    fetchMock.mockResolvedValue([]);
    vi.mocked(fetchProposals).mockResolvedValue([
      { ...proposal('p-1'), status: 'ACCEPTED' },
      { ...proposal('p-2'), status: 'DECLINED' },
    ]);

    renderHook(() => useAssistantProposalEvents());

    await waitFor(() => {
      const byId = Object.fromEntries(getAssistantProposals().map((p) => [p.id, p.status]));
      expect(byId).toEqual({ 'p-1': 'ACCEPTED', 'p-2': 'DECLINED' });
    });
    expect(fetchProposals).toHaveBeenCalledTimes(1);
  });

  it('leaves the record pending while its status cannot be looked up', async () => {
    upsertAssistantProposal(proposal('p-unreachable'));
    fetchMock.mockResolvedValue([]);
    vi.mocked(fetchProposals).mockRejectedValue(new Error('network'));

    renderHook(() => useAssistantProposalEvents());

    await waitFor(() => expect(fetchProposals).toHaveBeenCalledTimes(1));
    expect(getAssistantProposals().find((p) => p.id === 'p-unreachable')?.status).toBe('PENDING');
  });

  it('keeps a proposal frame arriving while the rehydrate fetch is in flight', async () => {
    let resolveFetch!: (items: AssistantProposal[]) => void;
    fetchMock.mockImplementation(
      () => new Promise((resolve) => {
        resolveFetch = resolve;
      }),
    );

    renderHook(() => useAssistantProposalEvents());
    await waitFor(() => expect(onEvent).toBeDefined());
    onEvent!({
      event: 'proposal',
      data: JSON.stringify({
        id: 'p-fresh',
        conversation_id: 'conv-1',
        type: 'flow_edit',
        title: 'Fresh edit',
        status: 'PENDING',
        payload: { flowId: 'flow-a', yaml: 'yaml-fresh' },
      }),
    });
    resolveFetch([]);

    await waitFor(() => {
      const fresh = getAssistantProposals().find((p) => p.id === 'p-fresh');
      expect(fresh?.status).toBe('PENDING');
    });
  });
});
// A browser allows six HTTP/1.1 connections per host, and the stream never ends on
// its own: a hidden tab must not hold one. The mock stream closes on abort like the
// real transport does.
describe('useAssistantProposalEvents (visible tab only)', () => {
  let hidden = false;
  let visibility: MockInstance<() => boolean>;
  const mounted: Array<() => void> = [];

  beforeEach(() => {
    hidden = false;
    streamMock.mockClear();
    fetchMock.mockClear();
    visibility = vi.spyOn(document, 'hidden', 'get').mockImplementation(() => hidden);
    streamMock.mockImplementation(({ signal }) => new Promise<void>((_resolve, reject) => {
      signal.addEventListener('abort', () => reject(new DOMException('Aborted', 'AbortError')));
    }));
  });

  afterEach(() => {
    mounted.splice(0).forEach((unmount) => unmount());
    visibility.mockRestore();
  });

  const mount = (): void => {
    mounted.push(renderHook(() => useAssistantProposalEvents()).unmount);
  };

  const setVisibility = (value: boolean): void => {
    act(() => {
      hidden = value;
      document.dispatchEvent(new Event('visibilitychange'));
    });
  };

  it('does not open the stream while the tab is hidden', async () => {
    hidden = true;

    mount();
    await act(() => Promise.resolve());

    expect(streamMock).not.toHaveBeenCalled();
    setVisibility(false);
    await waitFor(() => expect(streamMock).toHaveBeenCalledTimes(1));
  });

  it('closes the stream when the tab is hidden and reconnects with a fresh signal', async () => {
    mount();
    await waitFor(() => expect(streamMock).toHaveBeenCalledTimes(1));
    const first = streamMock.mock.calls[0]?.[0].signal;

    setVisibility(true);

    await waitFor(() => expect(first?.aborted).toBe(true));
    expect(streamMock).toHaveBeenCalledTimes(1);

    setVisibility(false);

    await waitFor(() => expect(streamMock).toHaveBeenCalledTimes(2));
    const second = streamMock.mock.calls[1]?.[0].signal;
    expect(second?.aborted).toBe(false);
    expect(second).not.toBe(first);
    // the pending list is authoritative: it is re-read on every (re)connect
    expect(fetchMock).toHaveBeenCalledTimes(2);
  });

  it('reconnects when the tab is shown again before the closed socket lets the loop out', async () => {
    let closeSocket!: (error: unknown) => void;
    streamMock.mockImplementation(() => new Promise<void>((_resolve, reject) => {
      closeSocket = reject;
    }));
    mount();
    await waitFor(() => expect(streamMock).toHaveBeenCalledTimes(1));

    setVisibility(true);
    setVisibility(false);
    expect(streamMock).toHaveBeenCalledTimes(1);

    await act(() => closeSocket(new DOMException('Aborted', 'AbortError')));
    await waitFor(() => expect(streamMock).toHaveBeenCalledTimes(2));
  });

  it('does not come back after a 401 when the tab is toggled', async () => {
    streamMock.mockRejectedValue(unauthorizedError('Unauthorized'));
    mount();
    await waitFor(() => expect(streamMock).toHaveBeenCalledTimes(1));

    setVisibility(true);
    setVisibility(false);
    await act(() => Promise.resolve());

    expect(streamMock).toHaveBeenCalledTimes(1);
  });
});
});

describe('useAssistantThreads.test', () => {
const conv = (id: string, contextKey: string | null = null): ConversationSummary => ({
  id,
  title: null,
  kind: 'ASSISTANT',
  context_key: contextKey,
  updated_at: '2026-08-16T00:00:00Z',
});

const createdRow = (id: string): ConversationCreated => ({
  id,
  title: null,
  kind: 'ASSISTANT',
  context_key: null,
  created_at: '2026-08-20T00:00:00Z',
  updated_at: '2026-08-20T00:00:00Z',
});

interface Deferred<T> {
  promise: Promise<T>;
  resolve: (value: T) => void;
  reject: (reason?: unknown) => void;
}

function deferred<T>(): Deferred<T> {
  let resolve!: (value: T) => void;
  let reject!: (reason?: unknown) => void;
  const promise = new Promise<T>((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

const abortError = () => Object.assign(new Error('Aborted'), { name: 'AbortError' });

// Lazy-create placeholder: resolves only when the test calls resolve().
function deferredCreate(): Deferred<ConversationCreated> {
  const lazy = deferred<ConversationCreated>();
  vi.mocked(createConversation).mockImplementationOnce(() => lazy.promise);
  return lazy;
}

// Create that can only end via abort (pins the abort-during-create branch).
function abortableCreate(): void {
  vi.mocked(createConversation).mockImplementationOnce(
    (_contextKey, signal) =>
      new Promise<ConversationCreated>((_resolve, reject) => {
        signal?.addEventListener('abort', () => reject(abortError()));
      }),
  );
}

// Hanging turn: finish() completes it, an abort rejects it like the real stream.
function hangingStream(): { finish: () => void } {
  const handle = { finish: () => {} };
  vi.mocked(streamAssistantMessage).mockImplementationOnce((_id, _ctx, signal, onEvent) =>
    new Promise<boolean>((resolve, reject) => {
      signal.addEventListener('abort', () => reject(abortError()));
      handle.finish = () => {
        onEvent({ type: 'message', text: 'answer' });
        onEvent({ type: 'done' });
        resolve(true);
      };
    }),
  );
  return handle;
}

interface Captured {
  hook: UseAssistantThreads;
  isTyping: boolean;
  messages: ChatMessage[];
  error: string | null;
  activeConversationId: string | null;
  rerender: (next: RenderOpts) => void;
}

interface RenderOpts {
  contextKey?: string | null;
  scope?: 'context' | 'all';
  pageCtx?: DerivedPageContext;
}

function renderThreads(opts: RenderOpts = {}): Captured {
  const { pageCtx = derivePageContext('/overview', '') } = opts;
  const out = {} as Captured;
  function Harness(props: RenderOpts): null {
    const { contextKey = null, scope = 'context' } = props;
    const [messages, setMessages] = useState<ChatMessage[]>([]);
    const [isTyping, setIsTyping] = useState(false);
    const [error, setError] = useState<string | null>(null);
    const [activeConversationId, setActiveConversationIdState] = useState<string | null>(null);
    const threadsRef = useRef<Map<string, ChatMessage[]>>(new Map());
    const abortRef = useRef<AbortController | null>(null);
    const activeThreadKeyRef = useRef<string>('');
    // Фасад синхронизирует ref при смене выбора (гонка ленивого создания) — зеркалим.
    // Стабильная identity обязательна: список-эффект зависит от сеттера.
    const setActiveConversationId = useCallback((id: string | null) => {
      activeThreadKeyRef.current = id ?? '';
      setActiveConversationIdState(id);
    }, []);
    const hook = useAssistantThreads({
      mode: 'chat',
      resolving: false,
      isTyping,
      pageCtx,
      contextKey,
      scope,
      listEnabled: true,
      activeConversationId,
      setActiveConversationId,
      setDraft: () => {},
      threadsRef,
      abortRef,
      activeThreadKeyRef,
      setMessages,
      setIsTyping,
      setError,
    });
    Object.assign(out, { hook, isTyping, messages, error, activeConversationId });
    return null;
  }
  const view = render(<Harness {...opts} pageCtx={pageCtx} />);
  out.rerender = (next: RenderOpts) => view.rerender(<Harness {...{ ...opts, ...next }} pageCtx={pageCtx} />);
  return out;
}

// First page: newest N with a next cursor into the past; cursor pages go older.
function mockMessagePages(): void {
  vi.mocked(fetchConversationMessages).mockImplementation(async (_id, opts) =>
    opts?.cursor
      ? { items: [{ id: 'm0', role: 'user', text: 'older' }], nextCursor: null }
      : { items: [{ id: 'm1', role: 'user', text: 'history' }], nextCursor: 'cur-1' },
  );
}

// Two-phase act mirrors real stream latency: a same-tick mock collapses
// isTyping true→false into one render and skips the post-turn models refetch.
async function sendTurn(out: Captured, text: string): Promise<void> {
  let done: Promise<void> = Promise.resolve();
  act(() => {
    done = out.hook.send(text);
  });
  await act(async () => {
    await done;
  });
}

beforeEach(() => {
  vi.clearAllMocks();
  vi.mocked(listConversations).mockResolvedValue({ items: [conv('c1'), conv('c2')], nextCursor: null });
  vi.mocked(createConversation).mockResolvedValue({
    id: 'c-new',
    title: null,
    kind: 'ASSISTANT',
    context_key: null,
    created_at: '2026-08-20T00:00:00Z',
    updated_at: '2026-08-20T00:00:00Z',
  });
  vi.mocked(deleteConversation).mockResolvedValue(undefined);
  mockMessagePages();
  // Межтестовое модульное состояние кэша каталога изолируется; дефолт каталога
  // совпадает с per-conversation списком (один агент -> одинаковые списки).
  resetChatModelsCache();
  vi.mocked(fetchAssistantChatModelCatalog).mockResolvedValue({
    available_models: [{ model_id: 'qwen-max' }, { model_id: 'qwen-plus' }],
    current_model_id: 'qwen-max',
  });
  vi.mocked(fetchAssistantChatModels).mockResolvedValue({
    available_models: [{ model_id: 'qwen-max' }, { model_id: 'qwen-plus' }],
    current_model_id: 'qwen-max',
  });
  vi.mocked(streamAssistantMessage).mockImplementation(async (_id, _ctx, _signal, onEvent) => {
    onEvent({ type: 'message', text: 'answer' });
    onEvent({ type: 'done' });
    return true;
  });
});

describe('useAssistantThreads scope/context list contract', () => {
  it("scope 'context' filters the list by contextKey and auto-selects the first row", async () => {
    const out = renderThreads({ contextKey: 'run:r-1' });
    await waitFor(() => expect(out.hook.conversationsLoading).toBe(false));
    expect(vi.mocked(listConversations)).toHaveBeenCalledWith(
      expect.objectContaining({ contextKey: 'run:r-1' }),
    );
    expect(out.activeConversationId).toBe('c1');
    expect(vi.mocked(createConversation)).not.toHaveBeenCalled();
  });

  it("scope 'context' with a null key lists without a filter (common chats)", async () => {
    renderThreads({ contextKey: null });
    await waitFor(() => expect(vi.mocked(listConversations)).toHaveBeenCalled());
    expect(vi.mocked(listConversations).mock.calls[0]?.[0]).not.toHaveProperty('contextKey');
  });

  it("scope 'all' drops the filter and keeps the current selection", async () => {
    const out = renderThreads({ contextKey: 'run:r-1', scope: 'all' });
    await waitFor(() => expect(out.hook.conversationsLoading).toBe(false));
    expect(vi.mocked(listConversations).mock.calls[0]?.[0]).not.toHaveProperty('contextKey');
    // No auto-select: the panel stays on an empty selection until the user picks.
    expect(out.activeConversationId).toBeNull();
  });

  it('empty context = no create-on-empty; send lazily creates and streams into the fresh chat', async () => {
    vi.mocked(listConversations).mockResolvedValue({ items: [], nextCursor: null });
    const out = renderThreads({ contextKey: 'run:r-1' });
    await waitFor(() => expect(out.hook.conversationsLoading).toBe(false));
    expect(vi.mocked(createConversation)).not.toHaveBeenCalled();
    expect(out.activeConversationId).toBeNull();

    await sendTurn(out, 'hello');
    expect(vi.mocked(createConversation)).toHaveBeenCalledWith('run:r-1', expect.any(AbortSignal));
    expect(vi.mocked(streamAssistantMessage).mock.calls[0]?.[0]).toBe('c-new');
    // The optimistic user message is added exactly once.
    expect(out.messages.map((m) => m.text)).toEqual(['hello', 'answer']);
  });

  it('loadMoreConversations keeps the context filter in scope context', async () => {
    vi.mocked(listConversations).mockResolvedValue({ items: [conv('c1')], nextCursor: 'cur-1' });
    const out = renderThreads({ contextKey: 'run:r-1' });
    await waitFor(() => expect(out.hook.hasMoreConversations).toBe(true));
    await act(async () => {
      out.hook.loadMoreConversations();
    });
    expect(vi.mocked(listConversations)).toHaveBeenLastCalledWith(
      expect.objectContaining({ cursor: 'cur-1', contextKey: 'run:r-1' }),
    );
  });

  it('clear() deletes and picks the first remaining conversation without auto-create', async () => {
    const out = renderThreads({ contextKey: 'run:r-1' });
    await waitFor(() => expect(out.activeConversationId).toBe('c1'));
    vi.mocked(createConversation).mockClear();
    let done: Promise<boolean> = Promise.resolve(false);
    await act(async () => {
      done = out.hook.clear();
      await done;
    });
    expect(vi.mocked(deleteConversation)).toHaveBeenCalledWith('c1', expect.any(AbortSignal));
    expect(out.activeConversationId).toBe('c2');
    expect(vi.mocked(createConversation)).not.toHaveBeenCalled();
  });

  it('a delayed deletion preserves the new list and user selection', async () => {
    const deletion = deferred<void>();
    vi.mocked(deleteConversation).mockReturnValueOnce(deletion.promise);
    const out = renderThreads({ contextKey: 'run:r-1' });
    await waitFor(() => expect(out.activeConversationId).toBe('c1'));
    let done!: Promise<boolean>;
    act(() => { done = out.hook.clear(); });
    vi.mocked(listConversations).mockResolvedValueOnce({ items: [conv('c1'), conv('c3')], nextCursor: null });
    out.rerender({ contextKey: 'run:r-1', scope: 'all' });
    await waitFor(() => expect(out.hook.conversations[1]?.id).toBe('c3'));
    act(() => out.hook.selectConversation('c3'));
    await act(async () => { deletion.resolve(); await done; });
    expect(out.activeConversationId).toBe('c3');
    expect(out.hook.conversations.map(c => c.id)).toEqual(['c3']);
  });

  it('clear() on the last conversation leaves an empty selection (live input panel)', async () => {
    vi.mocked(listConversations).mockResolvedValue({ items: [conv('c1')], nextCursor: null });
    const out = renderThreads({ contextKey: 'run:r-1' });
    await waitFor(() => expect(out.activeConversationId).toBe('c1'));
    await act(async () => {
      await out.hook.clear();
    });
    expect(out.activeConversationId).toBeNull();
    expect(out.messages).toEqual([]);
    expect(vi.mocked(createConversation)).not.toHaveBeenCalled();
  });
});

describe('useAssistantThreads send() contract', () => {
  it('sends debug selection and current unsaved YAML on every turn', async () => {
    const pageCtx = derivePageContext('/flow-debug', '?flowId=flow&runId=run-1');
    setFlowDebugLiveState({ flowId: 'flow', flowCanonicalName: 'flow@1.2', runId: 'run-1',
      selectedNodeId: 'ai', selectedNodeExecutionId: 'attempt-1', draftDirty: true, tab: 'edit' });
    setFlowDebugDraftState({ canonicalName: 'flow@1.2', yaml: 'instruction: first edit' });
    try {
      const out = renderThreads({ pageCtx, contextKey: 'run:run-1' });
      // Каталог делает modelsReady мгновенным — ждём окончания гидрации истории
      // (send блокируется isTyping во время загрузки сообщений).
      await waitFor(() => expect(out.messages).toHaveLength(1));
      await sendTurn(out, 'explain');
      expect(vi.mocked(streamAssistantMessage).mock.lastCall?.[1].changes[0]).toMatchObject({
        selectedNodeExecutionId: 'attempt-1', currentYaml: 'instruction: first edit', draftDirty: true,
      });
      setFlowDebugDraftState({ canonicalName: 'flow@1.2', yaml: 'instruction: second edit' });
      await sendTurn(out, 'now?');
      expect(vi.mocked(streamAssistantMessage).mock.lastCall?.[1].changes[0]?.currentYaml).toBe('instruction: second edit');
    } finally {
      setFlowDebugLiveState(null);
      setFlowDebugDraftState(null);
    }
  });

  it('consumes the model pick after a completed turn, adopting the session model', async () => {
    const out = renderThreads();
    await waitFor(() => {
      expect(out.messages).toHaveLength(1);
      expect(out.isTyping).toBe(false);
      expect(out.hook.modelsReady).toBe(true);
      expect(out.hook.model).toBe('qwen-max');
    });
    act(() => out.hook.setModel('qwen-plus'));
    await sendTurn(out, 'hello');
    expect(vi.mocked(streamAssistantMessage).mock.calls[0]?.[1].model).toBe('qwen-plus');
    await waitFor(() => expect(out.hook.model).toBe('qwen-max'));
  });

  it('keeps the model pick when the turn fails before reaching the agent', async () => {
    const out = renderThreads();
    await waitFor(() => expect(out.hook.modelsReady).toBe(true));
    act(() => out.hook.setModel('qwen-plus'));
    vi.mocked(streamAssistantMessage).mockImplementation(async (_id, _ctx, _signal, onEvent) => {
      onEvent({ type: 'error', code: 'ACP_ASSISTANT_BUSY' });
      return true;
    });
    await sendTurn(out, 'hello');
    expect(out.error).toContain('ACP_ASSISTANT_BUSY');
    await waitFor(() => expect(out.hook.model).toBe('qwen-plus'));
    await sendTurn(out, 'again');
    expect(vi.mocked(streamAssistantMessage).mock.lastCall?.[1].model).toBe('qwen-plus');
  });

  it.each([null, 'run:r-1'])('enables a confirmed new chat after a transient list failure in %s', async contextKey => {
    vi.mocked(listConversations).mockRejectedValueOnce({ status: 503 });
    const out = renderThreads({ contextKey });
    await waitFor(() => expect(out.error).toBeTruthy());
    expect(out.hook.ready).toBe(false);
    await act(async () => out.hook.newChat());
    expect(out.hook.ready).toBe(true);
    await sendTurn(out, 'hello');
    expect(vi.mocked(streamAssistantMessage).mock.calls[0]?.[0]).toBe('c-new');
  });

  it('evicts a denied history and prevents a late stream from restoring it', async () => {
    const out = renderThreads();
    await waitFor(() => expect(out.hook.hasMoreMessages).toBe(true));
    const stream = deferred<boolean>();
    vi.mocked(streamAssistantMessage).mockReturnValueOnce(stream.promise);
    act(() => { void out.hook.send('hello'); });
    vi.mocked(fetchConversationMessages).mockRejectedValueOnce({ status: 403 });
    await act(async () => out.hook.loadMoreMessages());
    expect(out.error).toBeTruthy();
    expect(out.hook.ready).toBe(false);
    expect(out.hook.hasMoreMessages).toBe(false);
    const [, , signal, onEvent] = vi.mocked(streamAssistantMessage).mock.calls[0]!;
    expect(signal.aborted).toBe(true);
    await act(async () => {
      onEvent({ type: 'message', text: 'late' });
      stream.resolve(false);
    });
    expect(out.messages).toEqual([]);
  });

  it('keeps the active thread on background denial and retains its cursor on 503', async () => {
    const out = renderThreads();
    await waitFor(() => expect(out.hook.hasMoreMessages).toBe(true));
    const page = deferred<{ items: ChatMessage[]; nextCursor: string }>();
    vi.mocked(fetchConversationMessages).mockReturnValueOnce(page.promise);
    act(() => out.hook.loadMoreMessages());
    await act(async () => out.hook.selectConversation('c2'));
    await act(async () => page.reject({ status: 403 }));
    expect(out.error).toBeFalsy();
    expect(out.messages).toHaveLength(1);
    vi.mocked(fetchConversationMessages).mockRejectedValueOnce({ status: 503 });
    await act(async () => out.hook.loadMoreMessages());
    expect(out.hook.hasMoreMessages).toBe(true);
    expect(out.hook.ready).toBe(true);
    await act(async () => out.hook.loadMoreMessages());
    expect(out.messages).toHaveLength(2);
    vi.mocked(fetchConversationMessages).mockRejectedValueOnce({ status: 403 });
    await act(async () => out.hook.selectConversation('c1'));
    expect(out.hook.ready).toBe(false);
    expect(out.messages).toEqual([]);
  });

  it('does not restore an evicted history from an in-flight older page', async () => {
    const out = renderThreads();
    await waitFor(() => expect(out.hook.hasMoreMessages).toBe(true));
    const page = deferred<{ items: ChatMessage[]; nextCursor: string }>();
    vi.mocked(fetchConversationMessages).mockReturnValueOnce(page.promise);
    act(() => out.hook.loadMoreMessages());
    vi.mocked(streamAssistantMessage).mockRejectedValueOnce({ status: 403 });
    await sendTurn(out, 'hello');
    await act(async () => page.resolve({ items: [{ id: 'm0', role: 'user', text: 'older' }], nextCursor: 'another' }));
    expect(out.messages).toEqual([]);
    expect(out.hook.hasMoreMessages).toBe(false);
    expect(out.hook.ready).toBe(false);
  });

  it('keeps the backward cursor across a sent turn so older history stays loadable', async () => {
    const out = renderThreads();
    await waitFor(() => expect(out.hook.hasMoreMessages).toBe(true));
    await sendTurn(out, 'hello');
    expect(out.hook.hasMoreMessages).toBe(true);
    await act(async () => {
      out.hook.loadMoreMessages();
    });
    await waitFor(() =>
      expect(vi.mocked(fetchConversationMessages)).toHaveBeenLastCalledWith('c1', {
        cursor: 'cur-1',
        signal: expect.any(AbortSignal),
      }),
    );
    expect(
      out.messages.map((m) => m.text),
    ).toEqual(['older', 'history', 'hello', 'answer']);
  });

  it('flags a truncated stream and drops the empty placeholder', async () => {
    const out = renderThreads();
    await waitFor(() => expect(out.messages).toHaveLength(1));
    vi.mocked(streamAssistantMessage).mockResolvedValue(false);
    await sendTurn(out, 'hello');
    expect(out.error).toBe('stream failed');
    expect(out.messages.map((m) => m.role)).toEqual(['user', 'user']);
  });
});

describe('useAssistantThreads model options', () => {
  it('keeps the shared catalog options when the conversation switch refetch fails', async () => {
    const out = renderThreads();
    await waitFor(() => expect(out.hook.modelOptions).toHaveLength(2));
    vi.mocked(fetchAssistantChatModels).mockRejectedValue(new Error('boom'));
    act(() => out.hook.selectConversation('c2'));
    await waitFor(() => expect(out.hook.modelsReady).toBe(true));
    // Провал per-conversation рефетча больше не гасит селектор: остаётся последний
    // известный общий список агента (каталог), а не пустота.
    expect(out.hook.modelOptions.map((o) => o.model_id)).toEqual(['qwen-max', 'qwen-plus']);
  });
});

describe('useAssistantThreads model catalog (chat open)', () => {
  it('seeds the selector from the shared catalog before any conversation exists', async () => {
    vi.mocked(listConversations).mockResolvedValue({ items: [], nextCursor: null });
    // Прогрев кэша — как это делает AssistantOverlay при загрузке приложения.
    await prefetchChatModels();
    const out = renderThreads({ contextKey: 'run:r-1' });
    await waitFor(() => expect(out.hook.conversationsLoading).toBe(false));
    // Селектор готов сразу: без выбранной беседы и без спавна её ACP-сессии.
    expect(out.hook.modelsReady).toBe(true);
    expect(out.hook.modelOptions.map((o) => o.model_id)).toEqual(['qwen-max', 'qwen-plus']);
    expect(out.hook.model).toBe('qwen-max');
  });

  it('carries a pre-create model pick into the lazily created conversation', async () => {
    vi.mocked(listConversations).mockResolvedValue({ items: [], nextCursor: null });
    await prefetchChatModels();
    const out = renderThreads({ contextKey: 'run:r-1' });
    await waitFor(() => expect(out.hook.conversationsLoading).toBe(false));
    act(() => out.hook.setModel('qwen-plus'));
    await sendTurn(out, 'hello');
    expect(vi.mocked(streamAssistantMessage).mock.calls[0]?.[1].model).toBe('qwen-plus');
    // Pick потреблён ходом: post-turn refetch принимает authoritative модель сессии.
    await waitFor(() => expect(out.hook.model).toBe('qwen-max'));
  });

  it('adopts a pre-create pick when newChat creates the conversation', async () => {
    vi.mocked(listConversations).mockResolvedValue({ items: [], nextCursor: null });
    await prefetchChatModels();
    const out = renderThreads({ contextKey: 'run:r-1' });
    await waitFor(() => expect(out.hook.conversationsLoading).toBe(false));
    act(() => out.hook.setModel('qwen-plus'));
    await act(async () => {
      await out.hook.newChat();
    });
    expect(out.activeConversationId).toBe('c-new');
    await sendTurn(out, 'hello');
    expect(vi.mocked(streamAssistantMessage).mock.calls[0]?.[1].model).toBe('qwen-plus');
  });
});

describe('useAssistantThreads lazy-create races', () => {
  it('ignores a second send while the lazy create is in flight (one chat, one turn)', async () => {
    vi.mocked(listConversations).mockResolvedValue({ items: [], nextCursor: null });
    const lazy = deferredCreate();
    const out = renderThreads({ contextKey: 'run:r-1' });
    await waitFor(() => expect(out.hook.conversationsLoading).toBe(false));
    let first: Promise<void> = Promise.resolve();
    let second: Promise<void> = Promise.resolve();
    // Same tick: the isTyping re-render has not landed yet — only the in-flight
    // ref can block the second Enter.
    act(() => {
      first = out.hook.send('one');
      second = out.hook.send('two');
    });
    lazy.resolve(createdRow('c-lazy'));
    await act(async () => {
      await first;
      await second;
    });
    expect(vi.mocked(createConversation)).toHaveBeenCalledTimes(1);
    expect(vi.mocked(streamAssistantMessage)).toHaveBeenCalledTimes(1);
    expect(vi.mocked(streamAssistantMessage).mock.calls[0]?.[0]).toBe('c-lazy');
    expect(out.messages.map((m) => m.text)).toEqual(['one', 'answer']);
  });

  it('create failure surfaces the server message and never starts the stream', async () => {
    vi.mocked(listConversations).mockResolvedValue({ items: [], nextCursor: null });
    vi.mocked(createConversation).mockRejectedValueOnce(
      new Error('CONVERSATION_LIMIT_REACHED: Conversation limit reached (20) — delete an existing conversation first'),
    );
    const out = renderThreads({ contextKey: 'run:r-1' });
    await waitFor(() => expect(out.hook.conversationsLoading).toBe(false));
    await sendTurn(out, 'hello');
    expect(out.error).toContain('Conversation limit reached');
    expect(vi.mocked(streamAssistantMessage)).not.toHaveBeenCalled();
    expect(out.isTyping).toBe(false);
  });

  it('newChat failure surfaces the server message too', async () => {
    vi.mocked(createConversation).mockRejectedValueOnce(
      new Error('CONVERSATION_LIMIT_REACHED: Conversation limit reached (20)'),
    );
    const out = renderThreads({ contextKey: 'run:r-1' });
    await waitFor(() => expect(out.activeConversationId).toBe('c1'));
    await act(async () => {
      await out.hook.newChat();
    });
    expect(out.error).toContain('Conversation limit reached');
  });

  it('a lazy create resolving after a context switch is discarded (no foreign row, no hijack)', async () => {
    vi.mocked(listConversations).mockResolvedValue({ items: [], nextCursor: null });
    const lazy = deferredCreate();
    const out = renderThreads({ contextKey: 'run:r-1' });
    await waitFor(() => expect(out.hook.conversationsLoading).toBe(false));
    let sent: Promise<void> = Promise.resolve();
    act(() => {
      sent = out.hook.send('hello');
    });
    vi.mocked(listConversations).mockResolvedValue({ items: [conv('b1', 'run:r-2')], nextCursor: null });
    act(() => out.rerender({ contextKey: 'run:r-2' }));
    await waitFor(() => expect(out.activeConversationId).toBe('b1'));
    await act(async () => {
      lazy.resolve(createdRow('c-lazy'));
      await sent;
    });
    expect(out.hook.conversations.map((c) => c.id)).toEqual(['b1']);
    expect(out.activeConversationId).toBe('b1');
    expect(vi.mocked(streamAssistantMessage)).not.toHaveBeenCalled();
    expect(out.isTyping).toBe(false);
  });

  it('newChat during a lazy create aborts it and owns the selection', async () => {
    vi.mocked(listConversations).mockResolvedValue({ items: [], nextCursor: null });
    abortableCreate();
    const out = renderThreads({ contextKey: 'run:r-1' });
    await waitFor(() => expect(out.hook.conversationsLoading).toBe(false));
    let sent: Promise<void> = Promise.resolve();
    act(() => {
      sent = out.hook.send('hello');
    });
    await act(async () => {
      await out.hook.newChat();
    });
    await act(async () => {
      await sent;
    });
    expect(out.activeConversationId).toBe('c-new');
    expect(out.hook.conversations.map((c) => c.id)).toEqual(['c-new']);
    expect(vi.mocked(streamAssistantMessage)).not.toHaveBeenCalled();
    expect(out.error).toBeNull();
  });
});

describe('useAssistantThreads navigation under a live turn', () => {
  it('keeps the stream controller alive across a context switch and clears typing when the turn ends', async () => {
    const out = renderThreads({ contextKey: 'run:r-1' });
    await waitFor(() => expect(out.activeConversationId).toBe('c1'));
    await waitFor(() => expect(out.isTyping).toBe(false));
    const turn = hangingStream();
    let sent: Promise<void> = Promise.resolve();
    act(() => {
      sent = out.hook.send('hello');
    });
    const signal = vi.mocked(streamAssistantMessage).mock.calls[0]?.[2];
    expect(signal?.aborted).toBe(false);
    vi.mocked(listConversations).mockResolvedValue({ items: [conv('b1', 'run:r-2')], nextCursor: null });
    act(() => out.rerender({ contextKey: 'run:r-2' }));
    await waitFor(() => expect(out.activeConversationId).toBe('b1'));
    expect(vi.mocked(listConversations)).toHaveBeenLastCalledWith(
      expect.objectContaining({ contextKey: 'run:r-2' }),
    );
    expect(signal?.aborted).toBe(false);
    expect(out.isTyping).toBe(true);
    // Same for a context with no chats yet (selection resets to the empty panel).
    vi.mocked(listConversations).mockResolvedValue({ items: [], nextCursor: null });
    act(() => out.rerender({ contextKey: 'run:r-3' }));
    await waitFor(() => expect(out.activeConversationId).toBeNull());
    expect(signal?.aborted).toBe(false);
    expect(out.isTyping).toBe(true);
    await act(async () => {
      turn.finish();
      await sent;
    });
    expect(signal?.aborted).toBe(false);
    await waitFor(() => expect(out.isTyping).toBe(false));
  });

  it('the lazy create selecting the fresh thread does not abort its own stream', async () => {
    vi.mocked(listConversations).mockResolvedValue({ items: [], nextCursor: null });
    const lazy = deferredCreate();
    const out = renderThreads({ contextKey: 'run:r-1' });
    await waitFor(() => expect(out.hook.conversationsLoading).toBe(false));
    const turn = hangingStream();
    let sent: Promise<void> = Promise.resolve();
    act(() => {
      sent = out.hook.send('hello');
    });
    await act(async () => {
      lazy.resolve(createdRow('c-lazy'));
    });
    expect(out.activeConversationId).toBe('c-lazy');
    const signal = vi.mocked(streamAssistantMessage).mock.calls[0]?.[2];
    expect(signal?.aborted).toBe(false);
    expect(out.isTyping).toBe(true);
    await act(async () => {
      turn.finish();
      await sent;
    });
    expect(out.messages.map((m) => m.text)).toEqual(['hello', 'answer']);
    await waitFor(() => expect(out.isTyping).toBe(false));
  });

  it('manually selecting another thread under a live stream aborts it', async () => {
    const out = renderThreads({ contextKey: 'run:r-1' });
    await waitFor(() => expect(out.activeConversationId).toBe('c1'));
    await waitFor(() => expect(out.isTyping).toBe(false));
    hangingStream();
    let sent: Promise<void> = Promise.resolve();
    act(() => {
      sent = out.hook.send('hello');
    });
    const signal = vi.mocked(streamAssistantMessage).mock.calls[0]?.[2];
    expect(signal?.aborted).toBe(false);
    act(() => out.hook.selectConversation('c2'));
    await act(async () => {
      await sent;
    });
    expect(signal?.aborted).toBe(true);
    expect(out.isTyping).toBe(false);
  });
});

describe('useAssistantThreads load-more races', () => {
  it('discards a Load-more page from the previous context after a context switch', async () => {
    vi.mocked(listConversations).mockImplementation(async (opts) =>
      opts?.contextKey === 'run:r-2'
        ? { items: [conv('b1', 'run:r-2')], nextCursor: 'cur-b1' }
        : { items: [conv('a1', 'run:r-1')], nextCursor: 'cur-a1' },
    );
    const out = renderThreads({ contextKey: 'run:r-1' });
    await waitFor(() => expect(out.hook.hasMoreConversations).toBe(true));
    const older = deferred<{ items: ConversationSummary[]; nextCursor: string | null }>();
    vi.mocked(listConversations).mockImplementationOnce(async () => older.promise);
    act(() => {
      out.hook.loadMoreConversations();
    });
    act(() => out.rerender({ contextKey: 'run:r-2' }));
    await waitFor(() => expect(out.activeConversationId).toBe('b1'));
    await act(async () => {
      older.resolve({ items: [conv('a2', 'run:r-1')], nextCursor: null });
    });
    expect(out.hook.conversations.map((c) => c.id)).toEqual(['b1']);
    expect(out.hook.hasMoreConversations).toBe(true);
    expect(out.hook.loadingMoreConversations).toBe(false);
    await act(async () => {
      out.hook.loadMoreConversations();
    });
    expect(vi.mocked(listConversations)).toHaveBeenLastCalledWith(
      expect.objectContaining({ contextKey: 'run:r-2', cursor: 'cur-b1' }),
    );
  });
});
});

describe('useGateChat.test', () => {
interface Props {
  mode: AssistantMode;
  gateId: string | null;
}

interface Captured {
  hook: UseGateChat;
}

// Прокидывает пропсы в хук и позволяет менять их поверх рендера.
function renderGateChat(initial: Props): { current: Props; out: Captured; rerender: () => void } {
  const current: Props = { ...initial };
  const out = {} as Captured;
  function Harness(props: Props): null {
    Object.assign(current, props);
    const [, setMessages] = useState<ChatMessage[]>([]);
    const [, setIsTypingState] = useState(false);
    const [, setErrorState] = useState<string | null>(null);
    const threadsRef = useRef<Map<string, ChatMessage[]>>(new Map());
    const activeThreadKeyRef = useRef<string>('');
    const setIsTyping = useCallback((v: boolean) => setIsTypingState(v), []);
    const setError = useCallback((e: string | null) => setErrorState(e), []);
    const hook = useGateChat({
      mode: props.mode,
      gateId: props.gateId,
      runId: 'r-1',
      resolving: false,
      isTyping: false,
      threadsRef,
      setDraft: () => {},
      activeThreadKeyRef,
      setMessages,
      setIsTyping,
      setError,
    });
    Object.assign(out, { hook });
    return null;
  }
  const { rerender } = render(<Harness {...initial} />);
  return { current, out, rerender: () => rerender(<Harness {...(current as Props)} />) };
}

const models = (over: Partial<ChatModelsResponse> = {}): ChatModelsResponse => ({
  available_models: [],
  available_sessions: [],
  current_model_id: '',
  current_session_id: '',
  ...over,
});

beforeEach(() => {
  vi.clearAllMocks();
  vi.mocked(fetchGateChat).mockResolvedValue([]);
  vi.mocked(fetchGateChatModels).mockResolvedValue(models());
});

describe('useGateChat', () => {
  it('switching gate rows resets model/session to the new gate session defaults', async () => {
    vi.mocked(fetchGateChatModels)
      .mockResolvedValueOnce(models({ current_model_id: 'm1', current_session_id: 's1' }))
      .mockResolvedValueOnce(models({ current_model_id: 'm2', current_session_id: 's2' }));
    const h = renderGateChat({ mode: 'gate', gateId: 'g-1' });
    await act(async () => {});
    expect(h.out.hook.model).toBe('m1');

    act(() => {
      h.out.hook.setModel('m-user');
    });
    expect(h.out.hook.model).toBe('m-user');

    act(() => {
      Object.assign(h.current, { gateId: 'g-2' });
      h.rerender();
    });
    await act(async () => {});
    expect(h.out.hook.model).toBe('m2');
    expect(h.out.hook.session).toBe('s2');
  });

  it('sends an attempt only when explicitly selected and clears back to the dedicated Gate conversation', async () => {
    vi.mocked(fetchGateChatModels).mockResolvedValueOnce(models({
      dedicated_session: true,
      available_sessions: [{ session_id: 'attempt-1' }],
    }));
    vi.mocked(askGate).mockResolvedValue('answer');
    const h = renderGateChat({ mode: 'gate', gateId: 'g-1' });
    await act(async () => {});
    expect(h.out.hook.dedicatedSession).toBe(true);
    expect(h.out.hook.session).toBe('');

    await act(async () => { await h.out.hook.send('default'); });
    act(() => h.out.hook.setSession('attempt-1'));
    await act(async () => { await h.out.hook.send('explicit'); });
    act(() => h.out.hook.setSession(''));
    await act(async () => { await h.out.hook.send('dedicated again'); });

    expect(vi.mocked(askGate).mock.calls.map(([, request]) => request.sessionId))
      .toEqual([undefined, 'attempt-1', undefined]);
  });

  it('notifies subscribers when a gate ask settles (success or failure)', async () => {
    vi.mocked(askGate)
      .mockResolvedValueOnce('answer')
      .mockRejectedValueOnce(new Error('boom'))
      .mockResolvedValueOnce('answer');
    const settled = vi.fn();
    const unsubscribe = subscribeGateAskSettled(settled);
    const h = renderGateChat({ mode: 'gate', gateId: 'g-1' });
    await act(async () => {});

    await act(async () => {
      await h.out.hook.send('question');
    });
    expect(settled).toHaveBeenCalledTimes(1);

    await act(async () => {
      await h.out.hook.send('question 2');
    });
    expect(settled).toHaveBeenCalledTimes(2);

    unsubscribe();
    await act(async () => {
      await h.out.hook.send('question 3');
    });
    expect(settled).toHaveBeenCalledTimes(2);
  });
});
});

// Исходный дубль-файл: useRunGateRows.test.ts держал чистые функции (buildGateRows/
// isGateOpenForChat), useRunGateRows.test.tsx — сам хук; оба сьюта слиты сюда целиком.
describe('useRunGateRows.pure.test', () => {
const gate = (over: Partial<RunGateSummary>): RunGateSummary => ({
  gate_id: 'g-1',
  node_id: 'review-change',
  gate_kind: 'human_approval',
  status: 'awaiting_assignee_decision',
  chat_conversation_id: null,
  chat_title: null,
  ...over,
});

describe('buildGateRows (pure)', () => {
  it('lists gates with a live conversation plus the current gate as a virtual row', () => {
    const rows = buildGateRows(
      [
        gate({ gate_id: 'g-closed-no-chat', status: 'approved' }),
        gate({ gate_id: 'g-closed-chat', status: 'approved', chat_conversation_id: 'c-1', chat_title: 'Review snapshot changes.' }),
        gate({ gate_id: 'g-live', status: 'awaiting_assignee_decision' }),
      ],
      'g-live',
    );
    expect(rows.map((r) => r.gateId)).toEqual(['g-closed-chat', 'g-live']);
    expect(rows[0]).toMatchObject({ label: 'Review snapshot changes.', conversationId: 'c-1', status: 'approved' });
    expect(rows[1]).toMatchObject({ label: 'review-change', conversationId: null });
  });

  it('virtual row falls back to node_id when there is no chat_title', () => {
    const rows = buildGateRows([gate({ gate_id: 'g-live', chat_title: null })], 'g-live');
    expect(rows[0]?.label).toBe('review-change');
  });

  it('current gate missing from the list still gets an optimistically open row', () => {
    const rows = buildGateRows([], 'g-unknown');
    expect(rows).toEqual([{ gateId: 'g-unknown', label: 'g-unknown', status: 'awaiting_input', conversationId: null }]);
    expect(isGateOpenForChat(rows[0]?.status)).toBe(true);
  });

  it('no current gate -> only conversation-backed rows', () => {
    const rows = buildGateRows([gate({}), gate({ gate_id: 'g-2', chat_conversation_id: 'c-2' })], null);
    expect(rows.map((r) => r.gateId)).toEqual(['g-2']);
  });
});

describe('isGateOpenForChat (pure)', () => {
  it('accepts input, all approval phases and takeover statuses in wire casing', () => {
    expect(isGateOpenForChat('awaiting_input')).toBe(true);
    expect(isGateOpenForChat('AWAITING_ASSIGNEE_DECISION')).toBe(true);
    expect(isGateOpenForChat('review_in_progress')).toBe(true);
    expect(isGateOpenForChat('awaiting_final_assignee_decision')).toBe(true);
    expect(isGateOpenForChat('awaiting_decision')).toBe(false);
    expect(isGateOpenForChat('takeover_in_progress')).toBe(true);
    expect(isGateOpenForChat('failed_validation')).toBe(true);
  });

  it('rejects closed/terminal gates and unknown statuses', () => {
    expect(isGateOpenForChat('approved')).toBe(false);
    expect(isGateOpenForChat('rework_requested')).toBe(false);
    expect(isGateOpenForChat('cancelled')).toBe(false);
    expect(isGateOpenForChat('submitted')).toBe(false);
    expect(isGateOpenForChat('')).toBe(false);
    expect(isGateOpenForChat(null)).toBe(false);
  });
});
});

describe('useRunGateRows.test', () => {
interface HarnessProps {
  enabled: boolean;
  runId: string | null;
  currentGateId: string | null;
}

// Прокидывает пропсы в хук и позволяет менять их поверх рендера.
function renderRows(initial: HarnessProps): {
  current: HarnessProps;
  out: UseRunGateRows;
  rerender: () => void;
} {
  const current: HarnessProps = { ...initial };
  const out = {} as UseRunGateRows;
  function Harness(props: HarnessProps): null {
    Object.assign(current, props);
    const rows = useRunGateRows(props);
    Object.assign(out, rows);
    return null;
  }
  const { rerender } = render(
    <Harness {...initial} />,
  );
  return {
    current,
    out,
    rerender: () => rerender(<Harness {...(current as HarnessProps)} />),
  };
}

function setProps(h: { current: HarnessProps; rerender: () => void }, patch: Partial<HarnessProps>): void {
  act(() => {
    Object.assign(h.current, patch);
    h.rerender();
  });
}

const gateRow = (gateId: string, over: Record<string, unknown> = {}) => ({
  gate_id: gateId,
  node_id: `node-${gateId}`,
  gate_kind: 'human_approval',
  status: 'awaiting_assignee_decision',
  chat_conversation_id: null,
  chat_title: null,
  ...over,
});

beforeEach(() => {
  vi.clearAllMocks();
  vi.mocked(fetchRunGates).mockResolvedValue([]);
});

describe('useRunGateRows auto-select state machine', () => {
  it('follows the live gate row and auto-returns to chats when it closes', async () => {
    const h = renderRows({ enabled: true, runId: 'r-1', currentGateId: null });
    expect(h.out.selectedGateId).toBeNull();

    setProps(h, { currentGateId: 'g-live' });
    expect(h.out.selectedGateId).toBe('g-live');

    setProps(h, { currentGateId: null });
    expect(h.out.selectedGateId).toBeNull();
  });

  it('keeps a manually picked row when a different gate closes', async () => {
    const h = renderRows({ enabled: true, runId: 'r-1', currentGateId: 'g-live' });
    await act(async () => {
      h.out.selectGate('g-closed');
    });
    setProps(h, { currentGateId: null });
    expect(h.out.selectedGateId).toBe('g-closed');
  });

  it('switching the run resets the selection until the new run resolves its gate', async () => {
    const h = renderRows({ enabled: true, runId: 'r-1', currentGateId: 'g-1' });
    expect(h.out.selectedGateId).toBe('g-1');
    setProps(h, { runId: 'r-2', currentGateId: null });
    expect(h.out.selectedGateId).toBeNull();
    setProps(h, { currentGateId: 'g-2' });
    expect(h.out.selectedGateId).toBe('g-2');
  });

  it('fetches rows per run and refetches when the live gate changes', async () => {
    vi.mocked(fetchRunGates).mockResolvedValue([gateRow('g-live', { node_id: 'review-change' })]);
    const h = renderRows({ enabled: true, runId: 'r-1', currentGateId: null });
    await act(async () => {});
    expect(fetchRunGates).toHaveBeenCalledTimes(1);
    setProps(h, { currentGateId: 'g-live' });
    await act(async () => {});
    expect(fetchRunGates).toHaveBeenCalledTimes(2);
    expect(h.out.rows.map((r) => r.gateId)).toEqual(['g-live']);
    expect(h.out.rows[0]?.label).toBe('review-change');
  });

  it('disabled (non-run page) keeps selection empty', async () => {
    const h = renderRows({ enabled: false, runId: null, currentGateId: null });
    await act(async () => {});
    expect(fetchRunGates).not.toHaveBeenCalled();
    expect(h.out.selectedGateId).toBeNull();
    expect(h.out.rows).toEqual([]);
  });

  it('a failed list refetch keeps the previous rows instead of wiping them', async () => {
    vi.mocked(fetchRunGates).mockResolvedValueOnce([gateRow('g-live', { chat_conversation_id: 'c-1' })]);
    const h = renderRows({ enabled: true, runId: 'r-1', currentGateId: null });
    await act(async () => {});
    expect(h.out.rows.map((r) => r.gateId)).toEqual(['g-live']);

    vi.mocked(fetchRunGates).mockRejectedValueOnce(new Error('500'));
    setProps(h, { currentGateId: 'g-live' });
    await act(async () => {});
    expect(fetchRunGates).toHaveBeenCalledTimes(2);
    expect(h.out.rows.map((r) => r.gateId)).toEqual(['g-live']);
  });

  it('refetches the rows after a gate ask settles (turn creates the GATE conversation)', async () => {
    vi.mocked(fetchRunGates).mockResolvedValue([gateRow('g-live', { chat_conversation_id: null })]);
    const h = renderRows({ enabled: true, runId: 'r-1', currentGateId: 'g-live' });
    await act(async () => {});
    expect(fetchRunGates).toHaveBeenCalledTimes(1);

    vi.mocked(fetchRunGates).mockResolvedValue([
      gateRow('g-live', { chat_conversation_id: 'c-1', chat_title: 'Review changes.' }),
    ]);
    act(() => {
      notifyGateAskSettled();
    });
    await act(async () => {});
    expect(fetchRunGates).toHaveBeenCalledTimes(2);
    expect(h.out.rows[0]).toMatchObject({ label: 'Review changes.', conversationId: 'c-1' });
  });
});
});

describe('Run and Gate chat isolation', () => {
  function mount() {
    vi.mocked(askGate).mockClear();
    vi.mocked(listConversations).mockResolvedValue({ items: [], nextCursor: null });
    vi.mocked(fetchGateChat).mockResolvedValue([]);
    vi.mocked(fetchGateChatModels).mockResolvedValue({ available_models: [], available_sessions: [] });
    vi.mocked(fetchAssistantChatModelCatalog).mockResolvedValue({ available_models: [], available_sessions: [] });
    return renderHook(({ gateId }: { gateId: string | null }) => useAssistantChat({
      mode: gateId ? 'gate' : 'chat', gateId, runId: 'r1', contextKey: 'run:r1',
      scope: 'context', resolving: false, pageCtx: derivePageContext('/run-console', '?runId=r1'), listEnabled: true,
    }), { initialProps: { gateId: 'direct' } as { gateId: string | null } });
  }

  it('entering Gate does not abort a live Run stream and later restores its complete reply', async () => {
    const { result, rerender } = mount();
    await waitFor(() => expect(result.current.ready).toBe(true));
    rerender({ gateId: null });
    await waitFor(() => expect(result.current.ready).toBe(true));
    vi.mocked(createConversation).mockResolvedValueOnce({
      id: 'turn', title: null, kind: 'ASSISTANT', context_key: 'run:r1', created_at: '', updated_at: '',
    });
    let finish!: () => void;
    vi.mocked(streamAssistantMessage).mockImplementationOnce((_id, _ctx, _signal, onEvent) =>
      new Promise(resolve => {
        finish = () => { onEvent({ type: 'message', text: 'answer' }); resolve(true); };
      }));
    act(() => result.current.send('question'));
    await waitFor(() => expect(finish).toBeDefined());
    const signal = vi.mocked(streamAssistantMessage).mock.calls.at(-1)![2];
    rerender({ gateId: 'direct' });
    await waitFor(() => expect(result.current.ready).toBe(true));
    expect(signal.aborted).toBe(false);
    await act(async () => finish());
    expect(result.current.messages).toEqual([]);
    rerender({ gateId: null });
    expect(result.current.messages.map(m => m.text)).toEqual(['question', 'answer']);
    expect(result.current.isTyping).toBe(false);
  });

  it('displays the direct Gate reply with no Run threads and restores rejected text', async () => {
    vi.mocked(askGate).mockResolvedValueOnce('response').mockRejectedValueOnce({ status: 403 });
    const { result } = mount();
    await waitFor(() => expect(result.current.ready).toBe(true));
    act(() => result.current.send('question'));
    await waitFor(() => expect(result.current.messages.at(-1)?.text).toBe('response'));
    expect(result.current.isTyping).toBe(false);
    act(() => { result.current.send('keep'); result.current.setDraft(''); });
    await waitFor(() => expect(result.current.draft).toBe('keep'));
    expect(result.current.ready).toBe(false);
    expect(result.current.isTyping).toBe(false);
  });

  it('does not block Run input after the Gate closes or display history for a forbidden Gate', async () => {
    let finish!: (value: string) => void;
    vi.mocked(askGate).mockImplementationOnce(() => new Promise(resolve => { finish = resolve; }));
    const { result, rerender } = mount();
    await waitFor(() => expect(result.current.ready).toBe(true));
    act(() => result.current.send('late'));
    rerender({ gateId: null });
    await act(async () => finish('private'));
    expect(result.current.isTyping).toBe(false);
    expect(result.current.messages).toEqual([]);
    vi.mocked(fetchGateChat).mockRejectedValueOnce({ status: 403 });
    vi.mocked(fetchGateChatModels).mockRejectedValueOnce({ status: 403 });
    rerender({ gateId: 'denied' });
    await waitFor(() => expect(result.current.error).toBeTruthy());
    expect(result.current.ready).toBe(false);
    expect(result.current.messages).toEqual([]);
    act(() => result.current.send('blocked'));
    expect(askGate).toHaveBeenCalledTimes(1);
  });
});
