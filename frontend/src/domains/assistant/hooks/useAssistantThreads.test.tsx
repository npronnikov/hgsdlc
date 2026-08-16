import { act, render, waitFor } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { useState, useRef } from 'react';

vi.mock('../api', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../api')>()),
  listConversations: vi.fn(),
  createConversation: vi.fn(),
  fetchConversationMessages: vi.fn(),
  fetchAssistantChatModels: vi.fn(),
  streamAssistantMessage: vi.fn(),
}));

import {
  createConversation,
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

const conv = (id: string): ConversationSummary => ({
  id,
  title: null,
  kind: 'ASSISTANT',
  updated_at: '2026-08-16T00:00:00Z',
});

interface Captured {
  hook: UseAssistantThreads;
  isTyping: boolean;
  messages: ChatMessage[];
  error: string | null;
}

function renderThreads(pageCtx: DerivedPageContext = derivePageContext('/overview', '')): Captured {
  const out = {} as Captured;
  function Harness(): null {
    const [messages, setMessages] = useState<ChatMessage[]>([]);
    const [isTyping, setIsTyping] = useState(false);
    const [error, setError] = useState<string | null>(null);
    const [activeConversationId, setActiveConversationId] = useState<string | null>(null);
    const threadsRef = useRef<Map<string, ChatMessage[]>>(new Map());
    const abortRef = useRef<AbortController | null>(null);
    const activeThreadKeyRef = useRef<string>('');
    activeThreadKeyRef.current = activeConversationId ?? '';
    const hook = useAssistantThreads({
      mode: 'chat',
      resolving: false,
      isTyping,
      pageCtx,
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
    Object.assign(out, { hook, isTyping, messages, error });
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
  vi.mocked(listConversations).mockResolvedValue({ items: [conv('c1'), conv('c2')], nextCursor: null });
  vi.mocked(createConversation).mockResolvedValue({ id: 'c-new' });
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
