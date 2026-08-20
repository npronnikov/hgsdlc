import { act, render, waitFor } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { useCallback, useState, useRef } from 'react';

vi.mock('../api', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../api')>()),
  listConversations: vi.fn(),
  createConversation: vi.fn(),
  deleteConversation: vi.fn(),
  fetchConversationMessages: vi.fn(),
  fetchAssistantChatModels: vi.fn(),
  streamAssistantMessage: vi.fn(),
}));

import {
  createConversation,
  deleteConversation,
  fetchAssistantChatModels,
  fetchConversationMessages,
  listConversations,
  streamAssistantMessage,
} from '../api';
import type { ConversationSummary } from '../api';
import type { ChatMessage, DerivedPageContext } from '../model';
import { derivePageContext } from '../model';
import { useAssistantThreads } from './useAssistantThreads';
import type { UseAssistantThreads } from './useAssistantThreads';

const conv = (id: string, contextKey: string | null = null): ConversationSummary => ({
  id,
  title: null,
  kind: 'ASSISTANT',
  context_key: contextKey,
  updated_at: '2026-08-16T00:00:00Z',
});

interface Captured {
  hook: UseAssistantThreads;
  isTyping: boolean;
  messages: ChatMessage[];
  error: string | null;
  activeConversationId: string | null;
}

interface RenderOpts {
  contextKey?: string | null;
  scope?: 'context' | 'all';
  pageCtx?: DerivedPageContext;
}

function renderThreads(opts: RenderOpts = {}): Captured {
  const { contextKey = null, scope = 'context', pageCtx = derivePageContext('/overview', '') } = opts;
  const out = {} as Captured;
  function Harness(): null {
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
  render(<Harness />);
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
  it('consumes the model pick after a completed turn, adopting the session model', async () => {
    const out = renderThreads();
    await waitFor(() => expect(out.hook.modelsReady).toBe(true));
    expect(out.hook.model).toBe('qwen-max');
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
  it('clears stale options when the conversation switch refetch fails', async () => {
    const out = renderThreads();
    await waitFor(() => expect(out.hook.modelOptions).toHaveLength(2));
    vi.mocked(fetchAssistantChatModels).mockRejectedValue(new Error('boom'));
    act(() => out.hook.selectConversation('c2'));
    await waitFor(() => expect(out.hook.modelsReady).toBe(true));
    expect(out.hook.modelOptions).toEqual([]);
  });
});
